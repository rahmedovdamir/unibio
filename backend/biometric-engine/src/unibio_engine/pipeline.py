import io
import warnings

import numpy as np
from PIL import Image, ImageOps, UnidentifiedImageError

from unibio_engine.model import Extraction, Model, PresentationDecision

MAX_REQUEST_BYTES = 5 * 1024 * 1024
MAX_IMAGE_BYTES = 1024 * 1024
MAX_FRAMES = 5
MAX_PIXELS = 4 * 1024 * 1024
MAX_SIDE = 2048


class InvalidInput(ValueError):
    pass


class IncompatibleModel(ValueError):
    pass


class Pipeline:
    def __init__(self, model: Model) -> None:
        self.model = model

    def extract(self, image: bytes, model_version: str) -> Extraction:
        self._require_version(model_version, self.model.model_version)
        return self.model.extract(self.decode(image))

    def evaluate_presentation(
        self, frames: list[bytes], challenge_context: str, pad_model_version: str
    ) -> PresentationDecision:
        self._require_version(pad_model_version, self.model.pad_model_version)
        if not challenge_context.strip() or len(challenge_context.encode()) > 256:
            raise InvalidInput("Challenge context is required and must fit 256 bytes")
        if not 1 <= len(frames) <= MAX_FRAMES or sum(map(len, frames)) > MAX_REQUEST_BYTES:
            raise InvalidInput("Capture exceeds frame count or byte limit")
        return self.model.evaluate_presentation([self.decode(frame) for frame in frames])

    def compare(
        self, reference: list[float], probe: list[float], reference_version: str, probe_version: str
    ) -> float:
        self._require_version(reference_version, self.model.model_version)
        self._require_version(probe_version, self.model.model_version)
        a, b = self._normalize(reference), self._normalize(probe)
        return float(np.clip(np.dot(a, b), -1.0, 1.0))

    @staticmethod
    def decode(payload: bytes) -> np.ndarray:
        if not payload or len(payload) > MAX_IMAGE_BYTES:
            raise InvalidInput("Image exceeds byte limit or is empty")
        try:
            with warnings.catch_warnings():
                warnings.simplefilter("error", Image.DecompressionBombWarning)
                with Image.open(io.BytesIO(payload), formats=["PNG", "JPEG"]) as image:
                    width, height = image.size
                    if (
                        width > MAX_SIDE
                        or height > MAX_SIDE
                        or width * height > MAX_PIXELS
                        or image.mode != "RGB"
                        or getattr(image, "n_frames", 1) != 1
                    ):
                        raise InvalidInput("Unsupported image dimensions, mode or animation")
                    image.load()
                    return np.array(ImageOps.exif_transpose(image), dtype=np.uint8)
        except (
            UnidentifiedImageError,
            OSError,
            SyntaxError,
            ValueError,
            Image.DecompressionBombError,
            Image.DecompressionBombWarning,
        ):
            raise InvalidInput("Image could not be decoded") from None

    @staticmethod
    def _require_version(actual: str, expected: str) -> None:
        if actual != expected:
            raise IncompatibleModel("Model version is unsupported or incompatible")

    def _normalize(self, values: list[float]) -> np.ndarray:
        if len(values) != self.model.dimension:
            raise InvalidInput("Embedding dimension is invalid")
        vector = np.asarray(values, dtype=np.float64)
        if not np.isfinite(vector).all():
            raise InvalidInput("Embedding must contain finite values")
        norm = np.linalg.norm(vector)
        if not np.isfinite(norm) or norm == 0:
            raise InvalidInput("Embedding norm is invalid")
        return vector / norm
