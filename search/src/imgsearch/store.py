"""Milvus collection: schema, upsert, delete, count and search."""

from dataclasses import dataclass

import numpy as np
from pymilvus import DataType, MilvusClient

from imgsearch.embedder import DIM

COLLECTION = "images_clip_vit_b_32"
# Milvus allows at most 16384 rows per query call
QUERY_LIMIT = 16384


@dataclass(frozen=True)
class Hit:
    id: str
    file_name: str
    score: float


def load(client: MilvusClient, name: str = COLLECTION) -> bool:
    """Load a stored collection into memory. A restarted server starts with it released."""
    if not client.has_collection(name):
        return False
    client.load_collection(name)
    return True


def ensure_collection(client: MilvusClient, name: str = COLLECTION, dim: int = DIM) -> None:
    if load(client, name):
        return
    # pixels only: no title, tag or class field exists in this schema
    schema = client.create_schema(auto_id=False)
    schema.add_field("id", DataType.VARCHAR, is_primary=True, max_length=64)
    schema.add_field("file_name", DataType.VARCHAR, max_length=128)
    schema.add_field("sha256", DataType.VARCHAR, max_length=64)
    schema.add_field("embedding", DataType.FLOAT_VECTOR, dim=dim)
    index = client.prepare_index_params()
    index.add_index("embedding", index_type="FLAT", metric_type="COSINE")
    client.create_collection(name, schema=schema, index_params=index)


def existing_hashes(client: MilvusClient, name: str = COLLECTION) -> dict[str, str]:
    rows = client.query(name, filter='id != ""', output_fields=["id", "sha256"], limit=QUERY_LIMIT)
    return {r["id"]: r["sha256"] for r in rows}


def upsert_rows(client: MilvusClient, rows: list[dict], name: str = COLLECTION) -> None:
    if rows:
        client.upsert(name, rows)


def delete_ids(client: MilvusClient, ids: list[str], name: str = COLLECTION) -> None:
    if ids:
        client.delete(name, ids=ids)


def count(client: MilvusClient, name: str = COLLECTION) -> int:
    return client.query(name, filter="", output_fields=["count(*)"])[0]["count(*)"]


def search(client: MilvusClient, vector: np.ndarray, k: int, name: str = COLLECTION) -> list[Hit]:
    result = client.search(name, data=[vector.tolist()], limit=k, output_fields=["file_name"])
    return [Hit(h["id"], h["entity"]["file_name"], h["distance"]) for h in result[0]]
