import { useRef, useState } from 'react';
import { ConsentCheck } from '../../components/ConsentCheck.jsx';
import { api } from '../../services/api.js';
import { Brand, ActionButton, ErrorNotice, Notice, Skeleton } from '../../components/index.js';
import { useLoad, useMutation } from '../../services/requestHooks.js';
import { eventTime, past } from '../../services/dates.js';

function CodeInput({ value, onChange, busy, inputRef, invalid }) {
  const [cursor, setCursor] = useState(0);
  return <label className="code-field">
    <span className="sr-only">Код подтверждения из шести цифр</span>
    <input ref={inputRef} name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}"
      value={value} aria-invalid={invalid} aria-describedby={invalid ? 'code-error' : undefined} required autoFocus readOnly={busy}
      onSelect={event => setCursor(event.target.selectionStart)}
      onChange={event => {
        const digits = event.target.value.replace(/[^0-9]/g, '');
        if (digits.length > 6) return;
        setCursor(digits.length);
        onChange(digits);
      }} />
    {Array.from({ length: 6 }, (_, index) =>
      <span key={index} aria-hidden="true" className={index === Math.min(cursor, value.length, 5) ? 'current' : ''}>
        {value[index]}
      </span>)}
  </label>;
}

const uncertain = ['TIMEOUT', 'INTEGRATION_UNAVAILABLE', 'NETWORK'];

