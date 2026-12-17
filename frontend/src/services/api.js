export class ApiError extends Error {
  constructor(status, code) {
    super(code);
    this.status = status;
    this.code = code;
  }
}
const listeners = new Set();
export function onExpiry(listener) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}
const paths = /^\/(?:auth(?:\/|$)|me$|biometrics(?:\/|$)|attendance(?:\/|$)|schedule(?:\?|$)|admin\/enrollment-batches(?:\/|$))/;
export const isId = value => typeof value === 'string' && /^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i.test(value);
export const operationKey = () => globalThis.crypto.randomUUID();

export function cookieValue(cookies, name) {
  const values = cookies.split(';').map(part => part.trim()).filter(part => part.startsWith(name + '='));
  if (values.length !== 1) return null;
  try { return decodeURIComponent(values[0].slice(name.length + 1)); } catch { return null; }
}

export function acceptsFixtureOrigin(mockBuild, origin) {
  return mockBuild && origin.protocol === 'https:' && ['localhost', '127.0.0.1'].includes(origin.hostname);
}

export async function request(path, { method = 'GET', body, key, signal, deadline = 8000, expectAnonymous = false } = {}) {
  if (!paths.test(path) || path.includes('..') || path.includes('#') || path.includes('\\') || path.includes('//')) {
    throw new ApiError(400, 'INVALID_REQUEST');
  }
  if (signal?.aborted) throw new DOMException('Отменено', 'AbortError');
  const controller = new AbortController();
  const abort = () => controller.abort();
  signal?.addEventListener('abort', abort, { once: true });
  const timer = setTimeout(abort, deadline);
  try {
    const headers = { Accept: 'application/json, application/problem+json' };
    if (method !== 'GET') {
      const csrf = cookieValue(document.cookie, 'XSRF-TOKEN');
      if (!csrf) throw new ApiError(403, 'CSRF_REQUIRED');
      headers['X-XSRF-TOKEN'] = csrf;
    }
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (key) headers['Idempotency-Key'] = key;
    const response = await fetch('/api/v1' + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body),
      credentials: 'same-origin', redirect: 'error', cache: 'no-store', signal: controller.signal });
    if (response.status === 401 && !expectAnonymous) listeners.forEach(listener => listener());
    let data = null;
    if (response.status !== 204 && response.headers.get('content-type')?.includes('json')) {
      const raw = await response.text();
      if (raw.length) {
        try { data = JSON.parse(raw); }
        catch { if (response.ok) throw new ApiError(502, 'INVALID_RESPONSE'); }
      }
    }
    if (!response.ok) throw new ApiError(response.status, /^[A-Z0-9_]{1,70}$/.test(data?.code || '') ? data.code : 'HTTP_ERROR');
    if (!data && ![202, 204].includes(response.status)) throw new ApiError(502, 'INVALID_RESPONSE');
    return data;
  } catch (error) {
    if (error instanceof ApiError) throw error;
    if (signal?.aborted) throw new DOMException('Отменено', 'AbortError');
    throw new ApiError(503, controller.signal.aborted ? 'TIMEOUT' : 'NETWORK');
  } finally {
    clearTimeout(timer);
    signal?.removeEventListener('abort', abort);
  }
}

const n = (value) => {
  if (!isId(value)) throw new ApiError(400, 'INVALID_REQUEST');
  return value;
};
const post = (path, body, options) => request(path, { method: 'POST', body, ...options });
export const api = {
  session: signal => request('/auth/session', { signal, expectAnonymous: true }),
  me: signal => request('/me', { signal }),
  accountConsent: signal => request('/auth/account-consent', { signal }),
  login: (body, signal) => post('/auth/mirea/login', body, { signal, deadline: 35000, expectAnonymous: true }),
  mfa: (body, signal) => post('/auth/mirea/mfa', body, { signal, deadline: 35000, expectAnonymous: true }),
  resume: (challengeReference, signal) => post('/auth/mirea/resume', { challengeReference }, { signal, expectAnonymous: true }),
  revokeAccountConsent: signal => post('/auth/account-consent/revoke', {}, { signal }),
  logout: signal => post('/auth/logout', {}, { signal }),
  profile: signal => request('/biometrics/me', { signal }),
  consentDoc: signal => request('/biometrics/consent-document', { signal }),
  consent: (doc, signal) => post('/biometrics/consents', { accepted: true, version: doc.version, documentHash: doc.hash }, { signal }),
  revoke: (id, signal) => post('/biometrics/consents/' + n(id) + '/revoke', {}, { signal }),
  remove: signal => request('/biometrics/me', { method: 'DELETE', signal }),
  startEnrollment: (kind, key, version, signal) => kind === 'renewals'
    ? post('/biometrics/renewals', { expectedActiveVersionId: n(version) }, { key, signal })
    : post('/biometrics/enrollments', {}, { key, signal }),
  capture: (kind, id, challenge, frames, signal) => {
    if (!['enrollments', 'renewals', 'verifications'].includes(kind)) throw new ApiError(400, 'INVALID_REQUEST');
    return post('/biometrics/' + kind + '/' + n(id) + '/capture', { challenge, frames }, { deadline: 12000, signal });
  },
  captureStatus: (kind, id, signal) => {
    if (!['enrollments', 'renewals', 'verifications'].includes(kind)) throw new ApiError(400, 'INVALID_REQUEST');
    return request('/biometrics/' + kind + '/' + n(id), { signal });
  },
  startAttempt: (qr, key, signal) => post('/attendance/attempts', { qr_payload: qr }, { key, signal }),
  confirm: (id, qr, grant, signal) => post('/attendance/attempts/' + n(id) + '/confirm',
    { qr_payload: qr, grant_ref: grant }, { deadline: 11000, signal }),
  attempt: (id, signal) => request('/attendance/attempts/' + n(id), { signal }),
  schedule: (from, to, signal) => request('/schedule?' + new URLSearchParams({ from, to }), { signal, deadline: 30000 }),
  startBatch: (subjects, key, signal) => post('/admin/enrollment-batches', { subjects }, { key, signal }),
  batch: (id, signal) => request('/admin/enrollment-batches/' + n(id), { signal }),
};
