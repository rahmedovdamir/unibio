import { useState } from 'react';
import { ConsentCheck } from '../../components/ConsentCheck.jsx';
import { api } from '../../services/api.js';
import { Brand, ActionButton, ErrorNotice, Notice, Skeleton } from '../../components/index.js';
import { useLoad, useMutation } from '../../services/requestHooks.js';
import { eventTime, past } from '../../services/dates.js';

export function Login({ fixture, error: bootstrapError, refresh, loggedIn }) {
  const consent = useLoad(api.accountConsent);
  const [acceptedHash, setAcceptedHash] = useState(null);
  const accepted = Boolean(consent.data?.hash) && acceptedHash === consent.data.hash;
  const setAccepted = value => setAcceptedHash(value ? consent.data.hash : null);
  const [step, setStep] = useState(null);
  const [passwordVisible, setPasswordVisible] = useState(false);
  const [error, setError] = useState(null);
  const [resume, setResume] = useState(false);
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
          setStep(null);
          setAccepted(false);
          await loggedIn();
        } else if (response.status === 'CHALLENGE_REQUIRED' && response.challengeReference) {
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
        if (step?.challengeReference && ['TIMEOUT', 'INTEGRATION_UNAVAILABLE', 'NETWORK'].includes(failure.code)) setResume(true);
        if ([409, 410].includes(failure.status)) setStep(null);
      }
    });
  }

  function signIn(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const credentials = mock ? fixture.credentials : {
      login: form.elements.login.value.trim(), password: form.elements.password.value,
    };
    if (!mock) form.elements.password.value = '';
    setPasswordVisible(false);
    submit(signal => api.login({ ...credentials, consentAccepted: accepted,
      consentVersion: consent.data.version, consentHash: consent.data.hash }, signal));
  }

  function confirm(event) {
    event.preventDefault();
    const form = event.currentTarget;
    const code = mock ? fixture.mfa : form.elements.code.value;
    if (!mock) form.elements.code.value = '';
    submit(signal => api.mfa({ challengeReference: step.challengeReference, code }, signal));
  }

  return <main className="login-screen">
    <header className="login-top"><Brand /><span className="login-service">Студенческий кабинет</span></header>
    <div className="login-layout">
      <section className="login-form" aria-labelledby="login-title">
        <h1 id="login-title">{step?.status === 'REQUIRED_ACTION' ? 'Завершите настройку входа'
          : step ? 'Подтверждение входа' : 'Вход в UniBio'}</h1>
        <p className="lead">{step?.status === 'REQUIRED_ACTION' ? 'Выполните дополнительное действие на сайте МИРЭА, затем начните вход заново.'
          : step ? 'Введите код подтверждения МИРЭА.' : 'Используйте ваш университетский аккаунт.'}</p>
        {mock && <Notice>Демонстрационный режим с тестовым аккаунтом.</Notice>}
        <ErrorNotice error={bootstrapError || consent.error || error} />
        {bootstrapError && <ActionButton className="secondary" onClick={refresh}>Проверить подключение</ActionButton>}
        {step?.status === 'REQUIRED_ACTION' ? <ActionButton onClick={() => setStep(null)}>Вернуться ко входу</ActionButton> : step
          ? <form className="stack" onSubmit={confirm}>
            {!mock && <label className="auth-field">Код подтверждения<input name="code" inputMode="numeric" autoComplete="one-time-code" pattern="[0-9]{6}" maxLength={6} required autoFocus /></label>}
            {step.expiresAt && <p className="muted">Код можно подтвердить до {eventTime(step.expiresAt)} по Москве.</p>}
            {past(step.expiresAt) && <Notice kind="warning">Время истекло. Начните вход заново.</Notice>}
            <ActionButton type="submit" disabled={mutation.busy || past(step.expiresAt)}>
              {mutation.busy ? 'Проверяем…' : mock ? 'Подтвердить тестовый вход' : 'Подтвердить'}
            </ActionButton>
            {resume && <ActionButton className="secondary" disabled={mutation.busy} onClick={() =>
              submit(signal => api.resume(step.challengeReference, signal))}>Проверить завершение входа</ActionButton>}
            <ActionButton className="quiet" onClick={() => { mutation.cancel(); setStep(null); setResume(false); setError(null); }}>Вернуться ко входу</ActionButton>
          </form>
          : <form className="stack" onSubmit={signIn}>
            {consent.loading && <Skeleton rows={2} />}
            {consent.error && <ActionButton className="secondary" onClick={consent.refresh}>Обновить документ</ActionButton>}
            {consent.data && !available && <Notice kind="warning">Вход временно недоступен. Обратитесь к администратору сервиса.</Notice>}
            {available && <>
              {!mock && <><label className="auth-field">Университетская почта<input name="login" type="email" autoComplete="username" maxLength={200} placeholder="name@edu.mirea.ru" required /></label>
                <label className="auth-field">Пароль<span className="password-field"><input name="password" type={passwordVisible ? 'text' : 'password'} autoComplete="current-password" maxLength={1024} required />
                  <button type="button" className="password-toggle" aria-label={passwordVisible ? 'Скрыть пароль' : 'Показать пароль'} aria-pressed={passwordVisible}
                    onClick={() => setPasswordVisible(value => !value)}>{passwordVisible ? 'Скрыть' : 'Показать'}</button></span></label></>}
              <ConsentCheck document={consent.data} accepted={accepted} onChange={setAccepted} />
              <ActionButton type="submit" disabled={mutation.busy || !accepted || Boolean(bootstrapError)}>
                {mutation.busy ? 'Выполняем вход…' : mock ? 'Войти в тестовый кабинет' : 'Войти через МИРЭА'}
              </ActionButton>
            </>}
          </form>}
      </section>
      <aside className="login-visual"><div className="university-wordmark">Ваш университет.<br />Ваш кабинет.</div><p>Занятия и биометрический профиль<br />в вашем университетском кабинете.</p><span>UniBio / РТУ МИРЭА</span></aside>
    </div>
    <footer className="login-footer">UniBio · Студенческий сервис</footer>
  </main>;
}
