import threading

import numpy as np
import pytest

from unibio_engine.pad import MiniFasNet


class Network:
    def __init__(self, logits):
        self.logits = np.array(logits, dtype=np.float32)
        self.blob = None

    def setInput(self, blob):
        self.blob = blob

    def forward(self):
        return self.logits


def model(logits):
    value = MiniFasNet.__new__(MiniFasNet)
    value._net = Network(logits)
    value._lock = threading.Lock()
    return value


def test_live_is_class_one_with_stable_softmax_and_bgr_raw_pixels():
    pad = model([1000, 1002, 1000])
    image = np.full((100, 100, 3), [10, 20, 30], dtype=np.uint8)
    score = pad.score(image, np.array([20, 20, 40, 40]))
    assert score == pytest.approx(np.exp(2) / (np.exp(2) + 2))
    assert pad._net.blob.shape == (1, 3, 80, 80)
    np.testing.assert_array_equal(pad._net.blob[0, :, 0, 0], [10, 20, 30])


@pytest.mark.parametrize("logits", [[1, 2], [1, np.nan, 2], [np.inf, 2, 3]])
def test_invalid_outputs_do_not_become_a_success(logits):
    with pytest.raises(ValueError):
        model(logits)._predict(np.zeros((80, 80, 3), dtype=np.uint8))


def test_invalid_crops_are_rejected():
    pad = model([1, 2, 3])
    image = np.zeros((80, 80, 3), dtype=np.uint8)
    for box in [[0, 0, 0, 5], [0, 0, np.nan, 5], [500, 500, 5, 5]]:
        with pytest.raises(ValueError):
            pad.score(image, np.array(box))
