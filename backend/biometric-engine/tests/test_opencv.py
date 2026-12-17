import io
import os
from pathlib import Path
from types import SimpleNamespace

import cv2 as cv
import grpc
import numpy as np
import pytest
from PIL import Image
from test_grpc import KEY, call, status

from com.unibio.engine.v1 import biometric_engine_pb2 as pb
from com.unibio.engine.v1 import biometric_engine_pb2_grpc as rpc
from unibio_engine.config import Settings
from unibio_engine.model import PresentationDecision
from unibio_engine.opencv_model import MANIFEST, OpenCvModel, verify_model_files
from unibio_engine.pipeline import Pipeline
from unibio_engine.server import create_server
from unibio_engine.synthetic import fixture_pixels, fixture_png

FACE = np.array([8, 8, 48, 48, 20, 24, 44, 24, 32, 32, 20, 45, 44, 45, 0.99], dtype=np.float32)


class Detector:
    faces = np.array([FACE])

    def setInputSize(self, size):
        self.size = size

    def detect(self, image):
        return None, self.faces


class Recognizer:
    def alignCrop(self, image, face):
        return image

    def feature(self, image):
        return np.arange(1, 129, dtype=np.float32).reshape(1, 128)


@pytest.fixture
def model(monkeypatch, tmp_path):
    monkeypatch.setattr(
        "unibio_engine.opencv_model.verify_model_files",
        lambda _: {"detector": tmp_path / "detector", "recognizer": tmp_path / "recognizer"},
    )
    monkeypatch.setattr(cv, "FaceDetectorYN", SimpleNamespace(create=lambda *_: Detector()))
    monkeypatch.setattr(cv, "FaceRecognizerSF", SimpleNamespace(create=lambda *_: Recognizer()))
    return OpenCvModel(tmp_path)


def test_opencv_extract_aligns_and_returns_a_normalized_128_dimensional_vector(model):
    result = model.extract(fixture_pixels(1))
    assert result.quality_passed
    assert result.embedding.shape == (128,)
    assert result.embedding.dtype == np.float32
    assert np.linalg.norm(result.embedding) == pytest.approx(1)
    assert model.source == "LOCAL_TEST" and not model.pad_available


@pytest.mark.parametrize("faces", [None, np.array([FACE, FACE])])
def test_zero_or_multiple_faces_cannot_produce_a_template(model, faces):
    model._detector.faces = faces
    result = model.extract(fixture_pixels(1))
    assert not result.quality_passed and result.embedding.size == 0


@pytest.mark.parametrize(
    "pixels",
    [
        np.zeros((64, 64, 3), dtype=np.uint8),
        np.full((64, 64, 3), 255, dtype=np.uint8),
        np.full((64, 64, 3), 128, dtype=np.uint8),
    ],
)
def test_dark_bright_and_blurry_capture_is_rejected(model, pixels):
    assert not model.extract(pixels).quality_passed


def test_small_face_and_tilted_capture_are_rejected(model):
    face = FACE.copy()
    face[2] = 15
    model._detector.faces = np.array([face])
    assert not model.extract(fixture_pixels(1)).quality_passed
    face = FACE.copy()
    face[7] = face[5] + 30
    model._detector.faces = np.array([face])
    assert not model.extract(fixture_pixels(1)).quality_passed


def test_opencv_never_treats_the_synthetic_pad_sequence_as_real_liveness(model):
    frames = [fixture_pixels(0, phase) for phase in range(3)]
    assert model.evaluate_presentation(frames) == PresentationDecision.INCONCLUSIVE


def test_pipeline_accepts_jpeg_and_uses_the_selected_model_dimension(model):
    output = io.BytesIO()
    Image.fromarray(fixture_pixels(1)).save(output, format="JPEG")
    pipeline = Pipeline(model)
    result = pipeline.extract(output.getvalue(), model.model_version)
    assert result.quality_passed and len(result.embedding) == 128
    assert pipeline.compare(
        result.embedding, result.embedding, model.model_version, model.model_version
    ) == pytest.approx(1)


