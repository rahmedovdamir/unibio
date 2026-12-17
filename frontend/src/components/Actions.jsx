import { Icon } from './Icon.jsx';

export function ActionButton({ icon, children, className = '', ...props }) {
  return <button type="button" className={'button ' + className} {...props}>{icon && <Icon name={icon} size={19} />}{children}</button>;
}
export function RouteLink({ to, go, children, ...props }) {
  return <a href={to} {...props} onClick={event => {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    go(to);
  }}>{children}</a>;
}
