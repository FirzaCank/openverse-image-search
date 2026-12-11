import hashlib
from pathlib import Path

import pytest
from conftest import make_image
from PIL import Image

from imgsearch import ingest, store


def put(images_dir, name, color):
    make_image(images_dir / name, color)


def test_sha256_of_matches_hashlib_and_content(tmp_path):
    a, b = tmp_path / "a.bin", tmp_path / "b.bin"
    a.write_bytes(b"same")
    b.write_bytes(b"same")
    assert ingest.sha256_of(a) == hashlib.sha256(b"same").hexdigest() == ingest.sha256_of(b)
    b.write_bytes(b"other")
    assert ingest.sha256_of(a) != ingest.sha256_of(b)


def test_load_rgb_converts_png_with_alpha(tmp_path):
    path = tmp_path / "x.png"
    Image.new("RGBA", (8, 8), (255, 0, 0, 128)).save(path)
    assert ingest.load_rgb(path).mode == "RGB"


def test_load_rgb_converts_grayscale(tmp_path):
    path = tmp_path / "x.png"
    Image.new("L", (8, 8), 100).save(path)
    assert ingest.load_rgb(path).mode == "RGB"


@pytest.mark.parametrize("content", [b"not an image", b""])
def test_load_rgb_returns_none_for_broken_file(tmp_path, content):
    path = tmp_path / "bad.jpg"
    path.write_bytes(content)
    assert ingest.load_rgb(path) is None


def test_load_rgb_returns_none_for_truncated_file(tmp_path):
    good = tmp_path / "good.png"
    Image.effect_noise((64, 64), 50).convert("RGB").save(good)
    cut = tmp_path / "cut.png"
    cut.write_bytes(good.read_bytes()[:100])
    assert ingest.load_rgb(cut) is None


def test_list_images_keeps_only_raster_files(images_dir):
    for name in ("a.jpg", "b.PNG", "c.webp", "d.gif", "e.svg", "f.txt", "g.jpg.part"):
        (images_dir / name).write_bytes(b"x")
    assert set(ingest.list_images(images_dir)) == {"a", "b", "c", "d"}


def test_sync_first_run_then_rerun_is_idempotent(images_dir, client, embedder):
    put(images_dir, "a.jpg", "red")
    put(images_dir, "b.png", "green")
    put(images_dir, "c.png", "blue")
    first = ingest.sync(images_dir, client, embedder)
    assert (first.new, first.changed, first.unchanged, first.deleted, first.total) == (
        3,
        0,
        0,
        0,
        3,
    )
    second = ingest.sync(images_dir, client, embedder)
    assert (second.new, second.changed, second.unchanged, second.deleted, second.total) == (
        0,
        0,
        3,
        0,
        3,
    )


def test_sync_removed_file_deletes_row(images_dir, client, embedder):
    put(images_dir, "a.jpg", "red")
    put(images_dir, "b.png", "green")
    ingest.sync(images_dir, client, embedder)
    (images_dir / "b.png").unlink()
    report = ingest.sync(images_dir, client, embedder)
    assert (report.deleted, report.unchanged, report.total) == (1, 1, 1)
    assert set(store.existing_hashes(client)) == {"a"}


def test_sync_changed_file_replaces_vector(images_dir, client, embedder):
    put(images_dir, "a.png", "red")
    put(images_dir, "b.png", "green")
    ingest.sync(images_dir, client, embedder)
    put(images_dir, "a.png", "blue")
    report = ingest.sync(images_dir, client, embedder)
    assert (report.new, report.changed, report.unchanged, report.total) == (0, 1, 1, 2)
    top = store.search(client, embedder.encode_text(["blue"])[0], 1)[0]
    assert top.id == "a"


def test_sync_unreadable_new_file_is_skipped(images_dir, client, embedder):
    put(images_dir, "a.png", "red")
    (images_dir / "bad.jpg").write_bytes(b"broken")
    report = ingest.sync(images_dir, client, embedder)
    assert (report.new, report.unreadable, report.total) == (1, 1, 1)


def test_sync_file_that_became_unreadable_loses_its_row(images_dir, client, embedder):
    put(images_dir, "a.png", "red")
    put(images_dir, "b.png", "green")
    ingest.sync(images_dir, client, embedder)
    (images_dir / "b.png").write_bytes(b"broken")
    report = ingest.sync(images_dir, client, embedder)
    assert (report.changed, report.unreadable, report.total) == (0, 1, 1)
    assert set(store.existing_hashes(client)) == {"a"}


def test_sync_same_pixels_under_two_ids_counts_duplicate(images_dir, client, embedder):
    put(images_dir, "a.png", "red")
    (images_dir / "b.png").write_bytes((images_dir / "a.png").read_bytes())
    report = ingest.sync(images_dir, client, embedder)
    assert (report.duplicate_content, report.new, report.total) == (1, 2, 2)


def test_sync_works_across_several_batches(images_dir, client, embedder, monkeypatch):
    monkeypatch.setattr(ingest, "BATCH_SIZE", 2)
    for i in range(5):
        put(images_dir, f"i{i}.png", "red")
        # make every file differ so sha256 differs
        Image.new("RGB", (32 + i, 32), (255, 0, 0)).save(images_dir / f"i{i}.png")
    assert ingest.sync(images_dir, client, embedder).total == 5


def test_sync_empty_folder_gives_zero_report(images_dir, client, embedder):
    report = ingest.sync(images_dir, client, embedder)
    assert report == ingest.Report()


def test_sync_stores_file_name_with_extension(images_dir, client, embedder):
    put(images_dir, "a.jpg", "red")
    ingest.sync(images_dir, client, embedder)
    assert store.search(client, embedder.encode_text(["red"])[0], 1)[0].file_name == "a.jpg"


def test_ingest_never_touches_metadata_files():
    source = Path(ingest.__file__).read_text()
    assert "manifest" not in source
    assert "attribution" not in source
    assert "metadata" not in source


def test_sync_after_milvus_restart_keeps_rows(images_dir, client, embedder):
    put(images_dir, "a.png", "red")
    put(images_dir, "b.png", "green")
    ingest.sync(images_dir, client, embedder)
    # a restarted server holds the stored collection in the released state
    client.release_collection(store.COLLECTION)
    report = ingest.sync(images_dir, client, embedder)
    assert (report.new, report.unchanged, report.total) == (0, 2, 2)


def test_load_rgb_applies_exif_rotation(tmp_path):
    path = tmp_path / "turned.jpg"
    img = Image.new("RGB", (20, 10), (255, 0, 0))
    exif = Image.Exif()
    # orientation 6 means: turn 90 degrees to show the image upright
    exif[0x0112] = 6
    img.save(path, exif=exif)
    assert ingest.load_rgb(path).size == (10, 20)


def test_list_images_skips_folders_named_like_images(images_dir):
    (images_dir / "folder.jpg").mkdir()
    (images_dir / "a.jpg").write_bytes(b"x")
    assert set(ingest.list_images(images_dir)) == {"a"}


def test_sync_file_that_vanishes_before_hashing_is_unreadable(
    images_dir, client, embedder, monkeypatch
):
    put(images_dir, "a.png", "red")
    put(images_dir, "b.png", "green")
    real = ingest.sha256_of

    def flaky(path):
        if path.stem == "b":
            raise FileNotFoundError(path)
        return real(path)

    monkeypatch.setattr(ingest, "sha256_of", flaky)
    report = ingest.sync(images_dir, client, embedder)
    assert (report.new, report.unreadable, report.total) == (1, 1, 1)
