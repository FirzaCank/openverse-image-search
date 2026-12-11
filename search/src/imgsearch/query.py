"""Query helpers for the app: build the text, search, read photo credits."""

import json
from pathlib import Path

from pymilvus import MilvusClient

from imgsearch import store
from imgsearch.embedder import Embedder

TEMPLATE = "a photo of a {}"


def build_query_text(query: str) -> str:
    text = " ".join(query.split())
    if not text:
        raise ValueError("query is empty")
    # CLIP matches a short caption better than a bare noun
    return TEMPLATE.format(text) if len(text.split()) <= 2 else text


def search_images(client: MilvusClient, embedder: Embedder, query: str, k: int) -> list[store.Hit]:
    vector = embedder.encode_text([build_query_text(query)])[0]
    return store.search(client, vector, k)


def load_attribution(path: Path) -> dict[str, dict]:
    if not path.exists():
        return {}
    with path.open(encoding="utf-8") as f:
        rows = [json.loads(line) for line in f if line.strip()]
    return {r["id"]: r for r in rows}


def _escape_text(text: str) -> str:
    # Streamlit renders captions as Markdown, so a creator name like *~Dawn~* must stay plain
    return "".join("\\" + c if c in "\\`*_{}[]()#+-.!~$<>|&" else c for c in text)


def _safe_url(url: str) -> str:
    return url.replace(" ", "%20").replace("(", "%28").replace(")", "%29")


def credit_line(credit: dict | None) -> str:
    if not credit:
        return "Credit unknown"
    creator = _escape_text(credit.get("creator") or "unknown creator")
    parts = [f"by {creator}"]
    if credit.get("license"):
        code = credit["license"].upper()
        # CC0 and PDM are not "CC" plus a suffix
        label = code if code in ("CC0", "PDM") else f"CC {code}"
        parts.append(
            f"[{label}]({_safe_url(credit['license_url'])})" if credit.get("license_url") else label
        )
    if credit.get("landing_url"):
        parts.append(f"[source]({_safe_url(credit['landing_url'])})")
    return " · ".join(parts)
