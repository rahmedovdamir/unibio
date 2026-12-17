import { useState } from 'react';
import { api, isId, operationKey } from '../../services/api.js';
import { useMutation } from '../../services/requestHooks.js';
import { humanError } from '../../services/errors.js';
import { ActionButton, Notice, PageTitle, Panel } from '../../components/index.js';

export function BatchManager() {
  const [value, setValue] = useState('');
  const [id, setId] = useState('');
  const [result, setResult] = useState(null);
  const [error, setError] = useState(null);
  const [pending, setPending] = useState(null);
  const mutation = useMutation();
  const labels = { WAITING_EVENT: 'Ожидают события', QUEUED: 'В очереди', RUNNING: 'В работе', RETRY_WAIT: 'Ожидают продолжения',
    COMPLETED: 'Подготовлены', FAILED: 'С ошибкой', CANCELLED: 'Отменены', ADOPTED: 'Приняты', EXPIRED: 'Истекли', NEEDS_REENROLLMENT: 'Нужна регистрация' };
  function action(kind) {
    return mutation.run(async signal => {
      setError(null);
      try {
        const subjects = (pending?.subjects ?? value.split(/[\s,]+/).filter(Boolean));
        if (kind === 'create' && (!subjects.length || subjects.length > 500 || subjects.some(value => !isId(value)))) {
          setError('INVALID_REQUEST'); return;
        }
        const intent = kind === 'create' ? (pending ?? { subjects, key: operationKey() }) : null;
        if (intent) setPending(intent);
        const response = intent ? await api.startBatch(intent.subjects, intent.key, signal) : await api.batch(id.trim(), signal);
        setResult(response);
        setId(response.id);
        if (intent) { setValue(''); setPending(null); }
      } catch (failure) { if (!signal.aborted) { setError(failure); if (kind === 'create' && failure.status < 500) setPending(null); } }
    });
  }
  return <><PageTitle crumb="Администрирование" title="Пакетная подготовка" description="Только разрешённые тестовые записи. Подтверждение профиля остаётся личным." />
    <Notice>Сервер дополнительно проверяет роль, свежий тестовый MFA и согласия. Фотографии и шаблоны недоступны здесь.</Notice>
    <div className="split"><Panel title="Создать тестовый пакет" icon="layers">
      <label className="field">Идентификаторы тестовых профилей<textarea value={value} onChange={e => setValue(e.target.value)} disabled={Boolean(pending)}
        maxLength={19000} rows={4} placeholder="По одному UUID на строку" /></label>
      <ActionButton icon="plus" disabled={mutation.busy || !value.trim()} onClick={() => action('create')}>{pending ? 'Повторить тот же запрос' : 'Создать пакет'}</ActionButton>
    </Panel><Panel title="Состояние пакета" icon="clock">
      <label className="field">Идентификатор пакета<input value={id} onChange={e => setId(e.target.value)} maxLength={36} /></label>
      <ActionButton className="secondary" icon="refresh" disabled={mutation.busy || !id.trim()} onClick={() => action('view')}>Обновить состояние</ActionButton>
      {result && <dl className="counts"><div><dt>Запрошено</dt><dd>{result.requested}</dd></div>
        {Object.entries(result.states ?? {}).filter(([key]) => labels[key]).map(([key, count]) => <div key={key}><dt>{labels[key]}</dt><dd>{count}</dd></div>)}</dl>}
    </Panel></div>{error && <Notice kind="danger">{humanError(error)}</Notice>}</>;
}
