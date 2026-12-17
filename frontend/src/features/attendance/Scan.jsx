import { useCallback, useEffect, useState } from 'react';
import { api, isId, operationKey } from '../../services/api.js';
import { past } from '../../services/dates.js';
import { useMutation } from '../../services/requestHooks.js';
import { ActionButton, ErrorNotice, Icon, Notice, PageTitle, Panel, RouteLink, Skeleton } from '../../components/index.js';
import { Camera } from '../camera/Camera.jsx';

export function Scan({ profile, go, recent, remember }) {
  const [attempt, setAttempt] = useState(null);
  const [error, setError] = useState(null);
  const [phase, setPhase] = useState('');
  const [seconds, setSeconds] = useState(0);
  const { busy, run } = useMutation();
  const ready = profile.data?.source === 'PULSE' && profile.data.state === 'ACTIVE' && profile.data.consentState === 'VALID';

  useEffect(() => {
    if (!attempt) return;
    const timer = window.setInterval(() => {
      const left = Math.ceil((Date.parse(attempt.expires_at) - Date.now()) / 1000);
      if (left <= 0) window.clearInterval(timer);
      setSeconds(Math.max(0, left));
    }, 500);
    return () => window.clearInterval(timer);
  }, [attempt]);

  const start = useCallback(qr => run(async signal => {
    setError(null);
    setPhase('Проверяем код занятия…');
    try {
      const data = await api.startAttempt(qr, operationKey(), signal);
      if (signal.aborted) return;
      if (data.source !== (qr === 'UNIBIO-DEMO-LECTURE-01' ? 'DEMO' : 'PULSE') || !isId(data.attempt_id) || data.status !== 'WAITING_BIOMETRIC'
        || !isId(data.verification_id) || !data.challenge || !Number.isFinite(Date.parse(data.expires_at))) {
        setError('DEPENDENCY_UNAVAILABLE');
        return;
      }
      setSeconds(Math.max(0, Math.ceil((Date.parse(data.expires_at) - Date.now()) / 1000)));
      setAttempt({ ...data, qr });
    } catch (failure) {
      if (!signal.aborted) setError(failure);
    }
  }), [run]);

  const finish = frames => run(async signal => {
    setError(null);
    setPhase('Сравниваем лицо с профилем…');
    const { verification_id: id, attempt_id: operation, qr, challenge } = attempt;
    try {
      let result;
      try {
        result = await api.capture('verifications', id, challenge, frames, signal);
      } catch (failure) {
        if (signal.aborted || failure.status < 500) throw failure;
        result = await api.captureStatus('verifications', id, signal);
      }
      if (signal.aborted) return;
      if (result.source !== 'PULSE' || result.id !== id || result.state !== 'VERIFIED' || !result.grantRef) {
        setError(result.code || 'DEPENDENCY_UNAVAILABLE');
        if (result.state !== 'WAITING_CAPTURE') setAttempt(null);
        return;
      }
      if (past(result.grantExpiresAt) || past(attempt.expires_at)) {
        setAttempt(null);
        setError('CHALLENGE_EXPIRED');
        return;
      }
      setPhase(attempt.source === 'DEMO' ? 'Подтверждаем демо-отметку…' : 'Отправляем отметку в Пульс…');
      remember(operation);
      // После отправки читаем только состояние попытки, даже если ответ потерян.
      try {
        await api.confirm(operation, qr, result.grantRef, signal);
      } finally {
        if (!signal.aborted) go('/attempts/' + operation, true);
      }
    } catch (failure) {
      if (!signal.aborted) setError(failure);
    }
  });

  return <>
    <PageTitle title="Отметиться на занятии" />
    {profile.loading ? <Panel><Skeleton /></Panel> : !ready ? <Panel title="Нужен биометрический профиль" icon="shield">
      <ErrorNotice error={profile.error} />
      <p>Проверьте согласие на обработку биометрии и завершите регистрацию профиля.</p>
      <RouteLink to="/profile" go={go} className="button">Открыть биометрию</RouteLink>
    </Panel> : <Panel className="attendance-scan" title={attempt ? 'Подтвердите личность' : 'Сканируйте QR занятия'}
      icon={attempt ? 'shield' : 'scan'} intro={attempt ? 'Шаг 2 из 2' : 'Шаг 1 из 2'}>
      {busy ? <div className="attendance-progress" role="status">
        <span className="attendance-ring"><Icon name={attempt ? 'shield' : 'scan'} size={30} /></span>
        <strong key={phase}>{phase}</strong>
      </div> : attempt ? <>
        {seconds > 0 ? <>
          <p>Осталось {seconds} с. {attempt.source === 'DEMO'
            ? 'Демо-лекция · Архитектура программных систем. Отметка останется в UniBio.'
            : 'После успешной проверки трёх кадров UniBio отправит отметку в Пульс.'}</p>
          <Camera autoCapture autoStart={!error} key={attempt.attempt_id} onCapture={finish} expiresAt={attempt.expires_at} captureLabel="Снять вручную и отметиться" />
        </> : <Notice kind="warning">Время проверки истекло. Отсканируйте актуальный код занятия.</Notice>}
        <ActionButton className="secondary" onClick={() => { setAttempt(null); setError(null); }}>Сканировать заново</ActionButton>
      </> : <>
        <p className="muted">Наведите камеру на QR-код. Затем поместите лицо в овал. Съёмка и отметка при совпадении лица произойдут автоматически.</p>
        <Camera scanner autoStart={!error} onCode={start} />
      </>}
      <ErrorNotice error={error} />
    </Panel>}
    {recent && !busy && !attempt && <RouteLink to={'/attempts/' + recent} go={go} className="text-button">Последняя попытка</RouteLink>}
  </>;
}
