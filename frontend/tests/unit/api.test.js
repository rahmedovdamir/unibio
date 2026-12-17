import test from 'node:test';
import assert from 'node:assert/strict';
import { acceptsFixtureOrigin, api, cookieValue, onExpiry, request } from '../../src/services/api.js';

const id = '11111111-2222-4333-8444-555555555555';
const savedFetch = globalThis.fetch;
function stub(fn) {
  globalThis.document = { cookie: 'XSRF-TOKEN=fixture%2Fvalue; not-csrf=other' };
  globalThis.fetch = fn;
}
const respond = (body, status = 200) => new Response(JSON.stringify(body), { status,
  headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json' } });
test.afterEach(() => { globalThis.fetch = savedFetch; delete globalThis.document; });

test('доступ только явной MOCK сборке на HTTPS loopback', () => {
  assert.equal(acceptsFixtureOrigin(true, new URL('https://localhost:8443')), true);
  assert.equal(acceptsFixtureOrigin(true, new URL('https://127.0.0.1')), true);
  assert.equal(acceptsFixtureOrigin(true, new URL('http://localhost')), false);
  assert.equal(acceptsFixtureOrigin(true, new URL('https://localhost.invalid')), false);
  assert.equal(acceptsFixtureOrigin(false, new URL('https://localhost')), false);
});
test('точное тело, единственный idempotency, относительный HTTP API и CSRF', async () => {
  let calls = 0;
  const raw = 'HTTPS://test.invalid/qr?value=A%2Bb&opaque=%2f';
  stub((url, options) => {
    calls += 1;
    assert.equal(url, '/api/v1/attendance/attempts');
    assert.equal(options.credentials, 'same-origin');
    assert.equal(options.redirect, 'error');
    assert.equal(options.headers['Idempotency-Key'], 'same-key');
    assert.equal(options.headers['X-XSRF-TOKEN'], 'fixture/value');
    assert.equal(JSON.parse(options.body).qr_payload, raw);
    return respond({ attempt_id: id }, 201);
  });
  await api.startAttempt(raw, 'same-key');
  assert.equal(calls, 1);
});
test('confirm при timeout не повторяет запись, статус отдельно читается', async () => {
  const calls = [];
  stub((url, options) => {
    calls.push([url, options.method]);
    if (options.method === 'POST') return new Promise((resolve, reject) => {
      options.signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')), { once: true });
    });
    return respond({ status: 'UNKNOWN', source: 'MOCK' });
  });
  await assert.rejects(request('/attendance/attempts/' + id + '/confirm', { method: 'POST', body: {}, deadline: 5 }),
    { code: 'TIMEOUT' });
  assert.equal((await api.attempt(id)).status, 'UNKNOWN');
  assert.deepEqual(calls.map(entry => entry[1]), ['POST', 'GET']);
});
test('недействительный сеанс сообщает об истечении, отказ входа не меняет сессию', async () => {
  stub(() => respond({ code: 'AUTH_REQUIRED', detail: '<secret>' }, 401));
  let expired = 0;
  const off = onExpiry(() => { expired += 1; });
  try {
    await assert.rejects(api.me(), { code: 'AUTH_REQUIRED' });
    assert.equal(expired, 1);
    await assert.rejects(api.login({}), { code: 'AUTH_REQUIRED' });
    assert.equal(expired, 1);
  } finally { off(); }
});
test('не доверяем дублирующемуся CSRF и произвольным маршрутам', async () => {
  assert.equal(cookieValue('XSRF-TOKEN=one; XSRF-TOKEN=two', 'XSRF-TOKEN'), null);
  stub(() => assert.fail('unexpected fetch'));
  globalThis.document.cookie = '';
  await assert.rejects(api.confirm(id, 'any', 'any'), { code: 'CSRF_REQUIRED' });
  await assert.rejects(request('https://evil.invalid/qr'), { code: 'INVALID_REQUEST' });
});

test('пустые 202 и 204 не требуют JSON, ошибочный JSON не становится успехом', async () => {
  const reply = status => new Response(null, { status, headers: { 'Content-Type': 'application/json' } });
  stub(() => reply(202));
  assert.equal(await api.remove(), null);
  stub(() => reply(204));
  assert.equal(await api.revoke(id), null);
  stub(() => new Response('{', { status: 200, headers: { 'Content-Type': 'application/json' } }));
  await assert.rejects(api.me(), { code: 'INVALID_RESPONSE' });
});
