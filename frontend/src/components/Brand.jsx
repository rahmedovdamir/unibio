export function Brand({ compact = false }) {
  return <span className="brand"><img src="/assets/unibio-mark.svg" width="38" height="38" alt="" /><span><b>UniBio</b>
    {!compact && <small>Студенческий кабинет</small>}</span></span>;
}
