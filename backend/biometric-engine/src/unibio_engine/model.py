from dataclasses import dataclass
from enum import Enum
from typing import Protocol

import numpy as np


class PresentationDecision(Enum):
    PASS = "PASS"
    FAIL = "FAIL"
    INCONCLUSIVE = "INCONCLUSIVE"


@dataclass(frozen=True, repr=False)
class Extraction:
    embedding: np.ndarray
    quality_score: float
    quality_passed: bool


class Model(Protocol):
    model_version: str
    pad_model_version: str
    dimension: int
    source: str
    provider: str
    pad_available: bool

    def extract(self, pixels: np.ndarray) -> Extraction: ...
    def evaluate_presentation(self, frames: list[np.ndarray]) -> PresentationDecision: ...
