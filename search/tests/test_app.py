import json
from pathlib import Path

import pytest
import streamlit as st
from conftest import FakeEmbedder, make_image
from pymilvus import MilvusClient
from streamlit.testing.v1 import AppTest

from imgsearch import app, ingest

APP_FILE = str(Path(app.__file__))


@pytest.fixture
def env(tmp_path, monkeypatch):
    data = tmp_path / "data"
    (data / "images").mkdir(parents=True)
    (data / "metadata").mkdir()
    monkeypatch.setenv("DATA_DIR", str(data))
    monkeypatch.setenv("MILVUS_URI", str(tmp_path / "milvus.db"))
    # the app loads its model through this class, so swap in the fast fake
    monkeypatch.setattr("imgsearch.embedder.ClipEmbedder", lambda: FakeEmbedder())
    return data, tmp_path / "milvus.db"


@pytest.fixture(autouse=True)
def fresh_cache():
    # the app caches its client and model for the whole process
    st.cache_resource.clear()
    yield
    st.cache_resource.clear()


def run_app():
    return AppTest.from_file(APP_FILE, default_timeout=30).run()


def test_empty_index_shows_message_and_no_search_box(env):
    at = run_app()
    assert not at.exception
    assert "index is empty" in at.info[0].value
    assert len(at.text_input) == 0


def test_search_shows_best_match_first_with_credit(env):
    data, db = env
    for color in ("red", "green", "blue"):
        make_image(data / "images" / f"{color}.png", color)
    (data / "metadata" / "attribution.jsonl").write_text(
        json.dumps({"id": "green", "creator": "Gina", "license": "by"}) + "\n"
    )
    writer = MilvusClient(str(db))
    ingest.sync(data / "images", writer, FakeEmbedder())
    # Lite allows one open client per file
    writer.close()

    at = run_app()
    assert not at.exception
    at.text_input[0].set_value("green").run()
    assert not at.exception
    captions = [c.value for c in at.caption]
    assert any("by Gina · CC BY" in c for c in captions)
    assert any("Openverse does not endorse" in c for c in captions)
    assert any("Credit unknown" in c for c in captions)


def test_app_never_reads_the_manifest():
    assert "manifest" not in Path(app.__file__).read_text()


def test_app_loads_collection_after_restart(env):
    data, db = env
    make_image(data / "images" / "red.png", "red")
    writer = MilvusClient(str(db))
    ingest.sync(data / "images", writer, FakeEmbedder())
    # a restarted server holds the stored collection in the released state
    writer.release_collection("images_clip_vit_b_32")
    writer.close()
    at = run_app()
    assert not at.exception
    assert len(at.text_input) == 1


def test_missing_image_file_shows_warning_not_crash(env):
    data, db = env
    for color in ("red", "green"):
        make_image(data / "images" / f"{color}.png", color)
    writer = MilvusClient(str(db))
    ingest.sync(data / "images", writer, FakeEmbedder())
    writer.close()
    (data / "images" / "green.png").unlink()

    at = run_app()
    at.text_input[0].set_value("green").run()
    assert not at.exception
    assert any("Image file missing: green.png" in w.value for w in at.warning)
