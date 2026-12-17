import { humanError } from '../services/errors.js';
import { Icon } from './Icon.jsx';

export function Pill({ kind = 'neutral', children }) {
  return <span className={'pill pill--' + kind}><span aria-hidden="true" />{children}</span>;
}
export function PageTitle({ crumb, title, description, after }) {
  return <header className="page-title"><div>{crumb && <p className="breadcrumb">{crumb}</p>}
    <h1 tabIndex={-1}>{title}</h1>{description && <p className="lead">{description}</p>}</div>{after}</header>;
}
export function Panel({ title, icon, intro, children, className = '' }) {
  return <section className={'panel ' + className}>{title && <div className="panel-title">
    {icon && <span className="icon-tile"><Icon name={icon} /></span>}
    <div><h2>{title}</h2>{intro && <p>{intro}</p>}</div></div>}{children}</section>;
}
export function Notice({ kind = 'info', children, title }) {
  return <div className={'notice notice--' + kind} role={kind === 'danger' ? 'alert' : 'status'}>
    <Icon name={kind === 'positive' ? 'check' : 'info'} /><div>{title && <strong>{title}</strong>}{children}</div>
  </div>;
}
export function ErrorNotice({ error }) {
  return error ? <Notice kind="danger">{humanError(error)}</Notice> : null;
}
export function Empty({ icon = 'calendar', title, text, action }) {
  return <div className="empty"><span className="icon-tile"><Icon name={icon} /></span><strong>{title}</strong>
    {text && <p>{text}</p>}{action}</div>;
}
export function Skeleton({ rows = 3 }) {
  return <div className="loading" role="status" aria-label="Загружаем данные">
    <span className="sr-only">Загружаем данные</span>
    {Array.from({ length: rows }, (_, i) => <div className="shimmer" key={i} />)}
  </div>;
}
