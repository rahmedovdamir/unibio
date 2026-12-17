"""Локальный E2E: отдельные JVM с H2 и synthetic Engine, без обращений к МИРЭА.

Перед запуском выполните ./mvnw verify в четырёх Java-сервисах и установите Engine.
"""

import argparse
import base64
import http.client
import json
import os
import shutil
import socket
import subprocess
import tempfile
import time
import uuid
from http.cookies import SimpleCookie
from pathlib import Path
from xml.etree import ElementTree

from dev_engine_mtls import issue, issue_verification
from dispatch_trace_probe import Collector

ROOT = Path(__file__).resolve().parents[1]
SERVICES = ("mirea-integration-service", "identity-service", "biometric-service", "attendance-service")
MAINS = ("integration.MireaIntegrationServiceApplication", "identity.IdentityServiceApplication",
         "biometric.BiometricServiceApplication", "attendance.AttendanceServiceApplication")


def classpath(service):
    directory = ROOT / "backend" / service
    reports = sorted((directory / "target/surefire-reports").glob("TEST-*.xml"))
    if not reports:
        raise RuntimeError(f"Run ./mvnw verify in {directory}")
    properties = ElementTree.parse(reports[0]).findall("./properties/property")
    value = next(p.get("value") for p in properties if p.get("name") == "java.class.path")
    return os.pathsep.join(p for p in value.split(os.pathsep) if not p.endswith("/target/test-classes"))


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class Client:
    def __init__(self):
        self.cookies = {}

    def request(self, port, method, path, body=None, expected=200, key=None):
        connection = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        headers = {"Content-Type": "application/json", "Cookie": "; ".join(f"{k}={v}" for k, v in self.cookies.items())}
        if "XSRF-TOKEN" in self.cookies:
            headers["X-XSRF-TOKEN"] = self.cookies["XSRF-TOKEN"]
        if key:
            headers["Idempotency-Key"] = key
        try:
            connection.request(method, path, body=None if body is None else json.dumps(body), headers=headers)
            response = connection.getresponse()
            for name, value in response.getheaders():
                if name.lower() == "set-cookie":
                    for cookie, morsel in SimpleCookie(value).items():
                        self.cookies[cookie] = morsel.value
            payload = response.read()
            if response.status != expected:
                code = json.loads(payload).get("code", "UNKNOWN")
                raise RuntimeError(f"{method} {path}: expected {expected}, received {response.status}, code={code}")
            return json.loads(payload) if payload else None
        finally:
            connection.close()


