"""Контрольный стенд Java Identity/Integration. Только встроенные синтетические данные."""

import argparse
import base64
import http.client
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
from tempfile import TemporaryDirectory
import time
import uuid

from mock_e2e import ROOT, classpath


LOGIN = "/api/v1/auth/mirea/login"
MFA = "/api/v1/auth/mirea/mfa"
SESSION = "/api/v1/auth/session"
CONSENT = "/api/v1/auth/account-consent"
LOGOUT = "/api/v1/auth/logout"
ME = "/api/v1/me"

FIXTURE_USER = "student"
FIXTURE_PASSWORD = "mock-password"
FIXTURE_OTP = "123456"
FIXTURE_SUBJECT = "fixture-local-auth"
FIXTURE_ISSUER = "mock.auth-check.unibio.invalid"
SESSION_COOKIE = "__Host-unibio"
BINDING_COOKIE = "__Host-unibio-login"
CSRF_COOKIE = "XSRF-TOKEN"


def ensure(condition, message):
    if not condition:
        raise RuntimeError(message)


class FixtureBrowser:
    def __init__(self, port):
        self.port = port
        self.cookies = {}
        self.last_cookies = {}

    def send(self, path, *, body=None, status=200, csrf=True):
        headers = {}
        if self.cookies:
            headers["Cookie"] = "; ".join(name + "=" + value for name, value in self.cookies.items())
        if csrf and CSRF_COOKIE in self.cookies:
            headers["X-XSRF-TOKEN"] = self.cookies[CSRF_COOKIE]
        raw = None
        if body is not None:
            raw = json.dumps(body)
            headers["Content-Type"] = "application/json"

        # Фиксированный loopback, нет настройки URL, proxy, redirects или пользовательских секретов.
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=8)
        try:
            conn.request("GET" if body is None else "POST", path, raw, headers)
            reply = conn.getresponse()
            result = reply.read(90_001)
            ensure(len(result) <= 90_000, "Слишком большой ответ тестового сервиса")
            ensure(reply.status == status, f"{path}: ожидался HTTP {status}, получен {reply.status}")
            self.last_cookies = {}
            for name, value in reply.getheaders():
                if name.lower() != "set-cookie":
                    continue
                parsed = SimpleCookie(value)
                for key, morsel in parsed.items():
                    self.last_cookies[key] = morsel
                    if morsel.value and morsel["max-age"] != "0":
                        self.cookies[key] = morsel.value
                    else:
                        self.cookies.pop(key, None)
            return json.loads(result) if result else {}
        finally:
            conn.close()

    def protected_cookie(self, name):
        cookie = self.last_cookies.get(name)
        ensure(cookie is not None and cookie.value and cookie["secure"] and cookie["httponly"]
               and cookie["path"] == "/" and cookie["samesite"].lower() == "lax" and not cookie["domain"],
               "Отсутствует ожидаемая host-only cookie с Secure/HttpOnly/SameSite=Lax")
        return cookie.value


def ports(count):
    sockets = []
    try:
        for _ in range(count):
            sock = socket.socket()
            sockets.append(sock)
            sock.bind(("127.0.0.1", 0))
        return [sock.getsockname()[1] for sock in sockets]
    finally:
        for sock in sockets:
            sock.close()


def await_ready(processes, http_ports):
    deadline = time.monotonic() + 45
    for port in http_ports:
        client = FixtureBrowser(port)
        while time.monotonic() < deadline:
            ensure(all(proc.poll() is None for proc in processes), "Не запустилась одна из тестовых JVM")
            try:
                if client.send("/actuator/health").get("status") == "UP":
                    break
            except (OSError, RuntimeError):
                pass
            time.sleep(0.2)
        else:
            raise RuntimeError("Тестовая JVM не прошла healthcheck")


def account_fixture(browser):
    status = browser.send(SESSION)
    ensure(status.get("authenticated") is False, "Чистый браузер уже авторизован")
    consent = browser.send(CONSENT)
    ensure(consent.get("source") == "MOCK" and consent.get("purpose") == "ACCOUNT_ACCESS"
           and consent.get("version") == "mock-account-v1", "Получен неожиданный документ")
    return {"login": FIXTURE_USER, "password": FIXTURE_PASSWORD, "consentAccepted": True,
            "consentVersion": consent["version"], "consentHash": consent["hash"]}


