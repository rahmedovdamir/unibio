import base64
import binascii
import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True, repr=False)
class MtlsMaterial:
    ca: bytes
    certificate: bytes
    key: bytes

    @classmethod
    def from_env(cls, prefix: str) -> "MtlsMaterial":
        try:
            values = []
            for name in ("CA", "CERT", "KEY"):
                with Path(os.environ[f"{prefix}_{name}"]).open("rb") as stream:
                    value = stream.read(65_537)
                if not value or len(value) > 65_536:
                    raise ValueError()
                values.append(value)
        except (KeyError, OSError, ValueError):
            raise ValueError("Incomplete or unreadable mTLS material") from None
        return cls(*values)


@dataclass(frozen=True, repr=False)
class Settings:
    signing_key: bytes
    bind_address: str = "0.0.0.0:9092"
    workers: int = 2
    provider: str = "opencv"
    pad_provider: str = "none"
    model_dir: Path = Path("models")
    issuer: str = "unibio-internal"
    audience: str = "biometric-engine-mock"
    subject: str = "biometric-service"
    mtls: MtlsMaterial | None = None

    def __post_init__(self) -> None:
        if self.pad_provider not in {"none", "minifasnet"}:
            raise ValueError("Unknown PAD provider")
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
        mtls = os.getenv("ENGINE_MTLS_REQUIRED", "false").lower()
        if mtls not in {"false", "true"}:
            raise ValueError("ENGINE_MTLS_REQUIRED must be true or false")
        if mtls == "false" and any(os.environ.get(f"ENGINE_MTLS_{name}") for name in ("CA", "CERT", "KEY")):
            raise ValueError("Engine certificates provided without enabling mTLS")
        return cls(
            signing_key=key,
            mtls=MtlsMaterial.from_env("ENGINE_MTLS") if mtls == "true" else None,
            bind_address=os.getenv("ENGINE_BIND_ADDRESS", "0.0.0.0:9092"),
            workers=int(os.getenv("ENGINE_WORKERS", "2")),
            provider=os.getenv("ENGINE_PROVIDER", "opencv"),
            pad_provider=os.getenv("ENGINE_PAD_PROVIDER", "none"),
            model_dir=Path(os.getenv("ENGINE_MODEL_DIR", "models")),
        )
