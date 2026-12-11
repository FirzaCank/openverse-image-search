"""The only place that loads the CLIP model, so ingest and app share one encoder."""

from typing import Protocol

import numpy as np
from PIL import Image
from sentence_transformers import SentenceTransformer

MODEL_NAME = "clip-ViT-B-32"
DIM = 512
BATCH_SIZE = 16


class Embedder(Protocol):
    def encode_images(self, images: list[Image.Image]) -> np.ndarray: ...

    def encode_text(self, texts: list[str]) -> np.ndarray: ...


class ClipEmbedder:
    def __init__(self, model_name: str = MODEL_NAME) -> None:
        self._model = SentenceTransformer(model_name, device="cpu")

    def encode_images(self, images: list[Image.Image]) -> np.ndarray:
        return self._model.encode(images, batch_size=BATCH_SIZE, normalize_embeddings=True)

    def encode_text(self, texts: list[str]) -> np.ndarray:
        return self._model.encode(texts, batch_size=BATCH_SIZE, normalize_embeddings=True)
