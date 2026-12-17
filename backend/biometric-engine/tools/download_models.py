"""Явная загрузка зафиксированных весов; runtime никогда не загружает модели."""

import argparse
import hashlib
import json
import tempfile
import urllib.request
from pathlib import Path


def download(url: str, destination: Path, size: int, expected_hash: str) -> None:
    if destination.exists():
        with destination.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() == expected_hash:
                destination.chmod(0o644)
                return
        raise ValueError("Existing model has an unexpected checksum")
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(dir=destination.parent, delete=False) as output:
            temporary = Path(output.name)
            digest, received = hashlib.sha256(), 0
            with urllib.request.urlopen(url, timeout=30) as response:
                while chunk := response.read(64 * 1024):
                    received += len(chunk)
                    if received > size:
                        raise ValueError("Download exceeds the pinned model size")
                    digest.update(chunk)
                    output.write(chunk)
            if received != size or digest.hexdigest() != expected_hash:
                raise ValueError("Downloaded weights do not match the pinned manifest")
        temporary.chmod(0o644)
        temporary.replace(destination)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main() -> None:
    parser = argparse.ArgumentParser(description="Download pinned OpenCV YuNet and SFace weights")
    parser.add_argument("--pad", action="store_true", help="Download pinned CPU PAD MiniFASNetV2")
    parser.add_argument("--directory", type=Path, default=Path("models"))
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    manifest = json.loads((root / "src/unibio_engine/opencv-model.json").read_text())
    args.directory.mkdir(parents=True, exist_ok=True)
    artifacts = list(manifest["artifacts"])
    if args.pad:
        artifacts.append(json.loads((root / "src/unibio_engine/pad-model.json").read_text()))
    for artifact in artifacts:
        download(
            artifact["url"], args.directory / artifact["filename"], artifact["size_bytes"], artifact["sha256"]
        )
        print(f"Verified {artifact['filename']}")


if __name__ == "__main__":
    main()
