import { useEffect, useState } from 'react';
import { api } from '../../services/api.js';
import { eventTime } from '../../services/dates.js';
import { humanError } from '../../services/errors.js';
import { attempts, terminal } from './attemptState.js';
import { ActionButton, ErrorNotice, Notice, PageTitle, Panel, RouteLink, Skeleton } from '../../components/index.js';

export function AttemptStatus({ id, go }) {
  const [snapshot, setSnapshot] = useState({ loading: true, value: null, error: null });
  const [refresh, reload] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    let timer, count = 0, busy = false, done = false;
    const pace = [1600, 2800, 4200, 6500, 10000];
    function schedule() {
      if (!done && count - 1 < pace.length && !document.hidden) timer = setTimeout(read, pace[count - 1]);
    }
    async function read() {
      if (busy || done || document.hidden || controller.signal.aborted || count > pace.length) return;
      busy = true;
      count += 1;
      try {
        const value = await api.attempt(id, controller.signal);
        if (controller.signal.aborted) return;
        if (!['PULSE', 'DEMO'].includes(value.source) || value.attempt_id !== id) throw new Error('source');
        done = terminal(value.status) || value.status === 'WAITING_BIOMETRIC';
        setSnapshot({ loading: false, value, error: null });
      } catch (failure) {
        if (controller.signal.aborted) return;
        done = [401, 403, 404].includes(failure.status);
        setSnapshot(old => ({ ...old, loading: false, error: failure }));
      } finally {
        busy = false;
        if (!controller.signal.aborted) schedule();
      }
    }
    function visibility() {
      clearTimeout(timer);
      if (!document.hidden) read();
    }
    read();
    document.addEventListener('visibilitychange', visibility);
    return () => {
      document.removeEventListener('visibilitychange', visibility);
      clearTimeout(timer);
      controller.abort();
    };
  }, [id, refresh]);
  const value = snapshot.value;
  const [title, text, kind] = value?.source === 'DEMO' && value.status === 'CONFIRMED'
    ? ['Посещение отмечено', 'Демо-лекция · Архитектура программных систем. Запись сохранена только в UniBio.', 'positive']
    : attempts[value?.status] || attempts.UNKNOWN;
  return <>
    <PageTitle crumb="Посещаемость" title="Состояние попытки" />
    <Panel className="attempt-result">
      {snapshot.loading ? <Skeleton /> : value ? <>
        <Notice kind={kind} title={title}>{text}</Notice>
        {value.confirmed_at && value.status === 'CONFIRMED' && <p className="muted">Подтверждено в {eventTime(value.confirmed_at)} по Москве.</p>}
        {value.status === 'REJECTED' && value.code && <p className="muted">{humanError(value.code)}</p>}
        {value.status === 'WAITING_BIOMETRIC' && <Notice kind="warning">Если вы закрыли сканер, дождитесь истечения срока попытки и отсканируйте код заново.</Notice>}
      </> : <><h2>Результат пока недоступен</h2><p className="muted">Проверьте связь и обновите состояние. Новая запись не будет отправлена.</p></>}
      <ErrorNotice error={snapshot.error} />
      <div className="row">
        <ActionButton className="secondary" icon="refresh" onClick={() => reload(n => n + 1)}>Обновить статус</ActionButton>
        {value && terminal(value.status)
          ? <RouteLink to={value.status === 'CONFIRMED' ? '/' : '/scan'} go={go} className="button">{
            value.status === 'CONFIRMED' ? 'На главную' : 'Открыть сканер'}</RouteLink>
          : <RouteLink to="/" go={go} className="text-button">На главную</RouteLink>}
      </div>
    </Panel>
  </>;
}
