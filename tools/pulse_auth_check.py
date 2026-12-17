"""Изолированный стенд Pulse login: синтетический HTTP flow или ручной HTTPS-вход."""

import argparse
import base64
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import shutil
import ssl
import struct
import subprocess
from tempfile import TemporaryDirectory
import threading
import time
from urllib.parse import parse_qs

from mock_auth_check import (FixtureBrowser, LOGIN, MFA, SESSION, CONSENT, LOGOUT, ME,
                             SESSION_COOKIE, BINDING_COOKIE, ensure, ports, stop_all, verify_sql)
from mock_e2e import ROOT, classpath


class PulseFixture:
    def __init__(self):
        fixture = self
        self.with_mfa = True
        self.profiles = 0

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                self.handle_request()

            def do_POST(self):
                self.handle_request()

            def handle_request(self):
                fields = parse_qs(self.rfile.read(int(self.headers.get('Content-Length', '0'))).decode(), keep_blank_values=True)
                path = self.path.split('?', 1)[0]
                headers = []
                status, content_type, body = 200, 'text/html', b''
                if path == '/api/auth/login':
                    status = 302
                    headers = [('Set-Cookie', '.AspNetCore.Correlation.fixture=nonce; HttpOnly; Path=/'),
                               ('Location', fixture.sso + '/realms/mirea/login-actions/authenticate?state=fixture-state')]
                elif path == '/realms/mirea/login-actions/authenticate':
                    if self.command == 'GET' or fields.get('password') != ['fixture-password']:
                        body = fixture.context('qr-login', '/realms/mirea/login-actions/authenticate')
                    else:
                        body = fixture.context('login-otp', '/realms/mirea/login-actions/otp') if fixture.with_mfa else fixture.callback()
                elif path == '/realms/mirea/login-actions/otp':
                    body = fixture.callback() if fields.get('otp') == ['123456'] else fixture.context('login-otp', path)
                elif path == '/api/mireaauth':
                    ensure(fields.get('state') == ['fixture-state'], 'Некорректный fixture callback')
                    status = 302
                    headers = [('Set-Cookie', 'Pulse.Auth.Cookie=fixture-ticket; HttpOnly; Path=/'), ('Location', fixture.pulse + '/')]
                elif path == '/rtu_tc.rtu_attend.app.UserService/GetMeInfo':
                    ensure('Pulse.Auth.Cookie=fixture-ticket' in self.headers.get('Cookie', ''), 'GetMeInfo без сессии')
                    fixture.profiles += 1
                    # Response.authorized.user.userId; все значения синтетические.
                    subject = b'fixture-pulse-stable'
                    user = b'\x0a' + bytes([len(subject)]) + subject
                    authorized = b'\x0a' + bytes([len(user)]) + user
                    message = b'\x0a' + bytes([len(authorized)]) + authorized
                    trailer = b'grpc-status: 0\r\n'
                    body = b'\x00' + struct.pack('>I', len(message)) + message + b'\x80' + struct.pack('>I', len(trailer)) + trailer
                    content_type = 'application/grpc-web'
                elif path != '/':
                    status = 404
                self.send_response(status)
                for name, value in headers:
                    self.send_header(name, value)
                self.send_header('Content-Type', content_type)
                self.send_header('Content-Length', str(len(body)))
                self.end_headers()
                self.wfile.write(body)

        self.servers = [ThreadingHTTPServer(('127.0.0.1', 0), Handler) for _ in range(2)]
        self.pulse, self.sso = [f'http://127.0.0.1:{server.server_port}' for server in self.servers]
        for server in self.servers:
            threading.Thread(target=server.serve_forever, daemon=True).start()

    def context(self, page, action):
        return ('<script>var kcContext=' + json.dumps({'pageId': page, 'loginAction': self.sso + action}) + ';</script>').encode()

    def callback(self):
        return (f'<form method="post" action="{self.pulse}/api/mireaauth"><input type="hidden" name="code" value="fixture-code">'
                '<input type="hidden" name="state" value="fixture-state"></form>').encode()

    def close(self):
        for server in self.servers:
            server.shutdown()
            server.server_close()


def wait_ready(processes, port, context=None):
    until = time.monotonic() + 50
    while time.monotonic() < until:
        ensure(all(proc.poll() is None for proc in processes), 'Не запустилась JVM; проверьте локальный startup log')
        connection = (http.client.HTTPSConnection('127.0.0.1', port, context=context, timeout=2) if context
                      else http.client.HTTPConnection('127.0.0.1', port, timeout=2))
        try:
            connection.request('GET', '/actuator/health')
            response = connection.getresponse()
            if response.status == 200 and json.loads(response.read()).get('status') == 'UP':
                return
        except (OSError, ValueError):
            pass
        finally:
            connection.close()
        time.sleep(.2)
    raise RuntimeError('Сервисы не прошли healthcheck')


