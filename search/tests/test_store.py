import numpy as np
import pytest

from imgsearch import store


def row(i, vec_index, sha="h"):
    return {
        "id": f"i{i}",
        "file_name": f"i{i}.jpg",
        "sha256": sha,
        "embedding": np.eye(512)[vec_index].tolist(),
    }


def test_schema_has_four_fields_and_no_text_metadata(client):
    store.ensure_collection(client)
    names = [f["name"] for f in client.describe_collection(store.COLLECTION)["fields"]]
    assert names == ["id", "file_name", "sha256", "embedding"]


def test_ensure_collection_twice_keeps_data(client):
    store.ensure_collection(client)
    store.upsert_rows(client, [row(0, 0)])
    store.ensure_collection(client)
    assert store.count(client) == 1


def test_empty_collection(client):
    store.ensure_collection(client)
    assert store.count(client) == 0
    assert store.existing_hashes(client) == {}
    assert store.search(client, np.eye(512)[0], 3) == []


def test_upsert_twice_keeps_count_and_replaces_hash(client):
    store.ensure_collection(client)
    store.upsert_rows(client, [row(0, 0, "aaa"), row(1, 1, "aaa")])
    store.upsert_rows(client, [row(0, 0, "bbb"), row(1, 1, "aaa")])
    assert store.count(client) == 2
    assert store.existing_hashes(client) == {"i0": "bbb", "i1": "aaa"}


def test_upsert_and_delete_with_empty_list_do_nothing(client):
    store.ensure_collection(client)
    store.upsert_rows(client, [])
    store.delete_ids(client, [])
    assert store.count(client) == 0


def test_delete_ids(client):
    store.ensure_collection(client)
    store.upsert_rows(client, [row(0, 0), row(1, 1)])
    store.delete_ids(client, ["i0"])
    assert set(store.existing_hashes(client)) == {"i1"}


def test_search_orders_by_cosine_and_returns_file_name(client):
    store.ensure_collection(client)
    store.upsert_rows(client, [row(0, 0), row(1, 1), row(2, 2)])
    hits = store.search(client, np.eye(512)[1], 3)
    assert hits[0].id == "i1"
    assert hits[0].file_name == "i1.jpg"
    assert hits[0].score == pytest.approx(1.0)
    assert [h.score for h in hits] == sorted((h.score for h in hits), reverse=True)


def test_search_k_larger_than_rows_returns_all(client):
    store.ensure_collection(client)
    store.upsert_rows(client, [row(0, 0)])
    assert len(store.search(client, np.eye(512)[0], 10)) == 1


def test_load_returns_false_without_collection_and_true_after_release(client):
    assert store.load(client) is False
    store.ensure_collection(client)
    client.release_collection(store.COLLECTION)
    assert store.load(client) is True
    assert store.count(client) == 0
