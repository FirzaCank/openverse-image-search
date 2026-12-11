"""Paths and addresses shared by the ingest, app and evaluate entry points."""

import os
from pathlib import Path


def data_dir() -> Path:
    return Path(os.environ.get("DATA_DIR", "../data"))


def images_dir() -> Path:
    return data_dir() / "images"


def milvus_uri() -> str:
    return os.environ.get("MILVUS_URI", "http://127.0.0.1:19530")
