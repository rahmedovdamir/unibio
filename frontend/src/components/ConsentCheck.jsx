import { useEffect, useId, useRef, useState } from 'react';
import { ActionButton } from './Actions.jsx';

export function ConsentCheck({ document, accepted, onChange, biometric = false, readOnly = false, onRevoke, disabled = false }) {
  const [open, setOpen] = useState(false);
  const dialog = useRef(null);
  const trigger = useRef(null);
  const id = useId();
  const title = biometric ? 'Согласие на обработку биометрических данных' : 'Согласие на обработку данных аккаунта';
  useEffect(() => {
    if (!open) return;
    const box = dialog.current;
    const opener = trigger.current;
    box.showModal();
    const overflow = window.document.body.style.overflow;
    window.document.body.style.overflow = 'hidden';
    return () => {
      box.close();
      window.document.body.style.overflow = overflow;
      opener?.focus();
    };
  }, [open]);
  return <>
    <div className="check-label consent-check">
      {(!readOnly || onRevoke) && <input id={id} type="checkbox" disabled={disabled} aria-label={title} checked={readOnly || accepted}
        onChange={readOnly ? onRevoke : event => onChange(event.target.checked)} />}
      <div><button ref={trigger} type="button" className="document-link" onClick={() => setOpen(true)}>{readOnly ? title : 'Даю ' + title.toLowerCase()}</button></div>
    </div>
    {open && <dialog ref={dialog} className="consent-dialog" aria-labelledby={id + '-title'}
      onCancel={event => { event.preventDefault(); setOpen(false); }}>
      <header><h2 id={id + '-title'}>{title}</h2><ActionButton className="quiet" aria-label="Закрыть документ" onClick={() => setOpen(false)}>Закрыть</ActionButton></header>
      <div className="consent-document" tabIndex={0}><p>{document.text}</p></div>
      <footer><small>Версия {document.version}</small><ActionButton onClick={() => setOpen(false)}>Понятно</ActionButton></footer>
    </dialog>}
  </>;
}
