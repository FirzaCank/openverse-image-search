"""Streamlit search page: text box, top-k slider, image grid with scores and credits."""

import streamlit as st
from pymilvus import MilvusClient

from imgsearch import config, query, store
from imgsearch.embedder import ClipEmbedder

COLUMNS = 4


@st.cache_resource
def load_resources():
    return MilvusClient(uri=config.milvus_uri()), ClipEmbedder()


def index_size(client: MilvusClient) -> int:
    return store.count(client) if store.load(client) else 0


def main() -> None:
    st.set_page_config(page_title="Image search", layout="wide")
    st.title("Image search")
    st.caption("Type words or a sentence. Results use image pixels only.")

    client, embedder = load_resources()
    if index_size(client) == 0:
        st.info("The index is empty. Run the ingest step first, then reload this page.")
        return

    text = st.text_input("Search", placeholder="a dog playing in the snow")
    k = st.slider("Number of results", min_value=4, max_value=24, value=12, step=4)
    if text.strip():
        hits = query.search_images(client, embedder, text, k)
        credits = query.load_attribution(config.data_dir() / "metadata" / "attribution.jsonl")
        columns = st.columns(COLUMNS)
        for position, hit in enumerate(hits):
            with columns[position % COLUMNS]:
                path = config.images_dir() / hit.file_name
                if path.is_file():
                    st.image(str(path), caption=f"score {hit.score:.3f}", width="stretch")
                else:
                    # a row can outlive its file until the next ingest run
                    st.warning(f"Image file missing: {hit.file_name}")
                st.caption(query.credit_line(credits.get(hit.id)))

    st.divider()
    st.caption("Images come from the Openverse API. Openverse does not endorse this project.")


if __name__ == "__main__":
    main()
