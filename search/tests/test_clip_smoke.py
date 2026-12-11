import numpy as np
import pytest
from PIL import Image

from imgsearch.embedder import DIM, ClipEmbedder

COLORS = {"red": (255, 0, 0), "green": (0, 160, 0), "blue": (0, 0, 255)}


@pytest.mark.slow
def test_real_model_matches_solid_colours_to_text():
    embedder = ClipEmbedder()
    images = [Image.new("RGB", (224, 224), rgb) for rgb in COLORS.values()]
    image_vectors = embedder.encode_images(images)
    text_vectors = embedder.encode_text([f"a solid {name} image" for name in COLORS])
    assert image_vectors.shape == (3, DIM)
    assert np.linalg.norm(image_vectors, axis=1) == pytest.approx(1.0, abs=1e-5)
    assert np.linalg.norm(text_vectors, axis=1) == pytest.approx(1.0, abs=1e-5)
    best = (image_vectors @ text_vectors.T).argmax(axis=1)
    assert best.tolist() == [0, 1, 2]
