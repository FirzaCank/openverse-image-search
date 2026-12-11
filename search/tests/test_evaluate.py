import json

import pytest
from conftest import make_image

from imgsearch import evaluate, ingest

LABELS = {"a": {"dog"}, "b": {"dog", "cat"}, "c": {"cat"}, "d": {"pizza"}}


def test_load_labels_merges_multi_label(tmp_path):
    path = tmp_path / "manifest.jsonl"
    rows = [
        {"id": "a", "class": "dog", "title": "t", "tags": []},
        {"id": "b", "class": "dog"},
        {"id": "b", "class": "cat"},
    ]
    path.write_text("\n".join(json.dumps(r) for r in rows) + "\n\n")
    assert evaluate.load_labels(path) == {"a": {"dog"}, "b": {"dog", "cat"}}


def test_precision_at_k_counts_relevant_in_top_k():
    labels = {i: {"dog"} for i in "abde"} | {"c": {"cat"}}
    assert evaluate.precision_at_k(list("abcde"), labels, "dog", 5) == 0.8
    assert evaluate.precision_at_k(list("abcde"), labels, "dog", 2) == 1.0
    assert evaluate.precision_at_k(list("abcde"), labels, "cat", 2) == 0.0


def test_precision_at_k_multi_label_and_unknown_id():
    assert evaluate.precision_at_k(["b", "zzz"], LABELS, "cat", 2) == 0.5


def test_class_prior():
    assert evaluate.class_prior(LABELS, "dog") == 0.5
    assert evaluate.class_prior(LABELS, "pizza") == 0.25


def test_evaluate_uses_only_indexed_images(images_dir, client, embedder):
    for color in ("red", "green", "blue"):
        make_image(images_dir / f"{color}.png", color)
    ingest.sync(images_dir, client, embedder)
    labels = {"red": {"red"}, "green": {"green"}, "blue": {"blue"}, "gone": {"removed"}}
    result = evaluate.evaluate(client, embedder, labels, use_template=True)
    assert set(result) == {"red", "green", "blue"}
    assert result["red"]["p@5"] == pytest.approx(1 / 5)
    assert result["red"]["prior"] == pytest.approx(1 / 3)


def test_to_markdown_has_mean_row():
    result = {
        "dog": {"p@5": 1.0, "p@10": 0.5, "prior": 0.1},
        "cat": {"p@5": 0.0, "p@10": 0.5, "prior": 0.3},
    }
    text = evaluate.to_markdown(result, "T")
    assert "| dog | 1.00 | 0.50 | 0.100 |" in text
    assert "| **mean** | 0.50 | 0.50 | 0.200 |" in text


def test_evaluate_without_collection_stops_with_message(client, embedder):
    with pytest.raises(SystemExit, match="ingest"):
        evaluate.evaluate(client, embedder, LABELS, use_template=True)


def test_evaluate_with_no_matching_ids_stops_with_message(images_dir, client, embedder):
    make_image(images_dir / "red.png", "red")
    ingest.sync(images_dir, client, embedder)
    with pytest.raises(SystemExit, match="manifest"):
        evaluate.evaluate(client, embedder, {"zzz": {"red"}}, use_template=True)


def test_evaluate_after_restart_loads_collection(images_dir, client, embedder):
    make_image(images_dir / "red.png", "red")
    ingest.sync(images_dir, client, embedder)
    client.release_collection("images_clip_vit_b_32")
    result = evaluate.evaluate(client, embedder, {"red": {"red"}}, use_template=True)
    assert result["red"]["p@5"] == pytest.approx(1 / 5)
