import io
import runpy
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import grpc
import jwt
import pytest
from PIL import Image

from com.unibio.engine.v1 import biometric_engine_pb2 as pb
from com.unibio.engine.v1 import biometric_engine_pb2_grpc as rpc
from unibio_engine.config import MtlsMaterial, Settings
from unibio_engine.pipeline import MAX_REQUEST_BYTES, Pipeline
from unibio_engine.server import bind_server, create_server
from synthetic import DIMENSION, MODEL_VERSION, PAD_MODEL_VERSION, SyntheticModel, fixture_png

KEY = b"engine-test-signing-key-only-32-bytes"


@pytest.fixture(autouse=True)
def synthetic_model(monkeypatch):
    monkeypatch.setattr("unibio_engine.server.OpenCvModel", lambda *args, **kwargs: SyntheticModel())


def auth(**overrides):
    now = int(time.time())
    claims = {
        "iss": "unibio-internal",
        "aud": "biometric-engine",
        "sub": "biometric-service",
        "iat": now,
        "exp": now + 60,
    }
    claims.update(overrides)
    token = jwt.encode(claims, KEY, algorithm="HS256")
    return [("authorization", f"Bearer {token}")]


@pytest.fixture
def client():
    server = create_server(Settings(signing_key=KEY, workers=2))
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    with grpc.insecure_channel(f"127.0.0.1:{port}") as channel:
        grpc.channel_ready_future(channel).result(timeout=3)
        yield rpc.BiometricEngineStub(channel)
    server.stop(grace=0).wait(timeout=3)


def call(method, request, metadata=None, timeout=2):
    return method(request, metadata=auth() if metadata is None else metadata, timeout=timeout)


def status(expected, action):
    with pytest.raises(grpc.RpcError) as error:
        action()
    assert error.value.code() == expected


def extract_request(subject=0):
    return pb.ExtractRequest(image=fixture_png(subject), model_version=MODEL_VERSION)


def test_mtls_requires_trusted_certificate_and_correct_peer_name(tmp_path):
    module = runpy.run_path(str(Path(__file__).resolve().parents[3] / "tools" / "dev_engine_mtls.py"))
    trusted, foreign = tmp_path / "trusted", tmp_path / "foreign"
    module["issue"](trusted, test_peers=True)
    module["issue"](foreign)
    ca = (trusted / "ca.crt").read_bytes()
    material = MtlsMaterial(ca, (trusted / "engine.crt").read_bytes(), (trusted / "engine.key").read_bytes())
    settings = Settings(signing_key=KEY, bind_address="127.0.0.1:0", mtls=material)
    server = create_server(settings)
    host = f"127.0.0.1:{bind_server(server, settings)}"
    server.start()
    try:
        def channel(root, name, expected_ca=ca):
            creds = grpc.ssl_channel_credentials(
                expected_ca, (root / f"{name}.key").read_bytes(), (root / f"{name}.crt").read_bytes()
            )
            return grpc.secure_channel(host, creds)

        with channel(trusted, "client") as connected:
            stub = rpc.BiometricEngineStub(connected)
            assert call(stub.GetModelInfo, pb.GetModelInfoRequest()).ready
        with channel(trusted, "other") as connected:
            status(grpc.StatusCode.PERMISSION_DENIED,
                   lambda: call(rpc.BiometricEngineStub(connected).GetModelInfo, pb.GetModelInfoRequest()))
        with channel(trusted, "probe") as connected:
            probe_stub = rpc.BiometricEngineStub(connected)
            assert call(probe_stub.GetModelInfo, pb.GetModelInfoRequest(), auth(sub="biometric-engine-probe")).ready
            status(grpc.StatusCode.PERMISSION_DENIED, lambda: call(probe_stub.Extract, extract_request()))
        with channel(foreign, "client") as connected:
            status(grpc.StatusCode.UNAVAILABLE,
                   lambda: call(rpc.BiometricEngineStub(connected).GetModelInfo, pb.GetModelInfoRequest()))
        with channel(trusted, "client", (foreign / "ca.crt").read_bytes()) as connected:
            status(grpc.StatusCode.UNAVAILABLE,
                   lambda: call(rpc.BiometricEngineStub(connected).GetModelInfo, pb.GetModelInfoRequest()))
        with grpc.insecure_channel(host) as connected:
            status(grpc.StatusCode.UNAVAILABLE,
                   lambda: call(rpc.BiometricEngineStub(connected).GetModelInfo, pb.GetModelInfoRequest()))
    finally:
        server.stop(grace=0).wait(timeout=3)


def test_full_synthetic_rpc_pipeline_returns_explicit_mock_source(client):
    info = call(client.GetModelInfo, pb.GetModelInfoRequest())
    assert info.ready and info.source == pb.ENGINE_SOURCE_MOCK
    assert info.model_version == MODEL_VERSION and info.embedding_dimension == DIMENSION
    reference = call(client.Extract, extract_request(1))
    assert reference.quality_passed and reference.source == pb.ENGINE_SOURCE_MOCK
    presentation = call(
        client.EvaluatePresentation,
        pb.PresentationRequest(
            frames=[fixture_png(1, phase) for phase in range(3)],
            challenge_context="server-owned-context",
            pad_model_version=PAD_MODEL_VERSION,
        ),
    )
    assert presentation.decision == pb.PresentationResponse.DECISION_PASS
    assert presentation.source == pb.ENGINE_SOURCE_MOCK
    embedding = pb.VersionedEmbedding(
        values=reference.embedding, model_version=reference.model_version, source=reference.source
    )
    similarity = call(client.Compare, pb.CompareRequest(reference=embedding, probe=embedding))
    assert similarity.similarity == pytest.approx(1)
    assert similarity.source == pb.ENGINE_SOURCE_MOCK