def sign_in(browser, mode, check_denials=False):
    request = account_fixture(browser)
    if check_denials:
        browser.send(LOGIN, body=request, csrf=False, status=403)
        browser.send(LOGIN, body={**request, "password": "intentionally-invalid-fixture"}, status=401)
    first = browser.send(LOGIN, body=request)
    if mode == "mfa":
        ensure(first.get("status") == "CHALLENGE_REQUIRED", "Ожидался challenge MFA")
        ensure(SESSION_COOKIE not in browser.cookies, "Сессия выдана до MFA")
        binding = browser.protected_cookie(BINDING_COOKIE)
        reference = first["challengeReference"]
        answer = {"challengeReference": reference, "code": FIXTURE_OTP}
        if check_denials:
            browser.send(ME, status=401)
            browser.send(MFA, body=answer, csrf=False, status=403)
            another = FixtureBrowser(browser.port)
            account_fixture(another)
            problem = another.send(MFA, body=answer, status=400)
            ensure(problem.get("code") == "LOGIN_ATTEMPT_BINDING_INVALID", "Принят challenge из другого браузера")
            browser.send(MFA, body={**answer, "code": "000000"}, status=401)
            ensure(SESSION_COOKIE not in browser.cookies, "Неверный код выдал сессию")
        finished = browser.send(MFA, body=answer)
    else:
        ensure(not first.get("challengeReference"), "Для сценария без MFA возвращён challenge")
        finished = first

    ensure(finished.get("status") == "AUTHENTICATED" and "sessionToken" not in finished
           and "pendingReference" not in finished, "Нет подтверждённого локального входа")
    token = browser.protected_cookie(SESSION_COOKIE)
    ensure(BINDING_COOKIE not in browser.cookies, "Cookie привязки не очищена после входа")
    if mode == "mfa" and check_denials:
        browser.send(SESSION)
        browser.cookies[BINDING_COOKIE] = binding
        replay = browser.send(MFA, body=answer, status=409)
        ensure(replay.get("code") == "LOGIN_ATTEMPT_REPLAYED", "Принят ранее использованный challenge")
        browser.cookies.pop(BINDING_COOKIE, None)
        ensure(browser.cookies.get(SESSION_COOKIE) == token, "Повтор challenge изменил локальную сессию")

    profile = browser.send(ME)
    ensure(profile.get("source") == "MOCK" and profile.get("issuer") == FIXTURE_ISSUER
           and "STUDENT" in profile.get("roles", ()), "Получен профиль другого провайдера")
    return str(uuid.UUID(profile["userId"])), token


def stop_all(processes):
    for proc in reversed(processes):
        if proc.poll() is None:
            proc.terminate()
    for proc in processes:
        try:
            proc.wait(timeout=12)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=5)


def verify_sql(java, paths, url, env, query, message):
    # Проверяем только булевы предикаты после остановки обеих JVM. Ключи и значения строк не выводятся.
    checked = subprocess.run([java, "-cp", paths, "org.h2.tools.Shell", "-url", url + ";IFEXISTS=TRUE",
                              "-user", "sa", "-password", "", "-sql", query], env=env, encoding="utf-8",
                             stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=12, check=False)
    ensure(checked.returncode == 0 and "true" in [line.strip().lower() for line in checked.stdout.splitlines()],
           message)


