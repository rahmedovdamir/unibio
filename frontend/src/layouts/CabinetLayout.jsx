import { useState } from 'react';
import { ActionButton, Brand, Icon, PageTitle, Panel, RouteLink } from '../components/index.js';
import { eventTime } from '../services/dates.js';

const roles = { STUDENT: 'Студент', SUPPORT: 'Поддержка', ADMIN: 'Администратор', SECURITY_AUDITOR: 'Аудитор' };

const baseNav = [
  ['/', 'home', 'Главная'], ['/schedule', 'calendar', 'Расписание'],
  ['/scan', 'scan', 'Отметиться'], ['/profile', 'profile', 'Биометрия'], ['/data', 'shield', 'Данные'],
];

function Avatar({ name, photoUrl }) {
  const [failed, setFailed] = useState(false);
  if (!failed && photoUrl === '/api/v1/biometrics/me/photo') {
    return <img className="avatar" src={photoUrl} alt="" onError={() => setFailed(true)} />;
  }
  return <span className="avatar" aria-hidden="true">{name.trim().split(/\s+/).slice(0, 2).map(part => part[0]).join('').toUpperCase()}</span>;
}

export function CabinetLayout({ name, admin, user, current, path, go, logout, children }) {
  const nav = admin ? [...baseNav, ['/batch', 'layers', 'Пакеты']] : baseNav;
  const pulse = user.source === 'PULSE';
  const account = path === '/account';
  function navLink([href, icon, title]) {
    const selected = current === href;
    return <RouteLink key={href} to={href} go={go} className={'nav-link ' + (selected ? 'selected' : '')}
      aria-current={selected ? 'page' : undefined}><Icon name={icon} /><span>{title}</span></RouteLink>;
  }

  return <div className="shell">
    <a className="skip-link" href="#content">К содержимому</a>
    <header className="app-top">
      <RouteLink to="/" go={go} className="header-brand"><Brand compact /></RouteLink>
      <nav className="side-nav" aria-label="Основная навигация">{nav.map(navLink)}</nav>
      <RouteLink to="/account" go={go} className="account-link" aria-current={account ? 'page' : undefined}>
        <Avatar name={name} photoUrl={user.photoUrl} />Профиль
      </RouteLink>
      <ActionButton className="quiet icon-button" icon="logout" onClick={logout} aria-label="Выйти из кабинета" />
    </header>
    <main id="content" className="content" key={path}>
      {account ? <>
        <PageTitle title="Профиль" />
        <Panel className="account">
          <div className="row"><Avatar name={name} photoUrl={user.photoUrl} /><div><h2>{name}</h2>
            <p className="muted">{pulse ? 'РТУ МИРЭА · Pulse' : 'Демонстрационный аккаунт'}</p></div></div>
          <dl className="counts">
            <div><dt>Роль</dt><dd>{user.roles?.map(role => roles[role] || role).join(', ')}</dd></div>
            {user.status && <div><dt>Статус</dt><dd>{user.status === 'ACTIVE' ? 'Активен' : 'Отключён'}</dd></div>}
            {user.createdAt && <div><dt>Дата регистрации</dt><dd>{new Date(user.createdAt).toLocaleDateString('ru-RU')}</dd></div>}
            <div><dt>Сеанс до</dt><dd>{eventTime(user.expiresAt)} МСК</dd></div>
          </dl>
          <div className="row"><RouteLink className="button secondary" to="/data" go={go}>Согласия и данные</RouteLink>
            <ActionButton className="quiet" icon="logout" onClick={logout}>Выйти</ActionButton></div>
        </Panel>
      </> : children}
      <footer className="site-note"><span>UniBio</span><span>{pulse ? 'РТУ МИРЭА' : 'Демонстрационный режим'}</span></footer>
    </main>
    <nav className="bottom-nav" aria-label="Навигация на телефоне">{nav.map(navLink)}</nav>
  </div>;
}