@pytest.mark.parametrize(
    "metadata",
    [
        [],
        [("authorization", "Bearer invalid")],
        auth(aud="real-engine"),
        auth(exp=int(time.time()) - 1),
        auth(exp=int(time.time()) + 600),
        auth(iat=True),
        auth(exp={}),
    ],
)
def test_unauthenticated_or_wrong_environment_calls_are_rejected(client, metadata):
    status(grpc.StatusCode.UNAUTHENTICATED, lambda: call(client.Extract, extract_request(), metadata))


def test_duplicate_metadata_and_another_service_are_rejected(client):
    status(
        grpc.StatusCode.UNAUTHENTICATED,
        lambda: call(client.GetModelInfo, pb.GetModelInfoRequest(), auth() * 2),
    )
    status(
        grpc.StatusCode.PERMISSION_DENIED,
        lambda: call(client.Extract, extract_request(), auth(sub="attendance-service")),
    )


def test_deadline_is_required(client):
    status(grpc.StatusCode.INVALID_ARGUMENT, lambda: call(client.Extract, extract_request(), timeout=None))


def test_versions_source_and_vector_dimension_fail_closed(client):
    status(
        grpc.StatusCode.FAILED_PRECONDITION,
        lambda: call(client.Extract, pb.ExtractRequest(image=fixture_png(0), model_version="unknown")),
    )
    unknown_source = pb.VersionedEmbedding(values=[1] * DIMENSION, model_version=MODEL_VERSION)
    status(
        grpc.StatusCode.FAILED_PRECONDITION,
        lambda: call(client.Compare, pb.CompareRequest(reference=unknown_source, probe=unknown_source)),
    )
    short = pb.VersionedEmbedding(values=[1], model_version=MODEL_VERSION, source=pb.ENGINE_SOURCE_MOCK)
    status(
        grpc.StatusCode.INVALID_ARGUMENT,
        lambda: call(client.Compare, pb.CompareRequest(reference=short, probe=short)),
    )


def test_protobuf_transport_enforces_request_size(client):
    request = pb.ExtractRequest(image=b"x" * (MAX_REQUEST_BYTES + 1), model_version=MODEL_VERSION)
    status(grpc.StatusCode.RESOURCE_EXHAUSTED, lambda: call(client.Extract, request))


def test_unknown_images_do_not_pass_extraction_or_presentation(client):
    output = io.BytesIO()
    Image.new("RGB", (64, 64)).save(output, format="PNG")
    result = call(client.Extract, pb.ExtractRequest(image=output.getvalue(), model_version=MODEL_VERSION))
    assert not result.quality_passed and not result.embedding
    pad = call(
        client.EvaluatePresentation,
        pb.PresentationRequest(
            frames=[output.getvalue()] * 3, challenge_context="challenge", pad_model_version=PAD_MODEL_VERSION
        ),
    )
    assert pad.decision == pb.PresentationResponse.DECISION_INCONCLUSIVE


def test_errors_and_logs_do_not_contain_inputs_or_token(client, caplog):
    secret_image = b"image-that-must-not-leak"
    metadata = auth()
    with pytest.raises(grpc.RpcError) as error:
        call(client.Extract, pb.ExtractRequest(image=secret_image, model_version=MODEL_VERSION), metadata)
    assert error.value.code() == grpc.StatusCode.INVALID_ARGUMENT
    assert secret_image.decode() not in error.value.details() + caplog.text
    assert metadata[0][1] not in error.value.details() + caplog.text


def test_overload_is_rejected_without_an_unbounded_queue(monkeypatch):
    entered, release = threading.Event(), threading.Event()
    original = Pipeline.extract

    def blocked(self, *args):
        entered.set()
        assert release.wait(timeout=5)
        return original(self, *args)

    monkeypatch.setattr(Pipeline, "extract", blocked)
    server = create_server(Settings(signing_key=KEY, workers=1))
    port = server.add_insecure_port("127.0.0.1:0")
    server.start()
    try:
        with (
            grpc.insecure_channel(f"127.0.0.1:{port}") as channel,
            ThreadPoolExecutor(max_workers=1) as executor,
        ):
            stub = rpc.BiometricEngineStub(channel)
            first = executor.submit(call, stub.Extract, extract_request())
            try:
                assert entered.wait(timeout=3)
                status(grpc.StatusCode.RESOURCE_EXHAUSTED, lambda: call(stub.Extract, extract_request()))
            finally:
                release.set()
            assert first.result(timeout=3).quality_passed
    finally:
        release.set()
        server.stop(grace=0).wait(timeout=3)


def test_expired_computation_is_not_returned_as_success(client, monkeypatch):
    original = Pipeline.extract

    def delayed(self, *args):
        time.sleep(0.1)
        return original(self, *args)

    monkeypatch.setattr(Pipeline, "extract", delayed)
    status(grpc.StatusCode.DEADLINE_EXCEEDED, lambda: call(client.Extract, extract_request(), timeout=0.02))


def test_unexpected_computation_errors_do_not_leak_details(client, monkeypatch, caplog):
    def broken(*_):
        raise RuntimeError("sensitive-model-input")

    monkeypatch.setattr(Pipeline, "extract", broken)
    with pytest.raises(grpc.RpcError) as error:
        call(client.Extract, extract_request())
    assert error.value.code() == grpc.StatusCode.INTERNAL
    assert "sensitive-model-input" not in error.value.details() + caplog.text
    assert "type=RuntimeError" in caplog.text
