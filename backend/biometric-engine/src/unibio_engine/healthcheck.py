import time

import grpc
import jwt

from com.unibio.engine.v1 import biometric_engine_pb2 as pb
from com.unibio.engine.v1 import biometric_engine_pb2_grpc as rpc
from unibio_engine.config import Settings


def main() -> None:
    settings = Settings.from_env()
    now = int(time.time())
    token = jwt.encode(
        {
            "iss": settings.issuer,
            "aud": settings.audience,
            "sub": settings.subject,
            "iat": now,
            "exp": now + 10,
        },
        settings.signing_key,
        algorithm="HS256",
    )
    port = settings.bind_address.rsplit(":", 1)[1]
    with grpc.insecure_channel(f"127.0.0.1:{port}") as channel:
        info = rpc.BiometricEngineStub(channel).GetModelInfo(
            pb.GetModelInfoRequest(), timeout=2, metadata=[("authorization", f"Bearer {token}")]
        )
        if not info.ready or info.source not in {pb.ENGINE_SOURCE_MOCK, pb.ENGINE_SOURCE_LOCAL_TEST}:
            raise SystemExit(1)


if __name__ == "__main__":
    main()
