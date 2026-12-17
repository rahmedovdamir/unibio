'use strict';
const login = document.querySelector('#login'), mfa = document.querySelector('#mfa');
const status = document.querySelector('#status'), logout = document.querySelector('#logout'), resume = document.querySelector('#resume');
let consent, reference;
async function request(path, body) {
  const headers = {};
  if (body !== undefined) {
    await request('/api/v1/auth/session');
    const cookie = document.cookie.split('; ').find(item => item.startsWith('XSRF-TOKEN='));
    if (!cookie) throw new Error('Не получен CSRF-токен. Обновите страницу.');
    headers['X-XSRF-TOKEN'] = decodeURIComponent(cookie.slice('XSRF-TOKEN='.length));
    headers['Content-Type'] = 'application/json';
  }
  const response = await fetch(path, {method: body === undefined ? 'GET' : 'POST', headers, credentials: 'same-origin', cache: 'no-store', redirect: 'error', body: body === undefined ? undefined : JSON.stringify(body)});
  const result = response.status === 204 ? {} : await response.json();
  if (!response.ok) throw new Error(response.status === 401 ? 'Вход не подтверждён. Проверьте данные или начните заново.' : response.status === 409 ? 'Попытка уже обработана. Проверьте сессию или начните заново.' : 'Запрос не выполнен. Проверьте доступность сервиса и начните заново.');
  return result;
}
async function session() {
  const result = await request('/api/v1/auth/session');
  login.hidden = logout.hidden = false;
  if (result.authenticated) { login.hidden = true; logout.hidden = false; mfa.hidden = resume.hidden = true; reference = undefined; status.textContent = 'Вход выполнен. Локальная сессия UniBio активна.'; }
  else { logout.hidden = true; status.textContent = 'Можно выполнить вход.'; }
}
function show(result) {
  reference = result.challengeReference;
  mfa.hidden = result.status !== 'CHALLENGE_REQUIRED';
  resume.hidden = result.status !== 'BIND_PENDING';
  login.hidden = !mfa.hidden || !resume.hidden;
  status.textContent = result.status === 'CHALLENGE_REQUIRED' ? 'Введите код из настроенного способа MFA МИРЭА.' : result.status === 'REQUIRED_ACTION' ? 'SSO требует дополнительного действия. Завершите его на официальном сайте МИРЭА, затем начните вход заново.' : result.status === 'BIND_PENDING' ? 'Проверка завершена. Повторите привязку сессии.' : result.status === 'AUTHENTICATED' ? 'Вход выполнен.' : 'Вход не подтверждён. Начните заново.';
  if (result.status === 'AUTHENTICATED') return session();
  if (!mfa.hidden) mfa.elements.code.focus();
}
async function submit(form, operation) {
  const buttons = [...document.querySelectorAll('button')];
  buttons.forEach(button => button.disabled = true);
  try { const result = await operation(); if (result) await show(result); }
  catch (error) { status.textContent = error.message; }
  finally { if (form.elements.password) form.elements.password.value = ''; if (form.elements.code) form.elements.code.value = ''; buttons.forEach(button => button.disabled = false); }
}
login.addEventListener('submit', event => { event.preventDefault(); submit(login, () => request('/api/v1/auth/mirea/login', {login: login.elements.login.value, password: login.elements.password.value, consentAccepted: login.elements.consent.checked, consentVersion: consent.version, consentHash: consent.hash})); });
mfa.addEventListener('submit', event => { event.preventDefault(); submit(mfa, () => request('/api/v1/auth/mirea/mfa', {challengeReference: reference, code: mfa.elements.code.value})); });
resume.addEventListener('click', () => submit(login, () => request('/api/v1/auth/mirea/resume', {challengeReference: reference})));
logout.addEventListener('click', () => submit(login, async () => { await request('/api/v1/auth/logout', {}); await session(); return null; }));
(async () => { try { if (!window.isSecureContext || location.protocol !== 'https:') throw new Error('Для проверки требуется HTTPS.'); consent = await request('/api/v1/auth/account-consent'); document.querySelector('#document').textContent = consent.text; await session(); document.querySelector('#enter').disabled = false; } catch (error) { status.textContent = error.message; } })();
