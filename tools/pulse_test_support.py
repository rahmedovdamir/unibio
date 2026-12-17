"""Вспомогательные функции для изолированной проверки входа через Pulse."""

import http.client
from http.cookies import SimpleCookie
import json
import os
from pathlib import Path
import socket
import subprocess
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[1]

LOGIN = "/api/v1/auth/mirea/login"
MFA = "/api/v1/auth/mirea/mfa"
SESSION = "/api/v1/auth/session"
CONSENT = "/api/v1/auth/account-consent"
LOGOUT = "/api/v1/auth/logout"
ME = "/api/v1/me"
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


def classpath(service):
    directory = ROOT / "backend" / service
    reports = sorted((directory / "target/surefire-reports").glob("TEST-*.xml"))
    if not reports:
        raise RuntimeError(f"Run ./mvnw verify in {directory}")
    properties = ElementTree.parse(reports[0]).findall("./properties/property")
    value = next(p.get("value") for p in properties if p.get("name") == "java.class.path")
    return os.pathsep.join(p for p in value.split(os.pathsep) if not p.endswith("/target/test-classes"))
