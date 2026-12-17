import { useState } from 'react';
import { ConsentCheck } from '../../components/ConsentCheck.jsx';
import { api } from '../../services/api.js';
import { useLoad, useMutation } from '../../services/requestHooks.js';
import { profileState } from '../biometrics/profileState.js';
import { ConsentPanel } from '../biometrics/ConsentPanel.jsx';
import { ActionButton, ConfirmDialog, Empty, ErrorNotice, Icon, Notice, PageTitle, Panel, Pill, Skeleton } from '../../components/index.js';

export function DataControls({ profile, refresh, logout }) {
  const account = useLoad(api.accountConsent);
  const [dialog, setDialog] = useState(null);
  const [error, setError] = useState(null);
  const [note, setNote] = useState('');
  const mutation = useMutation();
  const data = profile.data;
  const [label, tone] = profileState(data);

  function perform() {
    return mutation.run(async signal => {
      setError(null);
      try {
        if (dialog === 'account-revoke') {
          await api.revokeAccountConsent(signal);
          setDialog(null);
          await logout();
          return;
        } else if (dialog === 'revoke') {
          await api.revoke(data.consentId, signal);
          setNote('Согласие отозвано. Проверьте обновлённый статус профиля.');
        } else {
          await api.remove(signal);
          setNote('Сервер принял запрос на удаление. Проверяем состояние профиля.');
          try {
            const result = await api.profile(signal);
            if (['NOT_REGISTERED', 'DELETED'].includes(result.state) && !result.activeVersionId) {
              setNote('Сервер больше не показывает активный биометрический профиль.');
            }
          } catch { /* 202 сам по себе не подтверждает удаление. */ }
        }
        setDialog(null);
        refresh();
      } catch (failure) { if (!signal.aborted) { setError(failure); setDialog(null); } }
    });
  }

  return <>
    <PageTitle crumb="Настройки" title="Согласия и данные" description="Управляйте согласиями, биометрическим профилем и сеансом." />
    {note && <Notice>{note}</Notice>}
    <ErrorNotice error={error || profile.error} />
    <div className="split">
      <Panel title="Доступ к аккаунту" icon="lock" intro="Цель: вход в студенческий кабинет">
        {account.loading ? <Skeleton rows={2} /> : account.data && <ConsentCheck document={account.data} readOnly />}
        {account.error && <ErrorNotice error={account.error} />}
        <p className="muted">Отзыв согласия завершит все ваши локальные сессии UniBio. При следующем входе потребуется новое подтверждение.</p>
        <ActionButton className="danger-outline" onClick={() => setDialog('account-revoke')}>Отозвать согласие на данные аккаунта</ActionButton>
        <ActionButton className="secondary" icon="logout" onClick={logout}>Выйти из кабинета</ActionButton>
      </Panel>
      <ConsentPanel profile={data} refresh={refresh} control={data?.consentId
        ? <ActionButton className="danger-outline" onClick={() => setDialog('revoke')}>Отозвать согласие</ActionButton> : null} />
    </div>
    <Panel title="Удаление биометрического профиля" icon="shield">
      <Pill kind={tone}>{label}</Pill>
      <p className="muted">Удаление отключает проверку по текущему профилю. Оно не отзывает согласие на вход и не отменяет уже подтверждённые операции.</p>
      {data && !['NOT_REGISTERED', 'DELETED', 'REVOKED'].includes(data.state)
        ? <ActionButton className="danger-outline" onClick={() => setDialog('delete')}>Удалить профиль</ActionButton>
        : !profile.loading && <Empty icon="profile" title="Активного профиля нет" />}
      <button type="button" className="text-button" onClick={refresh}>Обновить состояние <Icon name="refresh" size={16} /></button>
    </Panel>
    {dialog && <ConfirmDialog title={dialog === 'account-revoke' ? 'Отозвать согласие на данные аккаунта?' : dialog === 'revoke' ? 'Отозвать согласие?' : 'Удалить профиль?'}
      text={dialog === 'account-revoke' ? 'Все локальные сеансы UniBio будут завершены. Для следующего входа потребуется снова принять согласие.' : dialog === 'revoke' ? 'Текущая проверка и незавершённые попытки перестанут действовать. Для новой регистрации понадобится новое согласие.'
        : 'Эталон и связанные незавершённые проверки станут недоступны. Для следующей отметки потребуется новая регистрация.'}
      label={dialog === 'account-revoke' ? 'Отозвать и выйти' : dialog === 'revoke' ? 'Подтвердить отзыв' : 'Подтвердить удаление'} onCancel={() => setDialog(null)}
      onConfirm={perform} busy={mutation.busy} />}
  </>;
}
