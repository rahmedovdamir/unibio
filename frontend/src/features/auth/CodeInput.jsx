import { useState } from 'react';

export function CodeInput({ value, onChange, busy, inputRef, invalid }) {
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
