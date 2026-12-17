"""Локальный Firefox HTTPS smoke в одноразовом профиле, с настоящим Java/Python MOCK."""

import argparse
from contextlib import closing
import base64
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import mimetypes
import os
from pathlib import Path
import re
import shutil
import ssl
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread
import time
from urllib.parse import unquote, urlsplit

from mock_e2e import Client, ROOT, SERVICES, MAINS, classpath, free_port

TEST_QR = "F123FF84-20C4-4CA2-9F62-99F9F5750001"
TEST_FILES = ROOT / "frontend/tests/browser"
CSP = ("default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; "
       "media-src 'self' blob:; connect-src 'self'; base-uri 'self'; frame-ancestors 'none'; "
       "form-action 'self'; object-src 'none'")
SIGNING_KEYS = (
    "SERVICE_IDENTITY_SIGNING_KEY", "DISPATCH_ASSERTION_SIGNING_KEY",
    "ENGINE_SERVICE_IDENTITY_SIGNING_KEY", "IDENTITY_RESOLUTION_SIGNING_KEY",
    "USER_ASSERTION_SIGNING_KEY", "DISPATCH_AUTHORIZER_SIGNING_KEY", "BIOMETRIC_SERVICE_IDENTITY_SIGNING_KEY",
    "BIOMETRIC_MASTER_KEY", "BIOMETRIC_CHALLENGE_KEY", "SESSION_ENCRYPTION_KEY",
)


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def browser_profile(work, env):
    tls, profile = work / "tls", work / "profile"
    profile.mkdir(mode=0o700)
    with (work / "cert.log").open("wb") as log:
        commands = (
            ["sh", str(ROOT / "tools/local_tls.sh"), str(tls)],
            ["certutil", "-N", "-d", f"sql:{profile}", "--empty-password"],
            ["certutil", "-A", "-d", f"sql:{profile}", "-n", "UniBio test CA", "-t", "C,,", "-i", str(tls / "ca.crt")],
        )
        for command in commands:
            subprocess.run(command, stdout=log, stderr=log, check=True, env=env)
    prefs = {
        "browser.newtabpage.enabled": False, "browser.startup.homepage": "about:blank",
        "datareporting.policy.dataSubmissionEnabled": False, "toolkit.telemetry.enabled": False,
        "app.update.auto": False, "extensions.update.enabled": False,
        "services.settings.server": "http://127.0.0.1:9", "security.enterprise_roots.enabled": False,
        "ui.prefersReducedMotion": 1,
    }
    (profile / "user.js").write_text(
        "".join(f"user_pref({json.dumps(key)}, {json.dumps(value)});\n" for key, value in prefs.items()))
    return tls, profile


