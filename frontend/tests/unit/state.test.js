import test from 'node:test';
import assert from 'node:assert/strict';
import { dayMoscow, monday, past, shiftDay } from '../../src/services/dates.js';
import { humanError } from '../../src/services/errors.js';
import { acceptQr } from '../../src/features/camera/qr.js';

test('локальная дата backend не смещается из-за зон', () => {
  assert.equal(dayMoscow('2026-12-31T22:00:00Z'), '2027-01-01');
  assert.equal(monday('2027-01-03'), '2026-12-28');
  assert.equal(monday('2027-01-04'), '2027-01-04');
  assert.equal(shiftDay('2027-02-28', 1), '2027-03-01');
});

test('не рендерим детали ошибки backend', () => {
  assert.match(humanError('STEP_UP_REQUIRED'), /MFA/);
  assert.doesNotMatch(humanError({ status: 503, code: '<img src=x>' }), /img/);
});

test('передаём исходный QR как данные, срок не продлеваем', () => {
  assert.equal(acceptQr('A%2FQR/1?mixed=true'), true);
  assert.equal(acceptQr('   '), false);
  assert.equal(acceptQr('A'.repeat(4097)), false);
  assert.equal(past('2026-12-31T21:00:00Z', Date.parse('2026-12-31T21:00:00Z')), true);
});
