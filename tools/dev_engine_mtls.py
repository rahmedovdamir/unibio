"""Выдача отдельных тестовых Engine, Biometric и probe сертификатов. Не использовать в production."""

import argparse
import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory


def openssl(*args):
    subprocess.run(["openssl", *map(str, args)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)


def issue(output: Path, test_peers: bool = False):
    peers = {
        "engine": ("serverAuth", "DNS:biometric-engine,DNS:localhost,IP:127.0.0.1"),
        "client": ("clientAuth", "URI:spiffe://unibio.mock/biometric-service"),
        "probe": ("clientAuth", "URI:spiffe://unibio.mock/biometric-engine-probe"),
    }
    if test_peers:
        peers["other"] = ("clientAuth", "URI:spiffe://unibio.mock/attendance-service")
    _issue(output, peers, "Engine")


def issue_verification(output: Path):
    _issue(output, {
        "server": ("serverAuth", "DNS:biometric-service,DNS:localhost,IP:127.0.0.1"),
        "attendance": ("clientAuth", "URI:spiffe://unibio.mock/attendance-service"),
        "integration": ("clientAuth", "URI:spiffe://unibio.mock/mirea-integration-service"),
        "wrong": ("clientAuth", "URI:spiffe://unibio.mock/verification-probe"),
    }, "Verification")


def _issue(output: Path, peers: dict, component: str):
    output.mkdir(mode=0o700)
    try:
        # Каждый стенд получает отдельный CA. Его приватный ключ не покидает временный каталог.
        with TemporaryDirectory(prefix="unibio-engine-ca-") as directory:
            scratch = Path(directory)
            ca = output / "ca.crt"
            ca_key = scratch / "ca.key"
            ca_cfg = scratch / "ca.cnf"
            ca_cfg.write_text("[req]\ndistinguished_name = dn\n[dn]\n[ca]\n"
                              "basicConstraints=critical,CA:true,pathlen:0\n"
                              "keyUsage=critical,keyCertSign,cRLSign\n"
                              "subjectKeyIdentifier=hash\n", encoding="ascii")
            openssl("req", "-new", "-x509", "-batch", "-newkey", "rsa:2048", "-nodes", "-days", "7",
                    "-subj", f"/CN=UniBio {component} mock CA", "-keyout", ca_key, "-out", ca,
                    "-config", ca_cfg, "-extensions", "ca")
            for name, (usage, san) in peers.items():
                private = output / f"{name}.key"
                public = output / f"{name}.crt"
                request = scratch / f"{name}.csr"
                config = scratch / f"{name}.cnf"
                config.write_text("[req]\ndistinguished_name=dn\n[dn]\n[leaf]\n"
                                  "basicConstraints=critical,CA:false\nkeyUsage=critical,digitalSignature,keyEncipherment\n"
                                  f"extendedKeyUsage={usage}\nsubjectAltName={san}\n", encoding="ascii")
                openssl("req", "-new", "-batch", "-newkey", "rsa:2048", "-nodes", "-subj", f"/CN=unibio-mock-{name}",
                        "-keyout", private, "-out", request, "-config", config)
                private.chmod(0o600)
                openssl("x509", "-req", "-days", "7", "-in", request, "-CA", ca, "-CAkey", ca_key,
                        "-set_serial", "0x" + os.urandom(16).hex(), "-out", public, "-extfile", config, "-extensions", "leaf")
    except subprocess.CalledProcessError:
        raise RuntimeError("Could not issue test certificates using OpenSSL") from None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="directory must not exist")
    parser.add_argument("--verification", action="store_true", help="сертификаты для Attendance/Integration → Biometric")
    args = parser.parse_args()
    (issue_verification if args.verification else issue)(args.output)
    print("Тестовые сертификаты выпущены; глобальное доверие ОС не изменено.")


if __name__ == "__main__":
    main()
