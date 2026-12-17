import { useCallback, useRef, useState } from 'react';
import { api, operationKey } from '../../services/api.js';
import { Camera, FixtureCapture } from '../camera/Camera.jsx';
import { acceptQr } from '../camera/qr.js';
import { terminal } from './attemptState.js';
import { eventTime, past } from '../../services/dates.js';
import { profileReady } from '../biometrics/profileState.js';
import { humanError } from '../../services/errors.js';
import { useMutation } from '../../services/requestHooks.js';
import { ActionButton, Empty, ErrorNotice, Icon, Notice, PageTitle, Panel, RouteLink, Skeleton } from '../../components/index.js';

export function Scan({ profile, fixture, go, recent, remember }) {
  const [scanner, openScanner] = useState(false);
  const [manual, setManual] = useState('');
  const [attempt, setAttempt] = useState(null);
  const [error, setError] = useState(null);
  const [startRetry, setStartRetry] = useState(false);
  const [phase, setPhase] = useState('');
  const inFlight = useRef(null);
  const confirmSent = useRef(false);
  const { busy, run } = useMutation();
  const ready = profileReady(profile.data);

  const start = useCallback((payload, retry = false) => {
    if (!ready || !acceptQr(payload) || (inFlight.current && !retry)) return;
    const intent = retry ? inFlight.current : Object.freeze({ payload, key: operationKey() });
    if (!intent || intent.payload !== payload) return;
    inFlight.current = intent;
    openScanner(false);
    setManual('');
    setError(null);
    setStartRetry(false);
    setPhase('Создаём попытку…');
    return run(async signal => {
      try {
        const response = await api.startAttempt(intent.payload, intent.key, signal);
        if (response.source !== 'MOCK') {
          inFlight.current = null;
          setError('DEPENDENCY_UNAVAILABLE');
          return;
        }
        remember(response.attempt_id);
        if (response.status !== 'WAITING_BIOMETRIC' || !response.challenge || !response.verification_id) {
          inFlight.current = null;
          go('/attempts/' + response.attempt_id);
          return;
        }
        setAttempt(response);
      } catch (failure) {
        if (signal.aborted) return;
        setError(failure);
        if (failure.status >= 500) setStartRetry(true);
        else inFlight.current = null;
      } finally {
        if (!signal.aborted) setPhase('');
      }
    });
  }, [go, ready, remember, run]);

  const finish = (frames) => run(async signal => {
    const intent = inFlight.current;
    if (!attempt || !intent || confirmSent.current) return;
    if (past(attempt.expires_at)) {
      inFlight.current = null;
      go('/attempts/' + attempt.attempt_id);
      return;
    }
    setError(null);
    try {
      setPhase('Проверяем тестовые кадры…');
      let verification;
      try {
        verification = await api.capture('verifications', attempt.verification_id, attempt.challenge, frames, signal);
      } catch (failure) {
        if (signal.aborted) return;
        if (failure.status < 500) throw failure;
        // При потере ответа сначала читаем статус; запись кадров автоматически не повторяется.
        verification = await api.captureStatus('verifications', attempt.verification_id, signal);
      }
      if (verification.source !== 'MOCK' || verification.state !== 'VERIFIED' || !verification.grantRef) {
        setError(verification.code || 'QUALITY_REJECTED');
        if (terminal(verification.state) || past(verification.expiresAt)) {
          inFlight.current = null;
          go('/attempts/' + attempt.attempt_id);
        }
        return;
      }
      if (past(verification.grantExpiresAt) || past(attempt.expires_at)) {
        inFlight.current = null;
        go('/attempts/' + attempt.attempt_id);
        return;
      }
      confirmSent.current = true;
      setPhase('Подтверждаем отметку…');
      try {
        await api.confirm(attempt.attempt_id, intent.payload, verification.grantRef, signal);
      } catch {
        // Даже серверная ошибка не доказывает, что запись не произошла.
      } finally {
        inFlight.current = null;
        if (!signal.aborted) go('/attempts/' + attempt.attempt_id);
      }
    } catch (failure) {
      if (!signal.aborted) setError(failure);
    } finally {
      if (!signal.aborted) setPhase('');
    }
  });

  return <>
    <PageTitle crumb="Посещаемость" title="Сканировать QR"
      description="Откройте тестовый QR занятия и подтвердите проверку. QR не используется как ссылка." />
    {profile.loading && !profile.data ? <Panel><Skeleton /></Panel> : !ready
      ? <Panel><Empty title="Сначала подготовьте профиль" icon="shield"
        text={profile.error ? humanError(profile.error) : 'Для отметки нужны действующий биометрический профиль и согласие.'}
        action={<RouteLink to="/profile" go={go} className="button">Открыть профиль <Icon name="arrow" size={18} /></RouteLink>} /></Panel>
      : attempt ? <Panel title="Подтвердите личность" icon="shield" intro="Шаг 2 из 2">
        <p className="muted">Отправка тестовых кадров запускает проверку и при успешном ответе завершает тестовую отметку.
          Срок попытки до {eventTime(attempt.expires_at)} по Москве.</p>
        <FixtureCapture frames={fixture.frames} onCapture={finish} busy={busy} expiresAt={attempt.expires_at} />
        <ActionButton className="quiet" disabled={busy} onClick={() => go('/attempts/' + attempt.attempt_id)}>Открыть статус без отправки</ActionButton>
      </Panel>
      : <div className="split scan-grid">
        <Panel title="QR занятия" intro="Шаг 1 из 2" icon="scan">
          {scanner ? <Camera scanner onCode={start} /> : <Empty icon="scan" title="Наведите камеру на код"
            text="Камера включится только по вашей кнопке. Адреса из QR не открываются."
            action={<ActionButton icon="camera" disabled={busy || startRetry} onClick={() => openScanner(true)}>Включить камеру</ActionButton>} />}
          {scanner && <ActionButton className="quiet" onClick={() => openScanner(false)}>Закрыть сканер</ActionButton>}
        </Panel>
        <Panel title="Резервный способ" icon="file" intro="Если камера недоступна">
          <label className="field">Текст тестового QR<textarea rows={3} maxLength={4096} autoComplete="off" spellCheck="false"
            value={manual} disabled={busy || startRetry} onChange={event => setManual(event.target.value)} />
          </label>
          <ActionButton className="secondary" disabled={busy || !acceptQr(manual) || startRetry}
            onClick={() => start(manual)}>Использовать тестовый QR</ActionButton>
          {startRetry && <ActionButton className="secondary" icon="refresh" disabled={busy}
            onClick={() => start(inFlight.current?.payload, true)}>Повторить тот же запрос</ActionButton>}
          <p className="muted">Значение передаётся без изменения. Используйте только тестовые коды.</p>
        </Panel>
      </div>}
    {phase && <p className="live-status" role="status"><span className="spinner" />{phase}</p>}
    <ErrorNotice error={error} />
    {recent && !attempt && <RouteLink to={'/attempts/' + recent} go={go} className="text-button">Открыть предыдущую попытку <Icon name="arrow" size={16} /></RouteLink>}
  </>;
}
