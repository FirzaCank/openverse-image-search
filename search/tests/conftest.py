import numpy as np
import pytest
from PIL import Image
from pymilvus import MilvusClient

COLORS = {"red": (255, 0, 0), "green": (0, 255, 0), "blue": (0, 0, 255)}


def _unit(vec: np.ndarray) -> np.ndarray:
    return vec / np.linalg.norm(vec)


class FakeEmbedder:
    """Image vector = mean colour in 3 dims. Text vector = colour word in the text."""

    def encode_images(self, images):
        out = []
        for img in images:
            vec = np.full(512, 1e-3)
            vec[:3] = np.asarray(img.convert("RGB"), dtype=float).reshape(-1, 3).mean(axis=0)
            out.append(_unit(vec))
        return np.array(out)

    def encode_text(self, texts):
        out = []
        for text in texts:
            vec = np.full(512, 1e-3)
            for word, rgb in COLORS.items():
                if word in text:
                    vec[:3] = rgb
            out.append(_unit(vec))
        return np.array(out)


@pytest.fixture
def embedder():
    return FakeEmbedder()


@pytest.fixture
def client(tmp_path):
    return MilvusClient(str(tmp_path / "milvus.db"))


@pytest.fixture
def images_dir(tmp_path):
    path = tmp_path / "images"
    path.mkdir()
    return path


def make_image(path, color):
    Image.new("RGB", (32, 32), COLORS[color]).save(path)
