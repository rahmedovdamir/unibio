import hashlib
import json
import math
import threading
from importlib.resources import files
from pathlib import Path

import cv2 as cv
import numpy as np

from unibio_engine.model import Extraction, PresentationDecision
from unibio_engine.pad import MiniFasNet

MANIFEST = json.loads(files("unibio_engine").joinpath("opencv-model.json").read_text())


def verify_model_files(directory: Path) -> dict[str, Path]:
    paths = {}
    for artifact in MANIFEST["artifacts"]:
        path = directory / artifact["filename"]
        if not path.is_file() or path.stat().st_size != artifact["size_bytes"]:
            raise ValueError(
                "Model weights are missing or have an invalid size; run tools/download_models.py"
            )
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        if digest != artifact["sha256"]:
            raise ValueError("Model weights checksum does not match the manifest")
        paths[artifact["role"]] = path
    return paths


class OpenCvModel:
    model_version = MANIFEST["model_version"]
    pad_model_version = MANIFEST["pad_model_version"]
    dimension = MANIFEST["embedding_dimension"]
    source = MANIFEST["source"]
    provider = MANIFEST["provider"]
    pad_available = False

    def __init__(self, directory: Path, *, pad_enabled: bool = False) -> None:
        paths = verify_model_files(directory)
        self._pad = MiniFasNet(directory) if pad_enabled else None
        self.pad_available = self._pad is not None
        if self._pad is not None:
            self.pad_model_version = self._pad.version
        policy = MANIFEST["quality"]
        cv.setNumThreads(1)
        self._lock = threading.Lock()
        self._detector = cv.FaceDetectorYN.create(
            str(paths["detector"]),
            "",
            (320, 320),
            policy["detector_confidence"],
            policy["nms_threshold"],
            policy["top_k"],
            cv.dnn.DNN_BACKEND_OPENCV,
            cv.dnn.DNN_TARGET_CPU,
        )
        self._recognizer = cv.FaceRecognizerSF.create(
            str(paths["recognizer"]),
            "",
            cv.dnn.DNN_BACKEND_OPENCV,
            cv.dnn.DNN_TARGET_CPU,
        )
        self._detector.detect(np.zeros((320, 320, 3), dtype=np.uint8))
        warm = self._recognizer.feature(np.zeros((112, 112, 3), dtype=np.uint8))
        if warm.size != self.dimension or not np.isfinite(warm).all():
            raise ValueError("Recognizer output does not match the model manifest")

    def extract(self, pixels: np.ndarray) -> Extraction:
        policy = MANIFEST["quality"]
        height, width = pixels.shape[:2]
        if min(height, width) < policy["min_face_pixels"]:
            return self._unsuitable()
        image = cv.cvtColor(pixels, cv.COLOR_RGB2BGR)
        scale = min(1.0, policy["detector_max_side"] / max(height, width))
        if scale < 1:
            image = cv.resize(
                image, (round(width * scale), round(height * scale)), interpolation=cv.INTER_AREA
            )
        if min(image.shape[:2]) < policy["min_face_pixels"]:
            return self._unsuitable()
        with self._lock:
            self._detector.setInputSize((image.shape[1], image.shape[0]))
            _, faces = self._detector.detect(image)
            if faces is None or len(faces) != 1:
                return self._unsuitable()
            face = faces[0]
            if not np.isfinite(face).all() or not self._quality_passed(image, face):
                return self._unsuitable()
            aligned = self._recognizer.alignCrop(image, face)
            embedding = self._recognizer.feature(aligned).reshape(-1).astype(np.float64)
        norm = np.linalg.norm(embedding)
        if embedding.size != self.dimension or not np.isfinite(norm) or norm == 0:
            raise RuntimeError("Recognizer produced an invalid embedding")
        return Extraction((embedding / norm).astype(np.float32), float(face[-1]), True)

    def evaluate_presentation(self, frames: list[np.ndarray]) -> PresentationDecision:
        if self._pad is None or not 3 <= len(frames) <= 10:
            return PresentationDecision.INCONCLUSIVE
        scores = []
        for pixels in frames:
            image = cv.cvtColor(pixels, cv.COLOR_RGB2BGR)
            height, width = image.shape[:2]
            scale = min(1.0, 640 / max(height, width))
            if scale < 1:
                image = cv.resize(image, (round(width * scale), round(height * scale)))
            with self._lock:
                self._detector.setInputSize((image.shape[1], image.shape[0]))
                _, faces = self._detector.detect(image)
            if faces is None or len(faces) != 1 or not self._quality_passed(image, faces[0]):
                return PresentationDecision.INCONCLUSIVE
            scores.append(self._pad.score(image, faces[0]))
        # Предварительные пороги доступны только в LOCAL_TEST. Требуется калибровка.
        if min(scores) >= 0.9:
            return PresentationDecision.PASS
        if min(scores) <= 0.1:
            return PresentationDecision.FAIL
        return PresentationDecision.INCONCLUSIVE

    @staticmethod
    def _quality_passed(image: np.ndarray, face: np.ndarray) -> bool:
        policy = MANIFEST["quality"]
        x, y, width, height = face[:4]
        if min(width, height) < policy["min_face_pixels"]:
            return False
        x0, y0 = max(0, int(x)), max(0, int(y))
        x1, y1 = min(image.shape[1], int(x + width)), min(image.shape[0], int(y + height))
        if x1 <= x0 or y1 <= y0:
            return False
        gray = cv.cvtColor(image[y0:y1, x0:x1], cv.COLOR_BGR2GRAY)
        brightness = float(gray.mean())
        sharpness = float(cv.Laplacian(gray, cv.CV_64F).var())
        eye_delta = face[6:8] - face[4:6]
        roll = math.degrees(math.atan2(abs(float(eye_delta[1])), abs(float(eye_delta[0]))))
        return (
            policy["min_brightness"] <= brightness <= policy["max_brightness"]
            and sharpness >= policy["min_sharpness"]
            and roll <= policy["max_eye_roll_degrees"]
        )

    @staticmethod
    def _unsuitable() -> Extraction:
        return Extraction(np.empty(0, dtype=np.float32), 0.0, False)
