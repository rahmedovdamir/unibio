import { useEffect, useRef } from 'react';
import { Icon } from './Icon.jsx';
import { ActionButton } from './Actions.jsx';

export function ConfirmDialog({ title, text, label, onCancel, onConfirm, busy }) {
  const box = useRef(null);
  const closeRef = useRef(onCancel);
  useEffect(() => { closeRef.current = onCancel; }, [onCancel]);
  useEffect(() => {
    const trigger = document.activeElement;
    const dialog = box.current;
    dialog.showModal();
    return () => {
      if (dialog.open) dialog.close();
      if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus();
    };
  }, []);
  return <dialog ref={box} aria-labelledby="modal-title" aria-describedby="modal-description"
    onCancel={event => { event.preventDefault(); if (!busy) closeRef.current(); }}>
    <div className="dialog-content"><span className="icon-tile"><Icon name="shield" /></span>
      <h2 id="modal-title">{title}</h2><p id="modal-description">{text}</p>
      <div className="row dialog-actions"><ActionButton autoFocus className="secondary" disabled={busy} onClick={onCancel}>Отмена</ActionButton>
        <ActionButton className="danger-button" disabled={busy} onClick={onConfirm}>{busy ? 'Выполняем…' : label}</ActionButton></div>
    </div>
  </dialog>;
}
