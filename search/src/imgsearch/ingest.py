"""Sync the image folder into Milvus. The index uses image pixels only."""

import argparse
import hashlib
from dataclasses import asdict, dataclass
from pathlib import Path

from PIL import Image, ImageOps
from pymilvus import MilvusClient

from imgsearch import config, store
from imgsearch.embedder import BATCH_SIZE, ClipEmbedder, Embedder

EXTENSIONS = {".jpg", ".png", ".webp", ".gif"}


@dataclass
class Report:
    new: int = 0
    changed: int = 0
    unchanged: int = 0
    deleted: int = 0
    unreadable: int = 0
    duplicate_content: int = 0
    total: int = 0


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def load_rgb(path: Path) -> Image.Image | None:
    try:
        with Image.open(path) as img:
            # phone photos store the turn in EXIF, so apply it before CLIP sees the pixels
            return ImageOps.exif_transpose(img).convert("RGB")
    except (OSError, SyntaxError, Image.DecompressionBombError):
        # a broken file must not stop the whole run
        return None


def list_images(images_dir: Path) -> dict[str, Path]:
    return {
        p.stem: p
        for p in sorted(images_dir.iterdir())
        if p.is_file() and p.suffix.lower() in EXTENSIONS
    }


def sync(images_dir: Path, client: MilvusClient, embedder: Embedder) -> Report:
    store.ensure_collection(client)
    files = list_images(images_dir)
    hashes = {}
    unhashable = 0
    for image_id, path in list(files.items()):
        try:
            hashes[image_id] = sha256_of(path)
        except OSError:
            # a file that vanishes or cannot be read must not stop the run
            del files[image_id]
            unhashable += 1
    known = store.existing_hashes(client)
    report = Report(
        unreadable=unhashable, duplicate_content=len(hashes) - len(set(hashes.values()))
    )

    gone = [i for i in known if i not in files]
    store.delete_ids(client, gone)
    report.deleted = len(gone)

    todo = []
    for image_id, sha in hashes.items():
        if image_id not in known:
            todo.append(image_id)
            report.new += 1
        elif known[image_id] != sha:
            todo.append(image_id)
            report.changed += 1
        else:
            report.unchanged += 1

    for start in range(0, len(todo), BATCH_SIZE):
        batch_ids = todo[start : start + BATCH_SIZE]
        images = {i: load_rgb(files[i]) for i in batch_ids}
        bad = [i for i, img in images.items() if img is None]
        # a file that became unreadable must not keep a stale vector
        store.delete_ids(client, [i for i in bad if i in known])
        report.unreadable += len(bad)
        # a bad new file is not new: it never reaches the index
        report.new -= sum(1 for i in bad if i not in known)
        report.changed -= sum(1 for i in bad if i in known)
        good = [i for i in batch_ids if images[i] is not None]
        if not good:
            continue
        vectors = embedder.encode_images([images[i] for i in good])
        rows = [
            {
                "id": i,
                "file_name": files[i].name,
                "sha256": hashes[i],
                "embedding": vec.tolist(),
            }
            for i, vec in zip(good, vectors, strict=True)
        ]
        store.upsert_rows(client, rows)

    report.total = store.count(client)
    return report


def main() -> None:
    parser = argparse.ArgumentParser(description="Sync an image folder into Milvus.")
    parser.add_argument("--images-dir", type=Path, default=config.images_dir())
    parser.add_argument("--milvus-uri", default=config.milvus_uri())
    args = parser.parse_args()
    report = sync(args.images_dir, MilvusClient(uri=args.milvus_uri), ClipEmbedder())
    for name, value in asdict(report).items():
        print(f"{name}: {value}")


if __name__ == "__main__":
    main()