export function Login({ fixture, error: bootstrapError, refresh, loggedIn }) {
  const consent = useLoad(api.accountConsent);
  const [acceptedHash, setAcceptedHash] = useState(null);
  const accepted = Boolean(consent.data?.hash) && acceptedHash === consent.data.hash;
  const setAccepted = value => setAcceptedHash(value ? consent.data.hash : null);
  const [step, setStep] = useState(null);
  const [passwordVisible, setPasswordVisible] = useState(false);
  const [error, setError] = useState(null);
  const [resume, setResume] = useState(false);
  const [digits, setDigits] = useState('');
  const codeInput = useRef(null);
  const mutation = useMutation();
  const mock = consent.data?.source === 'MOCK' && Boolean(fixture);
  const available = mock || consent.data?.source === 'PULSE';

  function submit(action) {
    setError(null);
    return mutation.run(async signal => {
      try {
        const response = await action(signal);
        if (signal.aborted) return;
        if (response.status === 'AUTHENTICATED') {
          setAccepted(false);
          await loggedIn();
        } else if (response.status === 'CHALLENGE_REQUIRED' && response.challengeReference) {
          if (step) {
            setError('MFA_REQUESTED_AGAIN');
            codeInput.current?.focus();
          }
          setStep(response);
          setResume(false);
        } else if (response.status === 'REQUIRED_ACTION') {
          setStep({ status: 'REQUIRED_ACTION' });
        } else {
          setStep(null);
          setError('EXTERNAL_AUTH_FAILED');
        }
      } catch (failure) {
        if (signal.aborted) return;
        setError(failure);
        if (step?.challengeReference && uncertain.includes(failure.code)) setResume(true);
        if ([409, 410].includes(failure.status)) setStep(null);
      } finally {
        if (!signal.aborted) setDigits('');
      }
    });
  }

  function signIn(event) {
    event.preventDefault();
    if (mutation.busy || !accepted) return;
    const form = event.currentTarget;
    const credentials = mock ? fixture.credentials : {
      login: form.elements.login.value.trim(), password: form.elements.password.value,
    };
    setPasswordVisible(false);
    submit(signal => api.login({ ...credentials, consentAccepted: accepted,
      consentVersion: consent.data.version, consentHash: consent.data.hash }, signal));
  }

  function changeCode(value) {
    setDigits(value);
    if (error === 'MFA_REQUESTED_AGAIN') setError(null);
    if (value.length === 6) confirm(value);
  }

  function confirm(code) {
    if (mutation.busy || past(step.expiresAt)) return;
    submit(async signal => {
      try {
        return await api.mfa({ challengeReference: step.challengeReference, code }, signal);
      } catch (failure) {
        if (signal.aborted || !uncertain.includes(failure.code)) throw failure;
        // Проверяем результат входа без повторной отправки одноразового кода.
        if ((await api.session(signal)).authenticated) return { status: 'AUTHENTICATED' };
        return api.resume(step.challengeReference, signal);
      }
    });
  }

  const invalidCode = error === 'MFA_REQUESTED_AGAIN';
  return <main className="login-screen">
    <div className="login-layout">
      <Brand />
      <section className="login-form" aria-labelledby="login-title">
        <h1 id="login-title">{step?.status === 'REQUIRED_ACTION' ? 'Завершите настройку входа'
          : step ? 'Подтверждение входа' : 'Вход в UniBio'}</h1>
        <p className="lead">{step?.status === 'REQUIRED_ACTION' ? 'Выполните дополнительное действие на сайте МИРЭА, затем начните вход заново.'
          : step ? 'Введите шестизначный код МИРЭА.' : 'Используйте ваш университетский аккаунт.'}</p>
        {mock && <Notice>Демонстрационный режим с тестовым аккаунтом.</Notice>}
        <ErrorNotice error={bootstrapError || consent.error || (!invalidCode && error)} />
        {bootstrapError && <ActionButton className="secondary" onClick={refresh}>Проверить подключение</ActionButton>}
        {step?.status === 'REQUIRED_ACTION' ? <ActionButton onClick={() => setStep(null)}>Вернуться ко входу</ActionButton> : step
          ? <form className="stack" aria-busy={mutation.busy} onSubmit={event => { event.preventDefault(); if (mock) confirm(fixture.mfa); }}>
            {!mock && <CodeInput value={digits} onChange={changeCode} busy={mutation.busy} inputRef={codeInput} invalid={invalidCode} />}
            {invalidCode && <div id="code-error"><ErrorNotice error={error} /></div>}
            {step.expiresAt && <p className="muted">Код можно подтвердить до {eventTime(step.expiresAt)} по Москве.</p>}
            {past(step.expiresAt) && <Notice kind="warning">Время истекло. Начните вход заново.</Notice>}
            {(mock || mutation.busy) && <ActionButton type="submit" disabled={mutation.busy || past(step.expiresAt)}>
              {mutation.busy ? 'Проверяем…' : 'Подтвердить тестовый вход'}
            </ActionButton>}
            {resume && <ActionButton className="secondary" disabled={mutation.busy} onClick={() =>
              submit(signal => api.resume(step.challengeReference, signal))}>Проверить завершение входа</ActionButton>}
            <ActionButton className="quiet" onClick={() => { mutation.cancel(); setDigits(''); setStep(null); setResume(false); setError(null); }}>Вернуться ко входу</ActionButton>
          </form>
          : <form className="stack" aria-busy={mutation.busy} onSubmit={signIn}>
            {consent.loading && <Skeleton rows={2} />}
            {consent.error && <ActionButton className="secondary" onClick={consent.refresh}>Обновить документ</ActionButton>}
            {consent.data && !available && <Notice kind="warning">Вход временно недоступен. Обратитесь к администратору сервиса.</Notice>}
            {available && <>
              {!mock && <><label className="auth-field">Университетская почта<input name="login" readOnly={mutation.busy} type="email" autoComplete="username" maxLength={200} placeholder="name@edu.mirea.ru" required /></label>
                <label className="auth-field">Пароль<span className="password-field"><input name="password" readOnly={mutation.busy} type={passwordVisible ? 'text' : 'password'} autoComplete="current-password" maxLength={1024} required />
                  <button type="button" disabled={mutation.busy} className="password-toggle" aria-label={passwordVisible ? 'Скрыть пароль' : 'Показать пароль'} aria-pressed={passwordVisible}
                    onClick={() => setPasswordVisible(value => !value)}>{passwordVisible ? 'Скрыть' : 'Показать'}</button></span></label></>}
              <ConsentCheck disabled={mutation.busy} document={consent.data} accepted={accepted} onChange={setAccepted} />
              <ActionButton type="submit" disabled={mutation.busy || !accepted || Boolean(bootstrapError)}>
                {mutation.busy ? 'Выполняем вход…' : mock ? 'Войти в тестовый кабинет' : 'Войти через МИРЭА'}
              </ActionButton>
            </>}
          </form>}
      </section>
    </div>
  </main>;
}
