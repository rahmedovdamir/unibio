import { useCallback, useState } from 'react';
import { api, isId, operationKey } from '../../services/api.js';
import { eventTime, past } from '../../services/dates.js';
import { useLoad, useMutation } from '../../services/requestHooks.js';
import { Camera, FixtureCapture } from '../camera/Camera.jsx';
import { ConsentPanel } from './ConsentPanel.jsx';
import { profileState } from './profileState.js';
import { ActionButton, Empty, ErrorNotice, Icon, Notice, PageTitle, Panel, Pill, Skeleton } from '../../components/index.js';

export function Biometric({ profile, refresh, fixture, go, restore }) {
  const [flow, setFlow] = useState(null);
  const restoreKind = restore?.kind;
  const restoreId = restore?.id;
  const lookup = useCallback(signal => restoreId ? api.captureStatus(restoreKind, restoreId, signal) : Promise.resolve(null), [restoreKind, restoreId]);
  const readback = useLoad(lookup);
  const [request, setRequest] = useState(null);
  const [error, setError] = useState(null);
  const mutation = useMutation();
  const data = profile.data;
  const Capture = data?.source === 'PULSE' ? Camera : FixtureCapture;
  const [label, tone] = profileState(data);
  const enrolled = data?.state === 'ACTIVE' && data?.consentState === 'VALID';

  const begin = (kind) => mutation.run(async signal => {
    setError(null);
    const intent = request?.kind === kind ? request : { kind, key: operationKey(), version: data?.activeVersionId };
    setRequest(intent);
    try {
      const response = await api.startEnrollment(kind, intent.key, intent.version, signal);
      if (response.source !== data?.source) { setError('DEPENDENCY_UNAVAILABLE'); return; }
      setRequest(null);
      setFlow({ kind, value: response });
      if (isId(response.id)) window.history.replaceState(null, '', '/profile/' + kind + '/' + response.id);
      if (response.state === 'ACTIVE') refresh();
    } catch (failure) {
      if (!signal.aborted) {
        setError(failure);
        if (failure.status < 500) setRequest(null);
      }
    }
  });

  function capture(frames) {
    return mutation.run(async signal => {
      if (!flow?.value.challenge || past(flow.value.expiresAt)) { setError('CHALLENGE_EXPIRED'); return; }
      setError(null);
      let result;
      try {
        result = await api.capture(flow.kind, flow.value.id, flow.value.challenge, frames, signal);
      } catch (failure) {
        if (signal.aborted) return;
        if (failure.status >= 500) {
          try { result = await api.captureStatus(flow.kind, flow.value.id, signal); } catch { /* Не повторяем отправку кадров. */ }
        }
        if (!result) { setError(failure); return; }
      }
      if (result.source !== data?.source) { setError('DEPENDENCY_UNAVAILABLE'); return; }
      setFlow({ ...flow, value: { ...result, challenge: result.state === 'PENDING_CONFIRMATION' ? flow.value.challenge : undefined } });
      if (result.state === 'ACTIVE') refresh();
      else if (result.code) setError(result.code);
    });
  }

  return <>
    <PageTitle crumb="Профиль" title="Биометрический профиль"
      description="Управляйте регистрацией и согласием на биометрическую проверку." />
    {profile.loading && !data ? <Panel><Skeleton /></Panel> : profile.error ? <Panel>
      <ErrorNotice error={profile.error} /><ActionButton className="secondary" onClick={refresh}>Обновить состояние</ActionButton>
    </Panel> : <div className="split profile-grid">
      <Panel title="Состояние профиля" icon="profile" intro={data?.source === 'MOCK' ? 'Синтетическая проверка' : 'Аккаунт МИРЭА'}>
        <Pill kind={tone}>{label}</Pill>
        <div className="feature-rows"><div><Icon name="shield" /><span><b>Эталон создаёт сервер</b><small>Для регистрации используется фото из университетской системы.</small></span></div>
          <div><Icon name="lock" /><span><b>Обновление с подтверждением</b><small>Текущий эталон остаётся действующим до подтверждения замены.</small></span></div></div>
        {!flow && !restore && data?.consentState === 'VALID' && ['MOCK', 'PULSE'].includes(data?.source) && <ActionButton icon={enrolled ? 'refresh' : 'plus'}
          disabled={mutation.busy} onClick={() => begin(request?.kind || (enrolled ? 'renewals' : 'enrollments'))}>
          {mutation.busy ? 'Подготавливаем…' : request ? 'Продолжить тот же запрос' : enrolled ? 'Обновить профиль' : 'Начать регистрацию'}</ActionButton>}
        {!flow && data?.consentState !== 'VALID' && <Notice>Для регистрации сначала оформите согласие.</Notice>}
        {!flow && error?.code === 'STEP_UP_REQUIRED' && <ActionButton className="secondary" onClick={() => go('/data')}>Перейти к настройкам сеанса</ActionButton>}
        {!flow && <ErrorNotice error={error} />}
      </Panel>
      <ConsentPanel profile={data} refresh={refresh} />
    </div>}
    {restore && !flow && <Panel title="Статус предыдущей проверки" icon="clock">
      {readback.loading ? <Skeleton rows={2} /> : readback.error ? <ErrorNotice error={readback.error} />
        : readback.data?.source !== data?.source ? <Notice kind="warning">Статус недоступен.</Notice>
        : readback.data?.state === 'ACTIVE' ? <Notice kind="positive">Сервер подтвердил активацию профиля.</Notice>
        : readback.data?.state === 'PENDING_CONFIRMATION'
          ? <Notice kind="warning">Проверка ожидает подтверждения до {eventTime(readback.data.expiresAt)} по Москве.
              После перезагрузки одноразовое подтверждение не восстанавливается. Если исходная вкладка закрыта, дождитесь окончания срока.</Notice>
          : <Notice>Проверка больше не ожидает подтверждения.</Notice>}
      <div className="row"><ActionButton className="secondary" onClick={readback.refresh}>Обновить статус</ActionButton>
        <ActionButton className="quiet" onClick={() => go('/profile', true)}>Закрыть статус</ActionButton></div>
    </Panel>}
    {flow && <Panel title={flow.kind === 'renewals' ? 'Обновление профиля' : 'Подтверждение регистрации'} icon="camera">
      {flow.value.state === 'ACTIVE' ? <Notice kind="positive" title="Профиль активен">Сервер подтвердил проверку.</Notice>
        : flow.value.state === 'PENDING_CONFIRMATION' && flow.value.challenge && !past(flow.value.expiresAt)
          ? <Capture frames={fixture?.frames} onCapture={capture} busy={mutation.busy} expiresAt={flow.value.expiresAt}>
            <p className="muted">Срок до {eventTime(flow.value.expiresAt)} по Москве. Осталось попыток: {flow.value.remainingAttempts}.</p>
          </Capture> : <Notice kind="warning">Подтверждение не удалось продолжить. Обновите состояние профиля.</Notice>}
      {error && <ErrorNotice error={error} />}
      <ActionButton className="quiet" onClick={() => { mutation.cancel(); setFlow(null); setError(null); refresh(); go('/profile', true); }}>Закрыть шаг</ActionButton>
    </Panel>}
  </>;
}