def run(mode, paths, java, restart):
    with TemporaryDirectory(prefix="unibio-auth-fixture-") as directory:
        root = Path(directory)
        integration_http, identity_http, integration_rpc = ports(3)
        common_url = "jdbc:h2:file:" + directory + "/"
        h2_mode = ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE"
        integration_url = common_url + "integration" + h2_mode + ";INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE"
        identity_url = common_url + "identity" + h2_mode
        # Не наследуем .env, proxy, Java/Spring overrides или ключи реальных окружений.
        env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME", "LANG", "LC_ALL") if key in os.environ}
        env.update({
            "SERVER_ADDRESS": "127.0.0.1", "GRPC_SERVER_ADDRESS": "127.0.0.1",
            "UNIBIO_IDENTITY_INTERNAL_ENABLED": "false", "MIREA_INTEGRATION_MODE": "mock",
            "MIREA_MOCK_ISSUER": FIXTURE_ISSUER, "MIREA_MOCK_EXTERNAL_SUBJECT": FIXTURE_SUBJECT,
            "MIREA_MOCK_MFA_REQUIRED": "true" if mode == "mfa" else "false",
            "INTEGRATION_GRPC_HOST": "127.0.0.1", "INTEGRATION_GRPC_PORT": str(integration_rpc),
            "GRPC_SERVER_PORT": str(integration_rpc), "PULSE_BASE_URL": "https://127.0.0.1:1",
            "PULSE_ALLOWED_HOSTS": "127.0.0.1", "UNIBIO_TELEMETRY_ENABLED": "false",
            "DB_USERNAME": "sa", "DB_PASSWORD": "",
            "SPRING_DATASOURCE_DRIVER_CLASS_NAME": "org.h2.Driver",
            "SPRING_JPA_DATABASE_PLATFORM": "org.hibernate.dialect.H2Dialect",
            "SERVICE_IDENTITY_SIGNING_KEY": base64.b64encode(os.urandom(32)).decode("ascii"),
            "SESSION_ENCRYPTION_KEY": base64.b64encode(os.urandom(32)).decode("ascii"),
        })
        procs = []

        def boot():
            for service, main_class, port, db in [
                    ("mirea-integration-service", "integration.MireaIntegrationServiceApplication", integration_http, integration_url),
                    ("identity-service", "identity.IdentityServiceApplication", identity_http, identity_url)]:
                with (root / f"{service}.log").open("a") as log:
                    procs.append(subprocess.Popen(
                        [java, "-Xmx192m", "-cp", paths[service], "com.unibio." + main_class],
                        cwd=root, env=env | {"SERVER_PORT": str(port), "DB_URL": db},
                        stdout=log, stderr=subprocess.STDOUT))
            await_ready(procs, (integration_http, identity_http))

        try:
            boot()
            old, current = FixtureBrowser(identity_http), FixtureBrowser(identity_http)
            owner, token = sign_in(old, mode, check_denials=True)
            if restart:
                stop_all(procs)
                procs.clear()
                boot()
                ensure(old.send(ME).get("userId") == owner, "Сеанс не прочитан после рестарта обеих JVM")
            stable, new_token = sign_in(current, mode)
            ensure(owner == stable and token != new_token, "Не сохранён UUID или локальная cookie не ротирована")
            old.send(ME, status=401)
            current.send(LOGOUT, body={}, csrf=False, status=403)
            current.send(LOGOUT, body={}, status=204)
            ensure(SESSION_COOKIE not in current.cookies, "Logout не удалил cookie")
            current.cookies[SESSION_COOKIE] = new_token
            current.send(ME, status=401)
        finally:
            stop_all(procs)

        secret_hex = FIXTURE_SUBJECT.encode("ascii").hex()
        verify_sql(java, paths["mirea-integration-service"], integration_url, env, f"""
            SELECT COUNT(*) = 2 AND COUNT(DISTINCT generation) = 2 FROM mock_login_bindings
                WHERE CAST(user_id AS VARCHAR) = '{owner}' AND receipt_id IS NOT NULL
                    AND key_ref IS NOT NULL AND OCTET_LENGTH(encrypted_context) > 28
                    AND LOWER(RAWTOHEX(encrypted_context)) NOT LIKE '%{secret_hex}%'
                    AND (SELECT COUNT(*) FROM external_sessions) = 0
            """, "Не подтверждены зашифрованные MOCK bind receipts или изоляция external_sessions")
        mfa = "IS NOT NULL" if mode == "mfa" else "IS NULL"
        verify_sql(java, paths["identity-service"], identity_url, env, f"""
            SELECT COUNT(*) = 2 AND COUNT(DISTINCT bind_receipt) = 2 FROM identity.local_sessions
                WHERE CAST(user_id AS VARCHAR) = '{owner}' AND revoked_at IS NOT NULL AND mfa_verified_at {mfa}
                    AND (SELECT COUNT(*) FROM identity.pending_login_bindings) = 0
            """, "Не подтверждены UUID, окончательный bind, отзыв сессии или разделение MFA/no-MFA")
        phase = " + restart" if restart else ""
        print(f"PASS [{mode}{phase}]: локальный Java login, отрицательные ответы, stable UUID, cookie rotation/logout, encrypted MOCK bind")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", choices=("mfa", "no-mfa", "both"), default="both")
    parser.add_argument("--restart", action="store_true", help="перезапустить обе временные JVM после первого входа")
    args = parser.parse_args()
    java = shutil.which("java")
    if os.environ.get("JAVA_HOME"):
        java = str(Path(os.environ["JAVA_HOME"]) / "bin/java")
    ensure(java is not None, "Нужна Java 21")
    paths = {service: classpath(service) for service in ("identity-service", "mirea-integration-service")}
    for mode in ("mfa", "no-mfa") if args.case == "both" else (args.case,):
        run(mode, paths, java, args.restart)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as failure:
        if isinstance(failure, RuntimeError):
            raise SystemExit(f"FAIL: {failure}") from None
        raise SystemExit(f"FAIL: локальный драйвер завершился с {type(failure).__name__}") from None