def run(args):
    java = str(Path(os.environ['JAVA_HOME']) / 'bin/java') if os.environ.get('JAVA_HOME') else shutil.which('java')
    ensure(java is not None, 'Нужна Java 21')
    services = ['identity-service', 'mirea-integration-service']
    if args.with_attendance:
        services.append('attendance-service')
    if args.with_biometric:
        services.append('biometric-service')
    paths = {service: classpath(service) for service in services}
    fixture = None if args.live else PulseFixture()
    processes = []
    try:
        with TemporaryDirectory(prefix='unibio-pulse-check-') as directory:
            root = Path(directory)
            os.chmod(root, 0o700)
            integration_http, identity_http, rpc = ports(3)
            identity_http = args.port if args.live else identity_http
            identity_rpc, engine_rpc, biometric_rpc = ports(3)
            db_mode = ';MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE'
            urls = {'identity-service': 'jdbc:h2:file:' + directory + '/identity' + db_mode,
                    'mirea-integration-service': 'jdbc:h2:file:' + directory + '/integration' + db_mode
                    + ';INIT=CREATE DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE'}
            if args.with_attendance:
                urls['attendance-service'] = 'jdbc:h2:file:' + directory + '/attendance' + db_mode
            if args.with_biometric:
                urls['biometric-service'] = 'jdbc:h2:file:' + directory + '/biometric' + db_mode
                ledger = root / 'biometric-revocations.jsonl'
                ledger.write_text('UNIBIO-MOCK-LEDGER-1\n', encoding='utf-8')
                ledger.chmod(0o600)
            if fixture:
                consent = root / 'fixture-consent.txt'
                consent.write_text('Синтетическое согласие локального HTTP-стенда. Реальные данные запрещены.', encoding='utf-8')
                consent_version = 'fixture-pulse-v1'
            else:
                consent = Path(args.consent_file).resolve(strict=True) if args.consent_file else None
                consent_version = args.consent_version or ''
            env = {key: os.environ[key] for key in ('PATH', 'JAVA_HOME', 'LANG', 'LC_ALL') if key in os.environ}
            env.update({
                'SERVER_ADDRESS': '127.0.0.1', 'GRPC_SERVER_ADDRESS': '127.0.0.1',
                'ATTENDANCE_READ_ONLY': 'true',
                'MIREA_INTEGRATION_MODE': 'mock', 'MIREA_AUTH_MODE': 'pulse',
                'UNIBIO_IDENTITY_INTERNAL_ENABLED': 'true' if args.with_attendance or args.with_biometric else 'false',
                'IDENTITY_GRPC_HOST': '127.0.0.1', 'IDENTITY_GRPC_PORT': str(identity_rpc),
                'IDENTITY_RESOLUTION_SIGNING_KEY': base64.b64encode(os.urandom(32)).decode(),
                'USER_ASSERTION_SIGNING_KEY': base64.b64encode(os.urandom(32)).decode(), 'UNIBIO_TELEMETRY_ENABLED': 'false',
                'INTEGRATION_GRPC_HOST': '127.0.0.1', 'INTEGRATION_GRPC_PORT': str(rpc), 'GRPC_SERVER_PORT': str(rpc),
                'DB_USERNAME': 'sa', 'DB_PASSWORD': '', 'SPRING_DATASOURCE_DRIVER_CLASS_NAME': 'org.h2.Driver',
                'SPRING_JPA_DATABASE_PLATFORM': 'org.hibernate.dialect.H2Dialect',
                'SERVICE_IDENTITY_SIGNING_KEY': base64.b64encode(os.urandom(32)).decode(),
                'SESSION_ENCRYPTION_KEY': base64.b64encode(os.urandom(32)).decode(),
                'PULSE_ACCOUNT_CONSENT_FILE': str(consent) if consent else '', 'PULSE_ACCOUNT_CONSENT_VERSION': consent_version,
                'ENGINE_GRPC_HOST': '127.0.0.1', 'ENGINE_GRPC_PORT': str(engine_rpc),
                'BIOMETRIC_GRPC_HOST': '127.0.0.1', 'BIOMETRIC_GRPC_PORT': str(biometric_rpc),
                'BIOMETRIC_GRPC_BIND_ADDRESS': '127.0.0.1',
                'ENGINE_BIND_ADDRESS': '127.0.0.1:' + str(engine_rpc),
                'ENGINE_PROVIDER': 'opencv', 'ENGINE_PAD_PROVIDER': 'minifasnet', 'ENGINE_WORKERS': '1',
                'ENGINE_MODEL_DIR': str(ROOT / 'backend/biometric-engine/models'),
                'ENGINE_SERVICE_IDENTITY_SIGNING_KEY': base64.b64encode(os.urandom(32)).decode(),
                'BIOMETRIC_MASTER_KEY': base64.b64encode(os.urandom(32)).decode(),
                'BIOMETRIC_PULSE_LOCAL_TEST_ENABLED': 'true',
                'BIOMETRIC_CHALLENGE_KEY': base64.b64encode(os.urandom(32)).decode(),
                'BIOMETRIC_LEDGER_FILE': str(root / 'biometric-revocations.jsonl'),
                'BIOMETRIC_CONSENT_FILE': str(Path(args.biometric_consent_file).resolve()) if args.biometric_consent_file else '',
                'BIOMETRIC_CONSENT_VERSION': args.biometric_consent_version or '',
                'LOGGING_LEVEL_ROOT': 'WARN', 'SPRING_JPA_SHOW_SQL': 'false', 'SERVER_TOMCAT_ACCESSLOG_ENABLED': 'false',
            })
            tls_context = None
            identity_env = {}
            if fixture:
                env.update({'PULSE_AUTH_ORIGIN': fixture.pulse, 'PULSE_SSO_ORIGIN': fixture.sso,
                            'UNIBIO_INTEGRATION_IDENTITY_PULSE_ALLOW_LOOPBACK_HTTP': 'true'})
            if args.live or args.https_smoke:
                tls = Path(args.tls_dir).resolve() if args.tls_dir else root / 'tls'
                if not args.tls_dir:
                    subprocess.run(['sh', str(ROOT / 'tools/local_tls.sh'), str(tls)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                tls_context = ssl.create_default_context(cafile=str(tls / 'ca.crt'))
                identity_env = {'SERVER_SSL_ENABLED': 'true', 'SERVER_SSL_CERTIFICATE': 'file:' + str(tls / 'localhost.crt'),
                                'SERVER_SSL_CERTIFICATE_PRIVATE_KEY': 'file:' + str(tls / 'localhost.key'), 'UNIBIO_AUTH_CHECK_ENABLED': 'true'}

            def boot():
                if args.with_biometric:
                    with (root / 'engine.log').open('a') as log:
                        processes.append(subprocess.Popen([str(ROOT / 'backend/biometric-engine/.venv/bin/python'), '-m', 'unibio_engine.server'],
                            cwd=ROOT / 'backend/biometric-engine', env=env, stdout=log, stderr=subprocess.STDOUT))
                for service, main, port in [('mirea-integration-service', 'integration.MireaIntegrationServiceApplication', integration_http),
                                            ('identity-service', 'identity.IdentityServiceApplication', identity_http)] + ([('attendance-service', 'attendance.AttendanceServiceApplication', args.attendance_port)] if args.with_attendance else []) + ([('biometric-service', 'biometric.BiometricServiceApplication', args.biometric_port)] if args.with_biometric else []):
                    with (root / (service + '.log')).open('a') as log:
                        processes.append(subprocess.Popen([java, '-Xmx192m', '-cp', paths[service], 'com.unibio.' + main], cwd=root,
                            env=env | {'SERVER_PORT': str(port), 'DB_URL': urls[service]} | (identity_env if service == 'identity-service' else {}),
                            stdout=log, stderr=subprocess.STDOUT))
                    wait_ready(processes, port, tls_context if service == 'identity-service' else None)

            try:
                boot()
                if args.https_smoke:
                    for path, marker in [('/auth-check', b'UNIBIO'), ('/auth-check.js', b"'use strict'"), ('/auth-check.css', b':root')]:
                        connection = http.client.HTTPSConnection('127.0.0.1', identity_http, context=tls_context, timeout=5)
                        try:
                            connection.request('GET', path)
                            response = connection.getresponse()
                            ensure(response.status == 200 and marker in response.read(), 'Нет HTTPS-интерфейса')
                            ensure(response.getheader('Cache-Control') == 'no-store' and "frame-ancestors 'none'" in response.getheader('Content-Security-Policy', ''), 'Не применены защитные заголовки')
                        finally:
                            connection.close()
                    ensure(fixture.profiles == 0, 'HTTPS smoke вызвал профиль upstream')
                    print('PASS: HTTPS UI/assets, TLS certificate validation, no-store/CSP; upstream login не вызывался.')
                    return
                if args.live:
                    print(f'Ручной вход: https://localhost:{identity_http}/auth-check', flush=True)
                    print(f'Локальный CA для проверки сертификата: {tls / "ca.crt"}', flush=True)
                    print(f'Локальные startup logs: {root}. Секреты вводите только в HTTPS-форму. Ctrl+C завершает стенд и удаляет временные БД.', flush=True)
                    while all(proc.poll() is None for proc in processes):
                        time.sleep(.5)
                    raise RuntimeError('Остановилась JVM')
                owner = None
                for with_mfa in (True, False):
                    fixture.with_mfa = with_mfa
                    browser = FixtureBrowser(identity_http)
                    browser.send(SESSION)
                    doc = browser.send(CONSENT)
                    ensure(doc['source'] == 'PULSE', 'Не активирован Pulse consent')
                    request = {'login': 'fixture', 'password': 'fixture-password', 'consentAccepted': True,
                               'consentVersion': doc['version'], 'consentHash': doc['hash']}
                    browser.send(LOGIN, body=request, csrf=False, status=403)
                    result = browser.send(LOGIN, body=request)
                    if with_mfa:
                        ensure(result['status'] == 'CHALLENGE_REQUIRED' and SESSION_COOKIE not in browser.cookies, 'Сессия до MFA')
                        browser.protected_cookie(BINDING_COOKIE)
                        reference = result['challengeReference']
                        stop_all(processes)
                        processes.clear()
                        boot()
                        result = browser.send(MFA, body={'challengeReference': reference, 'code': '123456'})
                    ensure(result['status'] == 'AUTHENTICATED', 'Нет подтверждённого входа')
                    browser.protected_cookie(SESSION_COOKIE)
                    profile = browser.send(ME)
                    ensure(profile['source'] == 'PULSE' and profile['issuer'] == 'urn:unibio:provider:pulse', 'Неверный namespace')
                    ensure(owner is None or profile['userId'] == owner, 'UUID изменился после повторного входа')
                    owner = profile['userId']
                    browser.send(LOGOUT, body={}, csrf=False, status=403)
                    browser.send(LOGOUT, body={}, status=204)
                    browser.send(ME, status=401)
                ensure(fixture.profiles == 2, 'GetMeInfo вызывался неожиданное количество раз')
                stop_all(processes)
                verify_sql(java, paths['mirea-integration-service'], urls['mirea-integration-service'], env,
                           'SELECT COUNT(*) = 1 AND MIN(OCTET_LENGTH(encrypted_token_bundle)) > 28 FROM external_sessions',
                           'Не подтверждено шифрование внешней сессии')
                print('PASS: Pulse HTTP → Java Integration → gRPC → Identity; MFA/restart, no-MFA, stable UUID, encrypted session, CSRF/logout. Attendance не запускался.')
            finally:
                stop_all(processes)
    finally:
        if fixture:
            fixture.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--https-smoke', action='store_true', help='проверить HTTPS-страницу с синтетическим upstream без входа')
    parser.add_argument('--with-biometric', action='store_true', help='добавить профиль, согласия и CPU Engine')
    parser.add_argument('--biometric-port', type=int, default=8083)
    parser.add_argument('--biometric-consent-file')
    parser.add_argument('--biometric-consent-version')
    parser.add_argument('--with-attendance', action='store_true', help='добавить сервис read-only расписания')
    parser.add_argument('--attendance-port', type=int, default=8084)
    parser.add_argument('--tls-dir', help='использовать существующие localhost.key/localhost.crt/ca.crt')
    parser.add_argument('--live', action='store_true', help='ручная проверка разрешённого аккаунта на настоящем Pulse')
    parser.add_argument('--consent-file', help='необязательный файл своего текста согласия')
    parser.add_argument('--consent-version', help='версия документа; не mock')
    parser.add_argument('--port', type=int, default=8443)
    args = parser.parse_args()
    if args.live and args.https_smoke:
        parser.error('--live и --https-smoke несовместимы')
    run(args)


if __name__ == '__main__':
    try:
        main()
    except KeyboardInterrupt:
        print('\nСтенд остановлен; временные данные удалены.')
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError) as failure:
        raise SystemExit('FAIL: ' + (str(failure) if isinstance(failure, RuntimeError) else type(failure).__name__)) from None
