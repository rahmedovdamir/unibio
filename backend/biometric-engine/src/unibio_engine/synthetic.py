"""Только геометрические fixtures: этот провайдер не обрабатывает лица."""

import hashlib
import io
import json
from importlib.resources import files

import numpy as np
from PIL import Image

from unibio_engine.model import Extraction, PresentationDecision

MANIFEST = json.loads(files("unibio_engine").joinpath("model.json").read_text())
MODEL_VERSION = MANIFEST["model_version"]
PAD_MODEL_VERSION = MANIFEST["pad_model_version"]
DIMENSION = MANIFEST["embedding_dimension"]
SUBJECT_COUNT = MANIFEST["subject_count"]
FRAME_COUNT = MANIFEST["frame_count"]
SIZE = (MANIFEST["input_width"], MANIFEST["input_height"])


def fixture_pixels(subject: int, phase: int = 0) -> np.ndarray:
    if not 0 <= subject < SUBJECT_COUNT or not 0 <= phase < FRAME_COUNT:
        raise ValueError("Unknown synthetic fixture")
    seed = hashlib.sha256(f"{MODEL_VERSION}:{subject}:{phase}".encode()).digest()
    tiles = np.frombuffer(seed * 6, dtype=np.uint8).reshape(8, 8, 3)
    return np.repeat(np.repeat(tiles, 8, axis=0), 8, axis=1)


def fixture_png(subject: int, phase: int = 0) -> bytes:
    output = io.BytesIO()
    Image.fromarray(fixture_pixels(subject, phase)).save(output, format="PNG")
    return output.getvalue()


class SyntheticModel:
    model_version = MODEL_VERSION
    pad_model_version = PAD_MODEL_VERSION
    dimension = DIMENSION
    source = "MOCK"
    provider = MANIFEST["provider"]
    pad_available = True

    def __init__(self) -> None:
        self._fixtures = {
            hashlib.sha256(fixture_pixels(subject, phase).tobytes()).digest(): (subject, phase)
            for subject in range(SUBJECT_COUNT)
            for phase in range(FRAME_COUNT)
        }
        self._embeddings = tuple(self._embedding(subject) for subject in range(SUBJECT_COUNT))

    def recognize(self, pixels: np.ndarray) -> tuple[int, int] | None:
        if pixels.shape != (SIZE[1], SIZE[0], 3):
            return None
        return self._fixtures.get(hashlib.sha256(pixels.tobytes()).digest())

    def extract(self, pixels: np.ndarray) -> Extraction:
        fixture = self.recognize(pixels)
        if fixture is None:
            return Extraction(np.empty(0, dtype=np.float32), 0.0, False)
        return Extraction(self._embeddings[fixture[0]].copy(), 1.0, True)

    def evaluate_presentation(self, frames: list[np.ndarray]) -> PresentationDecision:
        recognized = [self.recognize(frame) for frame in frames]
        if any(fixture is None for fixture in recognized):
            return PresentationDecision.INCONCLUSIVE
        expected = [(recognized[0][0], phase) for phase in range(FRAME_COUNT)]
        return PresentationDecision.PASS if recognized == expected else PresentationDecision.FAIL

    @staticmethod
    def _embedding(subject: int) -> np.ndarray:
        raw = hashlib.shake_256(f"{MODEL_VERSION}:{subject}".encode()).digest(DIMENSION)
        values = np.frombuffer(raw, dtype=np.uint8).astype(np.float64) - 127.5
        return (values / np.linalg.norm(values)).astype(np.float32)
