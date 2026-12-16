import base64
import binascii
import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True, repr=False)
class Settings:
    signing_key: bytes
    bind_address: str = "0.0.0.0:9092"
    workers: int = 2
    provider: str = "opencv"
    model_dir: Path = Path("models")
    issuer: str = "unibio-internal"
    audience: str = "biometric-engine-mock"
    subject: str = "biometric-service"

    def __post_init__(self) -> None:
        if self.provider not in {"opencv", "synthetic"}:
            raise ValueError("Unknown Engine provider")
        if len(self.signing_key) < 32 or not 1 <= self.workers <= 16:
            raise ValueError("A key of at least 32 bytes and 1..16 workers are required")

    @classmethod
    def from_env(cls) -> "Settings":
        if os.getenv("ENGINE_MODE", "mock") != "mock":
            raise ValueError("Only the isolated mock engine is implemented")
        try:
            key = base64.b64decode(os.environ["ENGINE_SERVICE_IDENTITY_SIGNING_KEY"], validate=True)
        except (KeyError, ValueError, binascii.Error):
            raise ValueError("ENGINE_SERVICE_IDENTITY_SIGNING_KEY must be valid Base64") from None
        return cls(
            signing_key=key,
            bind_address=os.getenv("ENGINE_BIND_ADDRESS", "0.0.0.0:9092"),
            workers=int(os.getenv("ENGINE_WORKERS", "2")),
            provider=os.getenv("ENGINE_PROVIDER", "opencv"),
            model_dir=Path(os.getenv("ENGINE_MODEL_DIR", "models")),
        )
