import test from 'node:test';
import assert from 'node:assert/strict';
import { api, cookieValue, onExpiry, request } from '../../src/services/api.js';

const id = '11111111-2222-4333-8444-555555555555';
const savedFetch = globalThis.fetch;
function stub(fn) {
  globalThis.document = { cookie: 'XSRF-TOKEN=fixture%2Fvalue; not-csrf=other' };
  globalThis.fetch = fn;
}
const respond = (body, status = 200) => new Response(JSON.stringify(body), { status,
  headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json' } });
test.afterEach(() => { globalThis.fetch = savedFetch; delete globalThis.document; });

test('точное тело, единственный idempotency, относительный HTTP API и CSRF', async () => {
  let calls = 0;
  stub((url, options) => {
    calls += 1;
    assert.equal(url, '/api/v1/biometrics/enrollments');
    assert.equal(options.credentials, 'same-origin');
    assert.equal(options.redirect, 'error');
    assert.equal(options.headers['Idempotency-Key'], 'same-key');
    assert.equal(options.headers['X-XSRF-TOKEN'], 'fixture/value');
    assert.deepEqual(JSON.parse(options.body), {});
    return respond({ id }, 201);
  });
  await api.startEnrollment('enrollments', 'same-key');
  assert.equal(calls, 1);
});
test('capture при timeout не повторяет запись, статус отдельно читается', async () => {
  const calls = [];
  stub((url, options) => {
    calls.push([url, options.method]);
    if (options.method === 'POST') return new Promise((resolve, reject) => {
      options.signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')), { once: true });
    });
    return respond({ state: 'PENDING_CONFIRMATION', source: 'PULSE' });
  });
  await assert.rejects(request('/biometrics/enrollments/' + id + '/capture', { method: 'POST', body: {}, deadline: 5 }),
    { code: 'TIMEOUT' });
  assert.equal((await api.captureStatus('enrollments', id)).state, 'PENDING_CONFIRMATION');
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
  await assert.rejects(api.remove(), { code: 'CSRF_REQUIRED' });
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

test('при потере ответа на отметку статус читаем без повторной отправки QR', async () => {
  const calls = [];
  stub((url, options) => {
    calls.push([url, options.method]);
    if (options.method === 'GET') return respond({ status: 'CONFIRMED' });
    assert.equal(options.headers['X-XSRF-TOKEN'], 'fixture/value');
    const body = JSON.parse(options.body);
    if (url.endsWith('/attempts')) {
      assert.deepEqual(body, { qr_payload: id });
      assert.equal(options.headers['Idempotency-Key'], 'attempt-key');
      return respond({ attempt_id: id }, 201);
    }
    assert.deepEqual(body, { qr_payload: id, grant_ref: 'single-use' });
    throw new TypeError('network');
  });
  const attempt = await api.startAttempt(id, 'attempt-key');
  await assert.rejects(api.confirm(attempt.attempt_id, id, 'single-use'), { code: 'NETWORK' });
  assert.equal((await api.attempt(id)).status, 'CONFIRMED');
  const root = '/api/v1/attendance/attempts';
  assert.deepEqual(calls, [[root, 'POST'], [root + '/' + id + '/confirm', 'POST'], [root + '/' + id, 'GET']]);
});

test('расписание объединяет запросы, обновляется вручную и не кэширует ошибки', async () => {
  const { scheduleCache } = await import('../../src/features/schedule/cache.js');
  const cache = scheduleCache();
  let calls = 0;
  stub(() => {
    calls += 1;
    return calls === 2 ? respond({ code: 'DEPENDENCY_UNAVAILABLE' }, 503) : respond({ source: 'PULSE', lessons: [] });
  });
  const date = '2026-12-19';
  await Promise.all([cache.load(date), cache.load(date)]);
  await cache.load(date);
  assert.equal(calls, 1);
  await assert.rejects(cache.load(date, true), { status: 503 });
  await cache.load(date);
  assert.equal(calls, 3);
  cache.close();
});
