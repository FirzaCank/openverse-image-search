import json

import pytest
from conftest import make_image

from imgsearch import ingest, query


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ("dog", "a photo of a dog"),
        ("  red   car ", "a photo of a red car"),
        ("a dog playing in the snow", "a dog playing in the snow"),
    ],
)
def test_build_query_text(raw, expected):
    assert query.build_query_text(raw) == expected


@pytest.mark.parametrize("raw", ["", "   ", "\n\t"])
def test_build_query_text_rejects_empty(raw):
    with pytest.raises(ValueError):
        query.build_query_text(raw)


def test_search_images_returns_best_match_first(images_dir, client, embedder):
    for color in ("red", "green", "blue"):
        make_image(images_dir / f"{color}.png", color)
    ingest.sync(images_dir, client, embedder)
    hits = query.search_images(client, embedder, "green", 3)
    assert [h.id for h in hits][0] == "green"
    assert [h.score for h in hits] == sorted((h.score for h in hits), reverse=True)
    assert len(query.search_images(client, embedder, "green", 2)) == 2


def test_search_images_rejects_empty_query(client, embedder):
    with pytest.raises(ValueError):
        query.search_images(client, embedder, " ", 3)


def test_load_attribution_reads_credit_by_id(tmp_path):
    path = tmp_path / "attribution.jsonl"
    path.write_text(
        json.dumps({"id": "a", "creator": "Ann", "license": "by"})
        + "\n\n"
        + json.dumps({"id": "b", "creator": "Bob", "license": "cc0"})
        + "\n"
    )
    credits = query.load_attribution(path)
    assert credits["a"]["creator"] == "Ann"
    assert credits["b"]["license"] == "cc0"
    assert set(credits) == {"a", "b"}


def test_load_attribution_missing_file_is_empty(tmp_path):
    assert query.load_attribution(tmp_path / "none.jsonl") == {}


def test_credit_line_full():
    credit = {
        "creator": "Ann",
        "license": "by-nc",
        "license_url": "https://cc.example/by-nc",
        "landing_url": "https://site.example/1",
    }
    assert query.credit_line(credit) == (
        "by Ann · [CC BY-NC](https://cc.example/by-nc) · [source](https://site.example/1)"
    )


def test_credit_line_missing_parts():
    assert query.credit_line(None) == "Credit unknown"
    assert query.credit_line({}) == "Credit unknown"
    assert query.credit_line({"creator": None, "license": "cc0"}) == "by unknown creator · CC0"
    assert query.credit_line({"creator": "Bo"}) == "by Bo"
    assert query.credit_line({"creator": "Bo", "license": "pdm"}) == "by Bo · PDM"


def test_credit_line_escapes_markdown_in_creator_and_urls():
    credit = {
        "creator": "*~Dawn~* [x]",
        "license": "by",
        "license_url": "https://cc.example/a b",
        "landing_url": "https://site.example/p(1)",
    }
    line = query.credit_line(credit)
    assert line.startswith(r"by \*\~Dawn\~\* \[x\] · ")
    assert "(https://cc.example/a%20b)" in line
    assert "(https://site.example/p%281%29)" in line