def run_verification_probes(python, directory, pki, port, env):
    wrong_ca = directory / "wrong-verification-ca"
    issue_verification(wrong_ca)
    subprocess.run([str(python), str(ROOT / "tools/verification_tls_probe.py"), str(pki), str(wrong_ca), str(port)],
                   env=env, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--engine-mtls", action="store_true", help="включить взаимный TLS только на Biometric ↔ Engine")
    parser.add_argument("--verification-mtls", action="store_true", help="включить mTLS на Attendance/Integration → Biometric")
    parser.add_argument("--dispatch-trace", action="store_true", help="проверить связанный OTLP трейс финального допуска")
    options = parser.parse_args()
    paths = {service: classpath(service) for service in SERVICES}
    directory = Path(tempfile.mkdtemp(prefix="unibio-e2e-"))
    processes, logs = [], []
    success = False
    collector = None
    try:
        ports = {service: free_port() for service in SERVICES}
        identity_rpc, integration_rpc, biometric_rpc, engine_rpc = (free_port() for _ in range(4))
        env = os.environ.copy()
        for line in (ROOT / ".env.example").read_text().splitlines():
            if line and not line.startswith("#"):
                key, value = line.split("=", 1)
                env[key] = value
        env.update({"ENGINE_PROVIDER": "synthetic", "ENGINE_MODE": "mock", "BIOMETRIC_MODE": "mock",
                    "ENGINE_BIND_ADDRESS": f"127.0.0.1:{engine_rpc}", "SERVER_ADDRESS": "127.0.0.1",
                    "GRPC_SERVER_ADDRESS": "127.0.0.1", "MIREA_INTEGRATION_MODE": "mock",
                    "IDENTITY_GRPC_HOST": "127.0.0.1", "IDENTITY_GRPC_PORT": str(identity_rpc),
                    "INTEGRATION_GRPC_HOST": "127.0.0.1", "INTEGRATION_GRPC_PORT": str(integration_rpc),
                    "BIOMETRIC_GRPC_HOST": "127.0.0.1", "BIOMETRIC_GRPC_PORT": str(biometric_rpc),
                    "ENGINE_GRPC_HOST": "127.0.0.1", "ENGINE_GRPC_PORT": str(engine_rpc),
                    "GRPC_SERVER_PORT": str(integration_rpc), "DB_USERNAME": "sa", "DB_PASSWORD": "",
                    "SPRING_DATASOURCE_DRIVER_CLASS_NAME": "org.h2.Driver", "SPRING_JPA_DATABASE_PLATFORM": "org.hibernate.dialect.H2Dialect"})

        if options.engine_mtls:
            pki = directory / "pki"
            issue(pki)
            env.update({"ENGINE_MTLS_REQUIRED": "true", "ENGINE_MTLS_CA": str(pki / "ca.crt"),
                        "ENGINE_MTLS_CERT": str(pki / "engine.crt"), "ENGINE_MTLS_KEY": str(pki / "engine.key"),
                        "BIOMETRIC_ENGINE_MTLS_REQUIRED": "true", "BIOMETRIC_ENGINE_MTLS_CA": str(pki / "ca.crt"),
                        "BIOMETRIC_ENGINE_MTLS_CERT": str(pki / "client.crt"),
                        "BIOMETRIC_ENGINE_MTLS_KEY": str(pki / "client.key")})

        if options.dispatch_trace:
            collector = Collector()
            env.update({"UNIBIO_TELEMETRY_ENABLED": "true", "UNIBIO_TRACE_SAMPLE": "1.0",
                        "UNIBIO_OTLP_TRACES_URL": collector.endpoint,
                        "MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED": "false",
                        "MANAGEMENT_TRACING_OPENTELEMETRY_EXPORT_SCHEDULE_DELAY": "100ms"})

        if options.verification_mtls:
            verification_pki = directory / "verification-pki"
            issue_verification(verification_pki)
            for role, name in (("VERIFICATION_SERVER", "server"), ("ATTENDANCE_VERIFICATION", "attendance"),
                               ("INTEGRATION_VERIFICATION", "integration")):
                env.update({role + "_MTLS_REQUIRED": "true", role + "_CA": str(verification_pki / "ca.crt"),
                            role + "_CERT": str(verification_pki / f"{name}.crt"),
                            role + "_KEY": str(verification_pki / f"{name}.key")})
            for key in ("DISPATCH_AUTHORIZER_SIGNING_KEY", "BIOMETRIC_SERVICE_IDENTITY_SIGNING_KEY"):
                env[key] = base64.b64encode(os.urandom(32)).decode("ascii")

        def start(command, cwd, name, overrides=None):
            output = (directory / f"{name}.log").open("w")
            logs.append(output)
            processes.append(subprocess.Popen(command, cwd=cwd, env=env | (overrides or {}), stdout=output, stderr=subprocess.STDOUT))

        engine = ROOT / "backend/biometric-engine"
        python = engine / ".venv/bin/python"
        start([str(python), "-m", "unibio_engine.server"], engine, "engine")
        subprocess.run([str(python), "-c", "from pathlib import Path; from unibio_engine.synthetic import fixture_png; "
                        f"p=Path({str(directory)!r}); "
                        "[(p/f'frame-{i}.png').write_bytes(fixture_png(0,i)) for i in range(3)]"], cwd=engine, env=env, check=True)
        for service, main_class in zip(SERVICES, MAINS):
            schema = service.removesuffix("-service").replace("mirea-integration", "integration")
            url = f"jdbc:h2:mem:{schema};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
            if schema == "integration":
                url += ";INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE"
            start(["java", "-Xmx256m", "-cp", paths[service], "com.unibio." + main_class], ROOT / "backend" / service,
                  service, {"DB_URL": url, "SERVER_PORT": str(ports[service])})
        client = Client()
        deadline = time.monotonic() + 60
        for service in SERVICES:
            while True:
                if any(p.poll() is not None for p in processes):
                    raise RuntimeError("A service exited during startup")
                try:
                    client.request(ports[service], "GET", "/actuator/health")
                    break
                except (OSError, RuntimeError):
                    if time.monotonic() >= deadline:
                        raise RuntimeError(f"Startup timed out: {service}") from None
                    time.sleep(0.2)
        identity, biometric, attendance = (ports[s] for s in SERVICES[1:])
        if options.verification_mtls:
            run_verification_probes(python, directory, verification_pki, biometric_rpc, env)
        client.request(identity, "GET", "/api/v1/auth/session")
        consent = client.request(identity, "GET", "/api/v1/auth/account-consent")
        login = client.request(identity, "POST", "/api/v1/auth/mirea/login", {
            "login": "student", "password": "mock-password", "consentAccepted": True,
            "consentVersion": consent["version"], "consentHash": consent["hash"]})
        client.request(identity, "POST", "/api/v1/auth/mirea/mfa", {"challengeReference": login["challengeReference"], "code": "123456"})
        schedule_path = "/api/v1/schedule?from=2026-12-14&to=2026-12-20"
        Client().request(attendance, "GET", schedule_path, expected=401)
        schedule = client.request(attendance, "GET", schedule_path)
        assert schedule["source"] == "MOCK" and len(schedule["lessons"]) == 5
        client.request(attendance, "GET", "/api/v1/schedule?from=2026-12-20&to=2026-12-14", expected=400)
        consent = client.request(biometric, "GET", "/api/v1/biometrics/consent-document")
        receipt = client.request(biometric, "POST", "/api/v1/biometrics/consents", {
            "accepted": True, "version": consent["version"], "documentHash": consent["hash"]}, 201)
        enrollment = client.request(biometric, "POST", "/api/v1/biometrics/enrollments", expected=201, key="e2e-enrollment")
        frames = [base64.b64encode((directory / f"frame-{i}.png").read_bytes()).decode() for i in range(3)]
        result = client.request(biometric, "POST", f"/api/v1/biometrics/enrollments/{enrollment['id']}/capture",
                                {"challenge": enrollment["challenge"], "frames": frames})
        assert result["state"] == "ACTIVE"
        profile = client.request(biometric, "GET", "/api/v1/biometrics/me")
        request = {"expectedActiveVersionId": profile["activeVersionId"]}
        renewal = client.request(biometric, "POST", "/api/v1/biometrics/renewals", request, 201, "e2e-renewal")
        assert client.request(biometric, "POST", "/api/v1/biometrics/renewals", request, 201, "e2e-renewal") == renewal
        assert renewal["state"] == "PENDING_CONFIRMATION"
        assert client.request(biometric, "GET", "/api/v1/biometrics/me")["activeVersionId"] == profile["activeVersionId"]
        capture_path = f"/api/v1/biometrics/renewals/{renewal['id']}/capture"
        capture_request = {"challenge": renewal["challenge"], "frames": frames}
        assert client.request(biometric, "POST", capture_path, capture_request)["state"] == "ACTIVE"
        assert client.request(biometric, "GET", "/api/v1/biometrics/me")["activeVersionId"] != profile["activeVersionId"]
        assert client.request(biometric, "POST", capture_path, capture_request, 409)["code"] == "CHALLENGE_CONSUMED"
        qr = str(uuid.uuid4())
        attempt = client.request(attendance, "POST", "/api/v1/attendance/attempts", {"qr_payload": qr}, 201, "e2e-attempt")
        verification = client.request(biometric, "POST", f"/api/v1/biometrics/verifications/{attempt['verification_id']}/capture",
                                      {"challenge": attempt["challenge"], "frames": frames})
        assert verification["state"] == "VERIFIED"
        path = f"/api/v1/attendance/attempts/{attempt['attempt_id']}/confirm"
        body = {"qr_payload": qr, "grant_ref": verification["grantRef"]}
        confirmed = client.request(attendance, "POST", path, body)
        assert confirmed["status"] == "CONFIRMED" and confirmed["source"] == "MOCK"
        assert client.request(attendance, "POST", path, body) == confirmed
        client.request(biometric, "POST", f"/api/v1/biometrics/consents/{receipt['id']}/revoke", expected=204)
        client.request(attendance, "POST", "/api/v1/attendance/attempts", {"qr_payload": str(uuid.uuid4())}, 403, "e2e-revoked")
        if collector is not None:
            collector.verify([qr, verification["grantRef"], "mock-password", client.cookies.get("__Host-unibio")])
            print("PASS: gRPC client/server OTLP spans share trace ID and parent; no fixture secrets exported")
        success = True
        print("PASS: login/MFA, owned schedule, enrollment → renewal → verification → MOCK confirmed; retry, replay and revoke checked")
        if options.engine_mtls:
            print("PASS: Biometric → Engine uses required mTLS with a trusted mock CA")
    finally:
        if collector is not None:
            collector.close()
        for process in reversed(processes):
            process.terminate()
        for process in processes:
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
        for output in logs:
            output.close()
        if success:
            shutil.rmtree(directory)
        else:
            print(f"Service logs: {directory}")


if __name__ == "__main__":
    main()
