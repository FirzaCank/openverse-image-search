"""Precision@k per class. The only module that reads manifest.jsonl."""

import argparse
import json
from datetime import date
from pathlib import Path

from pymilvus import MilvusClient

from imgsearch import config, store
from imgsearch.embedder import MODEL_NAME, ClipEmbedder, Embedder
from imgsearch.query import TEMPLATE

KS = (5, 10)


def load_labels(manifest: Path) -> dict[str, set[str]]:
    labels: dict[str, set[str]] = {}
    with manifest.open(encoding="utf-8") as f:
        for line in f:
            if line.strip():
                row = json.loads(line)
                labels.setdefault(row["id"], set()).add(row["class"])
    return labels


def precision_at_k(ids: list[str], labels: dict[str, set[str]], cls: str, k: int) -> float:
    return sum(1 for i in ids[:k] if cls in labels.get(i, set())) / k


def class_prior(labels: dict[str, set[str]], cls: str) -> float:
    return sum(1 for classes in labels.values() if cls in classes) / len(labels)


def evaluate(
    client: MilvusClient, embedder: Embedder, labels: dict[str, set[str]], use_template: bool
) -> dict[str, dict]:
    if not store.load(client):
        raise SystemExit("The collection does not exist. Run the ingest step first.")
    # only images that are in the index count, so removed classes drop out
    indexed = set(store.existing_hashes(client))
    labels = {i: c for i, c in labels.items() if i in indexed}
    if not labels:
        raise SystemExit("No image of the manifest is in the index.")
    result = {}
    for cls in sorted({c for classes in labels.values() for c in classes}):
        text = TEMPLATE.format(cls) if use_template else cls
        hits = store.search(client, embedder.encode_text([text])[0], max(KS))
        ids = [h.id for h in hits]
        result[cls] = {f"p@{k}": precision_at_k(ids, labels, cls, k) for k in KS}
        result[cls]["prior"] = class_prior(labels, cls)
    return result


def to_markdown(result: dict[str, dict], title: str) -> str:
    lines = [f"**{title}**", "", "| class | P@5 | P@10 | baseline |", "|---|---|---|---|"]
    for cls, r in result.items():
        lines.append(f"| {cls} | {r['p@5']:.2f} | {r['p@10']:.2f} | {r['prior']:.3f} |")
    mean = {
        key: sum(r[key] for r in result.values()) / len(result) for key in ("p@5", "p@10", "prior")
    }
    lines.append(f"| **mean** | {mean['p@5']:.2f} | {mean['p@10']:.2f} | {mean['prior']:.3f} |")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description="Precision@k per class.")
    parser.add_argument(
        "--manifest", type=Path, default=config.data_dir() / "metadata/manifest.jsonl"
    )
    parser.add_argument("--milvus-uri", default=config.milvus_uri())
    args = parser.parse_args()
    client = MilvusClient(uri=args.milvus_uri)
    labels = load_labels(args.manifest)
    embedder = ClipEmbedder()
    print(f"date: {date.today()}  model: {MODEL_NAME}  images in index: {store.count(client)}\n")
    for use_template, title in ((True, "With template"), (False, "Without template")):
        print(to_markdown(evaluate(client, embedder, labels, use_template), title), "\n")


if __name__ == "__main__":
    main()
