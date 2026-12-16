import base64
import json
from pathlib import Path

import jsonschema
import pytest

from unibio_engine.config import Settings


def test_real_mode_and_missing_key_are_rejected(monkeypatch):
    monkeypatch.setenv("ENGINE_MODE", "pulse")
    with pytest.raises(ValueError, match="Only the isolated mock"):
        Settings.from_env()
    monkeypatch.setenv("ENGINE_MODE", "mock")
    monkeypatch.delenv("ENGINE_SERVICE_IDENTITY_SIGNING_KEY", raising=False)
    with pytest.raises(ValueError, match="valid Base64"):
        Settings.from_env()


@pytest.mark.parametrize("key", ["not-base64", base64.b64encode(b"short").decode()])
def test_invalid_keys_are_rejected(monkeypatch, key):
    monkeypatch.setenv("ENGINE_SERVICE_IDENTITY_SIGNING_KEY", key)
    with pytest.raises(ValueError):
        Settings.from_env()


def test_secret_is_not_present_in_settings_repr(monkeypatch):
    key = b"secret-engine-test-key-at-least-32-bytes"
    monkeypatch.setenv("ENGINE_SERVICE_IDENTITY_SIGNING_KEY", base64.b64encode(key).decode())
    settings = Settings.from_env()
    assert key.decode() not in repr(settings)
    assert settings.audience == "biometric-engine-mock"


@pytest.mark.parametrize("workers", [0, 17])
def test_unbounded_worker_configuration_is_rejected(workers):
    with pytest.raises(ValueError):
        Settings(signing_key=b"k" * 32, workers=workers)


def test_model_manifest_matches_the_versioned_contract():
    from unibio_engine.synthetic import MANIFEST

    root = Path(__file__).resolve().parents[3]
    schema = json.loads((root / "contracts/models/engine-manifest.schema.json").read_text())
    jsonschema.Draft202012Validator.check_schema(schema)
    jsonschema.validate(MANIFEST, schema)
    from unibio_engine.opencv_model import MANIFEST as OPENCV_MANIFEST

    jsonschema.validate(OPENCV_MANIFEST, schema)
