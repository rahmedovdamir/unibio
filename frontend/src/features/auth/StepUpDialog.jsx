import { useEffect, useRef, useState } from 'react';
import { ActionButton, Icon, Notice } from '../../components/index.js';
import { api } from '../../services/api.js';
import { useMutation } from '../../services/requestHooks.js';
import { CodeInput } from './CodeInput.jsx';

export function StepUpDialog({ onCancel, onVerified }) {
  const box = useRef(null);
  const input = useRef(null);
  const [reference, setReference] = useState(null);
  const [digits, setDigits] = useState('');
  const [error, setError] = useState('');
  const { busy, run, cancel } = useMutation();

  useEffect(() => {
    const dialog = box.current;
    dialog.showModal();
    return () => dialog.close();
  }, []);

  function close() {
    cancel();
    onCancel();
  }

  function submit(body) {
    setError('');
    run(async signal => {
      try {
        const result = await (reference ? api.verifyStepUp : api.stepUp)(body, signal);
        if (signal.aborted) return;
        if (reference && result.status === 'VERIFIED') {
          onVerified();
          return;
        }
        setDigits('');
        if (result.status === 'CHALLENGE_REQUIRED' && result.challengeReference) {
          setReference(result.challengeReference);
          if (reference) {
            setError('Неверный код. Введите его ещё раз.');
            input.current?.focus();
          }
          return;
        }
        setReference(null);
        setError(reference ? 'Подтвердите вход в тот же аккаунт МИРЭА.' : 'Не удалось получить код. Проверьте почту и пароль.');
      } catch {
        if (signal.aborted) return;
        setReference(null);
        setDigits('');
        setError('Не удалось завершить проверку. Запросите код ещё раз.');
      }
    });
  }

  return <dialog ref={box} aria-labelledby="step-title" onCancel={close}>
    <form className="dialog-content step-up" onSubmit={event => {
      event.preventDefault();
      if (busy || reference) return;
      const fields = event.currentTarget.elements;
      submit({ login: fields.login.value.trim(), password: fields.password.value });
    }}>
      <span className="icon-tile"><Icon name="shield" /></span>
      <h2 id="step-title">{reference ? 'Введите код МИРЭА' : 'Подтвердите личность'}</h2>
      {reference ? <>
        <p>Введите шесть цифр. После проверки обновление профиля продолжится автоматически.</p>
        <CodeInput inputRef={input} busy={busy} invalid={Boolean(error)} value={digits} onChange={value => {
          setDigits(value);
          setError('');
          if (value.length === 6) submit({ challengeReference: reference, code: value });
        }} />
      </> : <>
        <p>Для замены биометрического эталона подтвердите текущий аккаунт МИРЭА. Сеанс останется открытым.</p>
        <label className="auth-field">Университетская почта
          <input type="email" name="login" autoComplete="username" required maxLength={200} readOnly={busy} />
        </label>
        <label className="auth-field">Пароль
          <input type="password" name="password" autoComplete="current-password" required maxLength={1024} readOnly={busy} />
        </label>
      </>}
      {error && <div id="code-error"><Notice kind="danger">{error}</Notice></div>}
      <div className="row dialog-actions">
        <ActionButton className="secondary" onClick={close}>Отмена</ActionButton>
        {busy ? <span role="status"><span className="spinner" /> Проверяем…</span>
          : !reference && <ActionButton type="submit">Получить код</ActionButton>}
      </div>
    </form>
  </dialog>;
}
