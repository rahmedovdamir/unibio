import assert from 'node:assert/strict';
import { connect } from './bidi.mjs';

// Синтетическая PULSE-сессия проверяет UI без credentials и университетских запросов.
const browser = await connect(process.argv[2]);
const origin = process.argv[3];
await browser.preload(`() => {
  if (location.origin !== ${JSON.stringify(origin)}) return;
  let authenticated = true;
  const requests = [];
  window.pulseUiRequests = requests;
  window.fetch = async (path, options = {}) => {
    requests.push([path, options.method || 'GET']);
    const user = { userId: '00000000-0000-4000-8000-000000000001', source: 'PULSE', roles: ['STUDENT'],
      issuer: 'urn:unibio:provider:pulse', displayName: 'Тестовый аккаунт МИРЭА', expiresAt: new Date(Date.now()+3600000).toISOString() };
    if (path === '/api/v1/auth/session') {
      document.cookie = 'XSRF-TOKEN=fixture-csrf; Secure; SameSite=Lax; Path=/';
      return Response.json({ authenticated, ...user });
    }
    if (path === '/api/v1/me') return Response.json(user);
    if (path === '/api/v1/auth/logout') { authenticated = false; return new Response(null, {status:204}); }
    if (path === '/api/v1/auth/account-consent') return Response.json({source:'PULSE',hash:'fixture',version:'fixture-v1',text:'Тестовый документ'});
    if (path === '/api/v1/biometrics/me') return Response.json({source:'PULSE',state:'NONE',consentState:'NONE'});
    if (path === '/api/v1/biometrics/consent-document') return Response.json({source:'PULSE',hash:'bio-fixture',version:'fixture-bio-v1',text:'Тестовый биометрический документ'});
    if (path.startsWith('/api/v1/schedule?')) return Response.json({source:'PULSE',lessons:[]});
    throw new Error('Unexpected request in PULSE UI fixture');
  };
}`);
try {
  await browser.target(1440, 1000);
  await browser.visit(origin);
  await browser.await('document.body.textContent.includes("Личный кабинет")', 'PULSE cabinet');
  await browser.clickText('a[href="/profile"]', 'Биометрия');
  await browser.await('Boolean(document.querySelector(".document-link"))', 'real biometric consent');
  assert.equal(await browser.json('pulseUiRequests.some(([path])=>path.includes("biometrics/me"))'), true);
  await browser.click('.document-link');
  await browser.await('document.querySelector("dialog")?.open', 'biometric document');
  await browser.key('\uE00C');
  await browser.clickText('a[href="/schedule"]', 'Расписание');
  await browser.await('document.body.textContent.includes("Занятий нет")', 'PULSE schedule');
  for (const width of [390, 768, 1440]) {
    await browser.target(width, 900);
    await browser.await(`innerWidth === ${width} && document.documentElement.scrollWidth <= innerWidth`, 'responsive cabinet');
  }
  await browser.click('button[aria-label="Выйти из кабинета"]');
  await browser.await('Boolean(document.querySelector("input[name=password]"))', 'login after logout');
  console.log('PASS: PULSE cabinet, navigation, biometric document and read-only schedule, responsive layout, logout');
} finally { await browser.close(); }
