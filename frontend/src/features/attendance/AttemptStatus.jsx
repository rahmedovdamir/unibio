import { useEffect, useState } from 'react';
import { api } from '../../services/api.js';
import { eventTime } from '../../services/dates.js';
import { humanError } from '../../services/errors.js';
import { attempts, terminal } from './attemptState.js';
import { ActionButton, ErrorNotice, Icon, Notice, PageTitle, Panel, Pill, RouteLink, Skeleton } from '../../components/index.js';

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
        if (value.source !== 'MOCK') throw new Error('source');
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
  const [title, text, kind] = value ? attempts[value.status] || attempts.UNKNOWN : attempts.UNKNOWN;
  return <>
    <PageTitle crumb="Посещаемость" title="Состояние попытки" description="Здесь отображается только результат, который вернул сервер." />
    <Panel className="attempt-result">
      {snapshot.loading ? <Skeleton /> : value ? <>
        <div className={'result-icon result-icon--' + kind}><Icon name={kind === 'positive' ? 'check' : 'clock'} size={30} /></div>
        <Pill kind={kind}>{value.status === 'CONFIRMED' ? 'Подтверждено сервером' : 'Тестовый контур'}</Pill>
        <div className="attempt-copy" role="status"><h2>{title}</h2><p>{text}</p></div>
        {value.confirmed_at && value.status === 'CONFIRMED' && <p className="muted">Подтверждено в {eventTime(value.confirmed_at)} по Москве.</p>}
        {value.status === 'REJECTED' && value.code && <p className="muted">{humanError(value.code)}</p>}
        {value.status === 'WAITING_BIOMETRIC' && <Notice kind="warning">Продолжение доступно только в сканере этой попытки.
          После закрытия сканера дождитесь окончания срока; исходный QR в приложении не восстанавливается.</Notice>}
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
