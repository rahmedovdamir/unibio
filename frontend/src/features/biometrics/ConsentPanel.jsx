import { useState } from 'react';
import { ConsentCheck } from '../../components/ConsentCheck.jsx';
import { api } from '../../services/api.js';
import { useLoad, useMutation } from '../../services/requestHooks.js';
import { ActionButton, ErrorNotice, Panel, Pill, Skeleton } from '../../components/index.js';

const consentStates = { VALID: 'Действует', EXPIRED: 'Срок истёк', OUTDATED: 'Нужна новая версия', REVOKED: 'Отозвано', NONE: 'Не оформлено' };

export function ConsentPanel({ profile, refresh, compact = false, onRevoke }) {
  const doc = useLoad(api.consentDoc);
  const [acceptedHash, setAcceptedHash] = useState(null);
  const accepted = Boolean(doc.data?.hash) && acceptedHash === doc.data.hash;
  const setAccepted = value => setAcceptedHash(value ? doc.data.hash : null);
  const [receipt, setReceipt] = useState(null);
  const [error, setError] = useState(null);
  const mutation = useMutation();
  const valid = profile?.consentState === 'VALID';
  const status = <Pill kind={valid ? 'positive' : 'neutral'}>{consentStates[profile?.consentState] || 'Проверяем'}</Pill>;
  const contents = <>
    {doc.loading && <Skeleton rows={2} />}
    {valid && doc.data && <ConsentCheck document={doc.data} biometric readOnly onRevoke={onRevoke} />}
    {receipt && valid && <p className="muted">Согласие подтверждено {new Intl.DateTimeFormat('ru-RU', { dateStyle: 'medium', timeZone: 'Europe/Moscow' }).format(new Date(receipt.grantedAt))}.
      Срок: до {new Intl.DateTimeFormat('ru-RU', { dateStyle: 'medium', timeZone: 'Europe/Moscow' }).format(new Date(receipt.expiresAt))}.</p>}
    <ErrorNotice error={error || doc.error} />
    {doc.error && <ActionButton className="secondary" onClick={doc.refresh}>Обновить документ</ActionButton>}
    {!valid && doc.data?.source === profile?.source && profile && <div className="stack">
      <ConsentCheck document={doc.data} accepted={accepted} onChange={setAccepted} biometric />
      {(!compact || accepted) && <ActionButton icon="check" disabled={!accepted || mutation.busy} onClick={() => mutation.run(async signal => {
        setError(null);
        try {
          const value = await api.consent(doc.data, signal);
          if (value.source !== profile.source) { setError('DEPENDENCY_UNAVAILABLE'); return; }
          setReceipt(value);
          setAccepted(false);
          refresh();
        } catch (failure) { if (!signal.aborted) setError(failure); }
      })}>{mutation.busy ? 'Сохраняем…' : 'Принять согласие'}</ActionButton>}
    </div>}
  </>;
  if (compact) return <div className="consent-row">{contents}{status}</div>;
  return <Panel title="Согласие на биометрическую проверку" icon="file" intro="Цель: подтверждение личности для отметки">
    {status}
    {contents}
  </Panel>;
}
