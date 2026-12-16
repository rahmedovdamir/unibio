"""Генерация Python-контрактов из общего protobuf без копирования исходников."""

import sys
from pathlib import Path

from grpc_tools import protoc

engine_root = Path(__file__).resolve().parents[1]
proto_root = engine_root.parent / "shared" / "src" / "main" / "proto"
source = proto_root / "com" / "unibio" / "engine" / "v1" / "biometric_engine.proto"
result = protoc.main(
    [
        "grpc_tools.protoc",
        f"-I{proto_root}",
        f"--python_out={engine_root / 'src'}",
        f"--grpc_python_out={engine_root / 'src'}",
        str(source),
    ]
)
sys.exit(result)