def test_missing_or_corrupted_weights_are_rejected_before_inference(tmp_path):
    with pytest.raises(ValueError, match="missing"):
        verify_model_files(tmp_path)
    artifact = MANIFEST["artifacts"][0]
    path = tmp_path / artifact["filename"]
    path.write_bytes(b"x" * artifact["size_bytes"])
    with pytest.raises(ValueError, match="checksum"):
        verify_model_files(tmp_path)


def test_opencv_rpc_keeps_local_templates_separate_from_synthetic(model, monkeypatch):
    monkeypatch.setattr("unibio_engine.server.OpenCvModel", lambda _, **kwargs: model)
    server = create_server(Settings(signing_key=KEY, provider="opencv"))
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    try:
        with grpc.insecure_channel(f"127.0.0.1:{port}") as channel:
            client = rpc.BiometricEngineStub(channel)
            info = call(client.GetModelInfo, pb.GetModelInfoRequest())
            assert info.source == pb.ENGINE_SOURCE_LOCAL_TEST and not info.pad_available
            assert info.embedding_dimension == 128
            result = call(
                client.Extract, pb.ExtractRequest(image=fixture_png(0), model_version=model.model_version)
            )
            assert result.quality_passed and len(result.embedding) == 128
            assert result.source == pb.ENGINE_SOURCE_LOCAL_TEST
            synthetic = pb.VersionedEmbedding(
                values=[1] * 128, model_version=model.model_version, source=pb.ENGINE_SOURCE_MOCK
            )
            status(
                grpc.StatusCode.FAILED_PRECONDITION,
                lambda: call(client.Compare, pb.CompareRequest(reference=synthetic, probe=synthetic)),
            )
            presentation = call(
                client.EvaluatePresentation,
                pb.PresentationRequest(
                    frames=[fixture_png(0, phase) for phase in range(3)],
                    challenge_context="challenge",
                    pad_model_version=model.pad_model_version,
                ),
            )
            assert presentation.decision == pb.PresentationResponse.DECISION_INCONCLUSIVE
    finally:
        server.stop(grace=0).wait(timeout=3)


@pytest.mark.models
@pytest.mark.skipif(
    not os.getenv("ENGINE_TEST_MODEL_DIR"), reason="Set ENGINE_TEST_MODEL_DIR for real ONNX weights"
)
def test_pinned_weights_load_warm_up_and_serve_cpu_rpc(monkeypatch):
    directory = Path(os.environ["ENGINE_TEST_MODEL_DIR"])
    server = create_server(Settings(signing_key=KEY, provider="opencv", model_dir=directory))
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    try:
        with grpc.insecure_channel(f"127.0.0.1:{port}") as channel:
            client = rpc.BiometricEngineStub(channel)
            info = call(client.GetModelInfo, pb.GetModelInfoRequest())
            assert info.ready and info.provider == "opencv-yunet-sface"
            assert info.embedding_dimension == 128 and info.source == pb.ENGINE_SOURCE_LOCAL_TEST
            assert not info.pad_available
            image = io.BytesIO()
            Image.new("RGB", (320, 320), (128, 128, 128)).save(image, format="PNG")
            request = pb.ExtractRequest(image=image.getvalue(), model_version=info.model_version)
            result = call(client.Extract, request)
            assert not result.quality_passed and not result.embedding
            presentation = call(
                client.EvaluatePresentation,
                pb.PresentationRequest(
                    frames=[image.getvalue()],
                    challenge_context="server-challenge",
                    pad_model_version=info.pad_model_version,
                ),
            )
            assert presentation.decision == pb.PresentationResponse.DECISION_INCONCLUSIVE
        import base64

        from unibio_engine.healthcheck import main as healthcheck

        monkeypatch.setenv("ENGINE_SERVICE_IDENTITY_SIGNING_KEY", base64.b64encode(KEY).decode())
        monkeypatch.setenv("ENGINE_BIND_ADDRESS", f"127.0.0.1:{port}")
        healthcheck()
    finally:
        server.stop(grace=0).wait(timeout=3)
