FROM python:3.12-slim

COPY --from=ghcr.io/astral-sh/uv:0.8.19 /uv /usr/local/bin/uv

ENV UV_COMPILE_BYTECODE=1 \
    UV_NO_CACHE=1 \
    UV_LINK_MODE=copy \
    PATH=/app/.venv/bin:$PATH \
    HF_HOME=/opt/hf

WORKDIR /app

# dependencies first, so code edits do not reinstall torch
COPY pyproject.toml uv.lock README.md ./
RUN uv sync --frozen --no-dev --no-install-project

# the model comes before the source, so code edits do not download it again
# download the model at build time, so the running container needs no network
RUN python -c "from sentence_transformers import SentenceTransformer; SentenceTransformer('clip-ViT-B-32')"
ENV HF_HUB_OFFLINE=1

COPY src ./src
RUN uv sync --frozen --no-dev

# no chown -R here: it copies every file into a new layer
# the Milvus data volume takes its owner from this folder on first use
RUN useradd --create-home app && mkdir /milvus-data && chown app /milvus-data
USER app

EXPOSE 8501
CMD ["streamlit", "run", "src/imgsearch/app.py", "--server.address=0.0.0.0", "--server.port=8501", "--browser.gatherUsageStats=false"]