def local_gateway(frontend, tls, ports, lose_confirm, records):
    route = (
        (r"^/api/v1/(?:auth(?:/|$)|me$)", "identity-service"),
        (r"^/api/v1/(?:biometrics(?:/|$)|admin/enrollment-batches(?:/|$))", "biometric-service"),
        (r"^/api/v1/(?:attendance(?:/|$)|schedule$)", "attendance-service"),
    )

    class Gateway(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def send(self, data, status, kind, forwarded=()):
            self.send_response(status)
            for name, value in forwarded:
                if name.lower() not in {"cache-control", "connection", "transfer-encoding", "content-type",
                                        "content-length", "date", "server"}:
                    self.send_header(name, value)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Content-Type", kind)
            self.send_header("Content-Security-Policy", CSP)
            self.send_header("Permissions-Policy", "camera=(self), microphone=(), geolocation=()")
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if self.command != "HEAD":
                try:
                    self.wfile.write(data)
                except (BrokenPipeError, ConnectionResetError):
                    pass  # Route changes may abort outstanding reads.

        def backend(self, path):
            service = next((name for pattern, name in route if re.match(pattern, path)), None)
            if service not in ports:
                self.send(b'{"code":"NOT_FOUND"}', 404, "application/problem+json")
                return
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 <= size <= 8 * 1024 * 1024:
                self.send(b'{"code":"INVALID_REQUEST"}', 413, "application/problem+json")
                return
            payload = self.rfile.read(size)
            headers = {name: self.headers[name] for name in
                       ("Cookie", "X-XSRF-TOKEN", "Idempotency-Key", "Content-Type", "Accept") if name in self.headers}
            headers.update({"X-Forwarded-Proto": "https", "Host": "localhost"})
            with closing(http.client.HTTPConnection("127.0.0.1", ports[service], timeout=12)) as connection:
                connection.request(self.command, self.path, payload, headers)
                response = connection.getresponse()
                data, status, outgoing = response.read(), response.status, response.getheaders()
                mime = response.getheader("Content-Type") or "application/octet-stream"
            if self.command == "POST" and path.startswith("/api/v1/attendance/attempts"):
                exact = json.loads(payload).get("qr_payload") == TEST_QR
                kind = "confirm" if path.endswith("/confirm") else "start"
                records.append((kind, status, exact, bool(headers.get("X-XSRF-TOKEN")),
                                bool(headers.get("Idempotency-Key"))))
                if lose_confirm and kind == "confirm":
                    # Backend уже ответил; браузеру намеренно не доставляется результат.
                    time.sleep(12.5)
                    self.close_connection = True
                    return
            elif self.command == "GET" and path.startswith("/api/v1/attendance/attempts/"):
                if lose_confirm and status == 200 and not any(row[0] == "read" for row in records):
                    body = json.loads(data)
                    data = json.dumps({**body, "status": "UNKNOWN", "receipt": None, "confirmed_at": None}).encode()
                records.append(("read", status, False, False, False))
            elif self.command == "DELETE" and path == "/api/v1/biometrics/me":
                records.append(("delete", status, False, bool(headers.get("X-XSRF-TOKEN")), False))
            elif self.command == "POST" and re.fullmatch(r"/api/v1/biometrics/consents/[0-9a-f-]+/revoke", path):
                records.append(("revoke", status, False, bool(headers.get("X-XSRF-TOKEN")), False))
            self.send(data, status, mime, outgoing)

        def handle_request(self):
            path = urlsplit(self.path).path
            if path.startswith("/api/"):
                self.backend(path)
                return
            if self.command not in ("GET", "HEAD"):
                self.send(b'{"code":"METHOD_NOT_ALLOWED"}', 405, "application/problem+json")
                return
            if path == "/__test/qr.png":
                self.send((TEST_FILES / "test-qr.png").read_bytes(), 200, "image/png")
                return
            selected = (frontend / unquote(path.lstrip("/"))).resolve()
            if not selected.is_relative_to(frontend):
                self.send(b"Not found", 404, "text/plain")
                return
            if not selected.is_file():
                if path.startswith("/assets/") or Path(path).suffix:
                    self.send(b"Not found", 404, "text/plain")
                    return
                selected = frontend / "index.html"
            self.send(selected.read_bytes(), 200, mimetypes.guess_type(selected)[0] or "application/octet-stream")

        do_GET = do_HEAD = do_POST = do_DELETE = handle_request

    server = ThreadingHTTPServer(("127.0.0.1", 0), Gateway)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain(tls / "localhost.crt", tls / "localhost.key")
    server.socket = context.wrap_socket(server.socket, server_side=True)
    thread = Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, thread


def run(args, firefox):
    frontend = ROOT / "frontend" / ("dist-production" if args.production else "dist")
    require((frontend / "index.html").is_file(), "Сначала выполните сборку frontend")
    env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME", "LANG", "LC_ALL") if key in os.environ}
    for key in SIGNING_KEYS:
        env[key] = base64.b64encode(os.urandom(32)).decode("ascii")
    with TemporaryDirectory(prefix="unibio-frontend-e2e-") as directory:
        work = Path(directory)
        tls, profile = browser_profile(work, env)
        ports = {} if args.production else {service: free_port() for service in SERVICES}
        launched, records = [], []
        proxy, thread = local_gateway(frontend, tls, ports, args.lose_confirm_response, records)

        def launch(command, name, cwd=ROOT, extra=None):
            with (work / (name + ".log")).open("wb") as stdout:
                process = subprocess.Popen(command, cwd=cwd, env=env | (extra or {}), stdout=stdout, stderr=subprocess.STDOUT)
            launched.append(process)
            return process

        try:
            if not args.production:
                integration_rpc, identity_rpc, verification_rpc, engine_rpc = (free_port() for _ in range(4))
                env.update({
                    "SERVER_ADDRESS": "127.0.0.1", "GRPC_SERVER_ADDRESS": "127.0.0.1", "BIOMETRIC_GRPC_BIND_ADDRESS": "127.0.0.1",
                    "GRPC_SERVER_PORT": str(integration_rpc), "MIREA_INTEGRATION_MODE": "mock", "MIREA_AUTH_MODE": "mock",
                    "MIREA_MOCK_MFA_REQUIRED": "true", "PULSE_BASE_URL": "https://127.0.0.1:1",
                    "PULSE_ALLOWED_HOSTS": "127.0.0.1", "BIOMETRIC_MODE": "mock",
                    "ENGINE_MODE": "mock", "ENGINE_PROVIDER": "synthetic", "UNIBIO_TELEMETRY_ENABLED": "false",
                    "ENGINE_BIND_ADDRESS": f"127.0.0.1:{engine_rpc}", "DB_USERNAME": "sa", "DB_PASSWORD": "",
                    "SPRING_DATASOURCE_DRIVER_CLASS_NAME": "org.h2.Driver",
                    "SPRING_JPA_DATABASE_PLATFORM": "org.hibernate.dialect.H2Dialect",
                })
                for prefix, port in (("INTEGRATION", integration_rpc), ("IDENTITY", identity_rpc),
                                     ("BIOMETRIC", verification_rpc), ("ENGINE", engine_rpc)):
                    env[prefix + "_GRPC_HOST"] = "127.0.0.1"
                    env[prefix + "_GRPC_PORT"] = str(port)
                engine = ROOT / "backend/biometric-engine"
                python = engine / ".venv/bin/python"
                require(python.is_file(), "Установите тестовое окружение Engine")
                launch([str(python), "-m", "unibio_engine.server"], "engine", engine)
                for service, main in zip(SERVICES, MAINS, strict=True):
                    schema = service.removesuffix("-service").replace("mirea-integration", "integration")
                    url = f"jdbc:h2:mem:{schema};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
                    if schema == "integration":
                        url += ";INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE"
                    launch(["java", "-Xmx240m", "-cp", classpath(service), "com.unibio." + main], service,
                           ROOT / "backend" / service, {"DB_URL": url, "SERVER_PORT": str(ports[service])})
                deadline = time.monotonic() + 60
                for port in ports.values():
                    while True:
                        require(all(proc.poll() is None for proc in launched), "Тестовый backend не запустился")
                        try:
                            Client().request(port, "GET", "/actuator/health")
                            break
                        except (OSError, RuntimeError):
                            require(time.monotonic() < deadline, "Истёк срок ожидания тестового backend")
                            time.sleep(0.2)
            browser = launch([firefox, "--headless", "--no-remote", "--profile", str(profile),
                              "--remote-debugging-port", "0", "about:blank"], "firefox",
                             extra={"HOME": str(work), "MOZ_TELEMETRY_REPORTING": "0"})
            deadline = time.monotonic() + 20
            while not (profile / "WebDriverBiDiServer.json").exists():
                require(browser.poll() is None and time.monotonic() < deadline, "Firefox BiDi не запустился")
                time.sleep(0.1)
            subprocess.run(["node", str(TEST_FILES / "check.mjs"), str(profile), f"https://127.0.0.1:{proxy.server_port}",
                            "production" if args.production else "delayed" if args.lose_confirm_response else "mock"], check=True, env=env, timeout=100)
            if not args.production:
                writes = [row for row in records if row[0] in ("start", "confirm")]
                require([row for row in records if row[0] in ("delete", "revoke")]
                        == [("delete", 202, False, True, False), ("revoke", 204, False, True, False)],
                        "Удаление или отзыв согласия не подтвердились")
                require(writes == [("start", 201, True, True, True), ("confirm", 200, True, True, False)],
                        "QR, idempotency или количество attendance POST не совпали")
                require(any(kind == "read" and code == 200 for kind, code, *_ in records),
                        "Не было read-only чтения состояния")
                print("PASS: точный QR, CSRF, один start с ключом, один confirm, GET состояния"
                      + (" при потере ответа" if args.lose_confirm_response else ""))
        finally:
            proxy.shutdown()
            proxy.server_close()
            thread.join(timeout=2)
            for process in reversed(launched):
                if process.poll() is None:
                    process.terminate()
            for process in reversed(launched):
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--production", action="store_true")
    parser.add_argument("--lose-confirm-response", action="store_true")
    args = parser.parse_args()
    firefox = os.environ.get("FIREFOX_BINARY") or shutil.which("firefox")
    if not firefox and Path("/Applications/Firefox.app/Contents/MacOS/firefox").is_file():
        firefox = "/Applications/Firefox.app/Contents/MacOS/firefox"
    require(firefox and shutil.which("certutil"), "Нужен Firefox и certutil из NSS")
    run(args, firefox)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, subprocess.SubprocessError) as error:
        raise SystemExit(str(error) if isinstance(error, RuntimeError) else "Не прошёл локальный browser smoke.") from None
