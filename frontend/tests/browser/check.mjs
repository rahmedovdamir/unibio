import assert from 'node:assert/strict';
import { connect, sleep } from './bidi.mjs';

const [profile, origin, mode] = process.argv.slice(2);
const b = await connect(profile);
const encode = JSON.stringify;
const fakeCamera = `() => {
  if (location.origin !== ` + encode(origin) + ` || !navigator.mediaDevices) return;
  const state = { allowed: false, calls: [], tracks: [] };
  Object.defineProperty(window, 'testCamera', { value: state });
  navigator.mediaDevices.getUserMedia = async constraints => {
    state.calls.push(Boolean(constraints.audio));
    if (!state.allowed) throw new DOMException('Test permission denied', 'NotAllowedError');
    const img = new Image();
    img.src = '/__test/qr.png';
    await img.decode();
    const canvas = document.createElement('canvas');
    canvas.width = img.width; canvas.height = img.height;
    const graphics = canvas.getContext('2d');
    graphics.drawImage(img, 0, 0);
    const stream = canvas.captureStream(12);
    const track = stream.getVideoTracks()[0];
    const nativeStop = track.stop.bind(track);
    const cell = { stopped: false };
    track.stop = () => { cell.stopped = true; nativeStop(); };
    state.tracks.push(cell);
    function draw() { if (!cell.stopped) { graphics.drawImage(img, 0, 0); setTimeout(draw, 50); } }
    draw();
    return stream;
  };
}`;
const shows = (pattern, ms) => b.await(`new RegExp(`+encode(pattern)+`,'i').test(document.body.innerText)`, pattern, ms);
const button = async pattern => {
  await b.await(`[...document.querySelectorAll('button')].some(e=>e.offsetWidth&&!e.disabled&&new RegExp(`+encode(pattern)+`,'i').test((e.getAttribute("aria-label")||e.textContent).trim()))`, pattern);
  await b.clickText('button', pattern);
};
const nav = async (target) => {
  const selector = 'a[href="' + target + '"]';
  await b.await(`[...document.querySelectorAll(`+encode(selector)+`)].some(e=>e.offsetWidth)`, 'navigation ' + target);
  await b.clickText(selector, '.*');
};
async function dimensions(width, height) {
  await b.target(width, height);
  await sleep(85);
  assert.equal(await b.json('innerWidth'), width);
  assert.ok(await b.json('document.documentElement.scrollWidth <= innerWidth'));
}
try {
  await b.preload(fakeCamera);
  await dimensions(1280, 900);
  await b.visit(origin + '/schedule');
  if (mode === 'production') {
    await shows('Вход в UniBio');
    assert.equal(await b.json('document.querySelectorAll("input,textarea,video").length'), 0);
    assert.equal(await b.json('Boolean(document.querySelector("nav"))'), false);
    console.log('PASS: production build rejects MOCK account without bundled fixtures');
  } else {
    await shows('Вход в UniBio');
    assert.ok(await b.json('isSecureContext'));
    await b.await('Boolean(window.testCamera)', 'isolated camera fixture');
    assert.equal(await b.json('testCamera.calls.length'), 0);
    const checkbox = 'input[type=checkbox]';
    await b.await(`Boolean(document.querySelector('input[type=checkbox]'))`, 'account consent');
    assert.ok(await b.json('!document.querySelector("input[type=checkbox]").checked'));
    assert.ok(await b.json('[...document.querySelectorAll("button")].some(b=>b.disabled&&b.textContent.includes("Войти в тестовый кабинет"))'));
    await b.click(checkbox);
    await button('^Войти в тестовый кабинет$');
    await shows('Подтверждение входа');
    await button('^Подтвердить тестовый вход$');
    await shows('Занятия на выбранный день');
    assert.ok(await b.json('!document.cookie.includes("__Host-unibio")'));
    await b.reload();
    await shows('Занятия на выбранный день');
    assert.ok(await b.json('Boolean(document.querySelector("[aria-current=date]"))'));
    await dimensions(360, 780);
    await b.key('\uE004');
    assert.ok(await b.json('document.activeElement!==document.body'));
    assert.ok(await b.json('matchMedia("(prefers-reduced-motion: reduce)").matches'));
    await nav('/profile');
    await shows('Биометрический профиль');
    await b.await(`Boolean(document.querySelector('input[type=checkbox]'))`, 'biometric consent');
    assert.ok(await b.json('!document.querySelector("input[type=checkbox]").checked'));
    await b.click(checkbox);
    await button('^Принять согласие$');
    await button('^Начать регистрацию$');
    await button('^Предпросмотр камеры$');
    await button('^Открыть предпросмотр камеры$');
    await shows('Не удалось получить разрешение камеры');
    assert.ok(await b.json('testCamera.calls.length === 1 && testCamera.calls.every(audio => !audio)'));
    await b.json('testCamera.allowed = true');
    await button('^Открыть предпросмотр камеры$');
    await b.await('testCamera.tracks.length===1', 'preview has a track');
    await button('^Отправить тестовые кадры$');
    await shows('Сервер подтвердил проверку');
    await b.await('testCamera.tracks.every(t=>t.stopped)', 'preview track stopped');
    await button('^Закрыть шаг$');
    await button('^Обновить профиль$');
    await button('^Отправить тестовые кадры$');
    await shows('Сервер подтвердил проверку');
    await button('^Закрыть шаг$');
    await nav('/scan');
    await button('^Включить камеру$');
    await button('^Включить камеру$');
    await b.await('testCamera.tracks.length === 2', 'QR camera preview');
    await button('^Отправить тестовые кадры$');
    if (mode === 'delayed') {
      await shows('Результат пока неизвестен', 17000);
      assert.ok(await b.json('!document.body.innerText.includes("Тестовая отметка подтверждена")'));
      assert.ok(await b.json('[...document.querySelectorAll("button")].every(b=>!b.textContent.includes("Повторить отметку"))'));
    }
    await shows('Тестовая отметка подтверждена', 24000);
    assert.ok(await b.json('testCamera.tracks.every(t=>t.stopped) && testCamera.calls.every(audio=>!audio)'));
    assert.ok(await b.json('localStorage.length===0 && sessionStorage.length===0'));
    await nav('/data');
    await button('^Удалить профиль$');
    await b.await('Boolean(document.querySelector("dialog[open]"))', 'confirmation dialog');
    await b.key('\uE00c');
    await b.await('!document.querySelector("dialog[open]")', 'Escape closes dialog');
    assert.ok(await b.json('document.activeElement.textContent.includes("Удалить профиль")'));
    await button('^Удалить профиль$');
    await button('^Подтвердить удаление$');
    await b.await('!document.querySelector("dialog[open]")', 'deletion request completed');
    await shows('Сервер принял запрос на удаление|Сервер больше не показывает активный биометрический профиль')
      .catch(async error => {
        const errors = await b.json('[...document.querySelectorAll("[role=alert]")].map(x=>x.textContent)');
        throw new Error(error.message + ': ' + JSON.stringify(errors));
      });
    await button('^Отозвать согласие$');
    await b.await('Boolean(document.querySelector("dialog[open]"))', 'revoke dialog');
    await button('^Подтвердить отзыв$');
    await shows('Согласие отозвано').catch(async error => {
      const diagnostics = await b.json('({ dialog: Boolean(document.querySelector("dialog[open]")), errors: [...document.querySelectorAll("[role=alert]")].map(x=>x.textContent) })');
      throw new Error(error.message + ': ' + JSON.stringify(diagnostics));
    });
    await button('^Выйти из кабинета$');
    await shows('Вход в UniBio');
    console.log('PASS: real HTTPS login/MFA, 360px/reduced motion, consent, enrollment, renewal, camera, QR, status, revoke and logout');
  }
} finally { await b.close(); }
