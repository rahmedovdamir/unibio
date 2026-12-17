import test from 'node:test';
import assert from 'node:assert/strict';
import { dayMoscow, monday, past, shiftDay } from '../../src/services/dates.js';
import { humanError } from '../../src/services/errors.js';
import { profileReady } from '../../src/features/biometrics/profileState.js';
import { attempts, terminal } from '../../src/features/attendance/attemptState.js';
import { acceptQr } from '../../src/features/camera/qr.js';

test('локальная дата backend не смещается из-за зон', () => {
  assert.equal(dayMoscow('2026-12-31T22:00:00Z'), '2027-01-01');
  assert.equal(monday('2027-01-03'), '2026-12-28');
  assert.equal(monday('2027-01-04'), '2027-01-04');
  assert.equal(shiftDay('2027-02-28', 1), '2027-03-01');
});

test('готов только MOCK + ACTIVE + VALID', () => {
  const profile = { source: 'MOCK', state: 'ACTIVE', consentState: 'VALID' };
  assert.ok(profileReady(profile));
  for (const patch of [{ consentState: 'REVOKED' }, { consentState: 'OUTDATED' }, { source: 'PULSE' }, { state: 'PENDING_CONFIRMATION' }]) {
    assert.equal(profileReady({ ...profile, ...patch }), false);
  }
});

test('неопределённость не является успехом, ошибку backend не рендерим', () => {
  assert.equal(terminal('UNKNOWN'), false);
  assert.equal(terminal('DISPATCHING'), false);
  assert.equal(terminal('CONFIRMED'), true);
  assert.equal(attempts.UNKNOWN[2], 'warning');
  assert.equal(attempts.CONFIRMED[2], 'positive');
  assert.match(humanError('STEP_UP_REQUIRED'), /MFA/);
  assert.doesNotMatch(humanError({ status: 503, code: '<img src=x>' }), /img/);
});

test('передаём исходный QR как данные, срок не продлеваем', () => {
  assert.equal(acceptQr('A%2FQR/1?mixed=true'), true);
  assert.equal(acceptQr('   '), false);
  assert.equal(acceptQr('A'.repeat(4097)), false);
  assert.equal(past('2026-12-31T21:00:00Z', Date.parse('2026-12-31T21:00:00Z')), true);
});
