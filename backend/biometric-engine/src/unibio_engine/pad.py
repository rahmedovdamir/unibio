"""CPU PAD MiniFASNetV2 с фиксированным preprocessing и проверкой весов."""

import hashlib
import threading
from pathlib import Path

import cv2 as cv
import numpy as np


class MiniFasNet:
    filename = "MiniFASNetV2.onnx"
    sha256 = "b32929adc2d9c34b9486f8c4c7bc97c1b69bc0ea9befefc380e4faae4e463907"
    version = "minifasnet-v2-onnx-b32929ad"

    def __init__(self, directory: Path) -> None:
        path = directory / self.filename
        if path.stat().st_size != 1743581:
            raise ValueError("Invalid PAD weights size")
        with path.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != self.sha256:
                raise ValueError("Invalid PAD weights checksum")
        self._net = cv.dnn.readNetFromONNX(str(path))
        self._net.setPreferableBackend(cv.dnn.DNN_BACKEND_OPENCV)
        self._net.setPreferableTarget(cv.dnn.DNN_TARGET_CPU)
        self._lock = threading.Lock()
        self._predict(np.zeros((80, 80, 3), dtype=np.uint8))

    def _predict(self, crop: np.ndarray) -> float:
        # Upstream ожидает BGR 0..255, без нормализации, live имеет индекс 1.
        blob = cv.dnn.blobFromImage(crop, scalefactor=1.0, size=(80, 80), swapRB=False)
        with self._lock:
            self._net.setInput(blob)
            logits = self._net.forward().reshape(-1).astype(np.float64)
        if logits.size != 3 or not np.isfinite(logits).all():
            raise ValueError("Invalid PAD output")
        probabilities = np.exp(logits - logits.max())
        return float(probabilities[1] / probabilities.sum())

    def score(self, image: np.ndarray, bbox: np.ndarray) -> float:
        height, width = image.shape[:2]
        x, y, face_width, face_height = bbox[:4]
        if not np.isfinite(bbox[:4]).all() or min(face_width, face_height) <= 0:
            raise ValueError("Invalid PAD crop")
        scale = min(2.7, (height - 1) / face_height, (width - 1) / face_width)
        cx, cy = x + face_width / 2, y + face_height / 2
        x0, y0 = max(0, int(cx - face_width * scale / 2)), max(0, int(cy - face_height * scale / 2))
        x1 = min(width - 1, int(cx + face_width * scale / 2))
        y1 = min(height - 1, int(cy + face_height * scale / 2))
        if x1 <= x0 or y1 <= y0:
            raise ValueError("Empty PAD crop")
        return self._predict(image[y0:y1 + 1, x0:x1 + 1])
