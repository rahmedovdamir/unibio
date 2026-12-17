import { ActionButton, Brand, Icon, RouteLink } from '../components/index.js';

const baseNav = [
  ['/', 'home', 'Главная'], ['/schedule', 'calendar', 'Расписание'],
  ['/scan', 'scan', 'Отметиться'], ['/profile', 'profile', 'Биометрия'], ['/data', 'shield', 'Данные'],
];

export function CabinetLayout({ name, admin, source, current, path, go, logout, children }) {
  const nav = admin ? [...baseNav, ['/batch', 'layers', 'Пакеты']] : baseNav;
  function sidebarLink([href, icon, title]) {
    const selected = current === href;
    return <RouteLink key={href} to={href} go={go} className={'nav-link ' + (selected ? 'selected' : '')}
      aria-current={selected ? 'page' : undefined}><Icon name={icon} /><span>{title}</span></RouteLink>;
  }

  return <div className="shell">
    <a className="skip-link" href="#content">К содержимому</a>
    <aside className="sidebar"><RouteLink to="/" go={go} className="header-brand"><Brand /></RouteLink>
      <nav className="side-nav" aria-label="Основная навигация">{nav.map(sidebarLink)}</nav>
      
    </aside>
    <div className="shell-body">
      <header className="app-top"><div className="mobile-brand"><RouteLink to="/" go={go}><Brand compact /></RouteLink></div>
        <span className="cabinet-caption">{source === 'PULSE' ? 'Аккаунт МИРЭА' : 'Демонстрационный кабинет'}</span>
        <div className="account-menu"><span className="avatar" aria-hidden="true"><Icon name="profile" size={18} /></span>
          <div><b>{name}</b><small>{admin ? 'Оператор стенда' : source === 'PULSE' ? 'Pulse' : 'Учебный аккаунт'}</small></div>
          <ActionButton className="quiet exit-button" icon="logout" onClick={logout} aria-label="Выйти из кабинета"><span>Выйти</span></ActionButton>
        </div>
      </header>
      <main id="content" className="content" key={path}>
        {children}
        <footer className="site-note"><span>UniBio</span><span>{source === 'PULSE' ? 'РТУ МИРЭА' : 'Демонстрационный режим'}</span></footer>
      </main>
    </div>
    <nav className="bottom-nav" aria-label="Навигация на телефоне">{nav.map(sidebarLink)}</nav>
  </div>;
}
