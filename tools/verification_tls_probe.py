"""Негативные проверки transport только против временного loopback стенда."""

import base64
import hashlib
import hmac
import json
import os
import sys
import time
from pathlib import Path

import grpc


def token():
    def b64(data):
        return base64.urlsafe_b64encode(data).rstrip(b"=")
    now = int(time.time())
    fields = {"iss": "unibio-internal", "sub": "mirea-integration-service", "aud": ["biometric-dispatch"],
              "iat": now, "exp": now + 30, "purpose": "attendance.finalize"}
    prefix = b64(b'{"alg":"HS256"}') + b"." + b64(json.dumps(fields).encode())
    key = base64.b64decode(os.environ["DISPATCH_AUTHORIZER_SIGNING_KEY"])
    return (prefix + b"." + b64(hmac.new(key, prefix, hashlib.sha256).digest())).decode()


def check(channel, expected):
    method = "/unibio.verification.v1.VerificationService/AuthorizeDispatch"
    try:
        # Пустой запрос проверяет границу доступа, не привязывает операцию.
        channel.unary_unary(method)(b"", timeout=4, metadata=[("authorization", "Bearer " + token())])
    except grpc.RpcError as error:
        if error.code() != expected:
            raise RuntimeError(f"Unexpected verification probe status: {error.code()} (expected {expected})") from None
    else:
        raise RuntimeError("Empty verification probe received unexpected success")


def main():
    directory, wrong_ca, port = (Path(arg) for arg in sys.argv[1:])
    address = f"127.0.0.1:{port}"

    def tls(peer, ca=directory):
        return grpc.ssl_channel_credentials((ca / "ca.crt").read_bytes(),
                                            (directory / f"{peer}.key").read_bytes(),
                                            (directory / f"{peer}.crt").read_bytes())

    cases = (
        (grpc.insecure_channel(address), grpc.StatusCode.UNAVAILABLE),
        (grpc.secure_channel(address, tls("integration", wrong_ca)), grpc.StatusCode.UNAVAILABLE),
        (grpc.secure_channel(address, grpc.ssl_channel_credentials((directory / "ca.crt").read_bytes())),
         grpc.StatusCode.UNAVAILABLE),
        (grpc.secure_channel(address, tls("integration"), options=[("grpc.ssl_target_name_override", "wrong.invalid")]),
         grpc.StatusCode.UNAVAILABLE),
        (grpc.secure_channel(address, tls("attendance")), grpc.StatusCode.PERMISSION_DENIED),
        (grpc.secure_channel(address, tls("wrong")), grpc.StatusCode.PERMISSION_DENIED),
        (grpc.secure_channel(address, tls("integration")), grpc.StatusCode.INVALID_ARGUMENT),
    )
    for channel, expected in cases:
        with channel:
            check(channel, expected)
    print("PASS: Verification mTLS rejects plaintext, no cert, wrong CA, hostname, and JWT/SAN mismatch")


if __name__ == "__main__":
    main()
