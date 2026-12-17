import { useEffect, useState } from 'react';
import { ActionButton, Brand, Icon, PageTitle, Panel, RouteLink } from '../components/index.js';
import { cachedPhoto, savePhoto } from '../services/accountCache.js';
import { eventTime } from '../services/dates.js';

const roles = { STUDENT: 'Студент', SUPPORT: 'Поддержка', ADMIN: 'Администратор', SECURITY_AUDITOR: 'Аудитор' };

const nav = [
  ['/', 'home', 'Главная'], ['/schedule', 'calendar', 'Расписание'],
  ['/scan', 'scan', 'Отметиться'], ['/profile', 'profile', 'Биометрия'], ['/data', 'shield', 'Данные'],
];

function useAvatar({ photoUrl: url, userId, expiresAt, source }) {
  const [photo, setPhoto] = useState(null);
  useEffect(() => {
    if (url !== '/api/v1/biometrics/me/photo') return;
    const controller = new AbortController();
    let objectUrl, timer;
    async function load(attempt) {
      try {
        const session = { userId, expiresAt, source };
        const cached = attempt === 0 && cachedPhoto(session);
        let blob = cached;
        if (!blob) {
          const response = await fetch(url, { signal: controller.signal, cache: 'no-store', redirect: 'error' });
          if (response.status === 401 || response.status === 403) return;
          if (!response.ok) throw new Error('Photo unavailable');
          blob = await response.blob();
        }
        if (controller.signal.aborted) return;
        objectUrl = URL.createObjectURL(blob);
        const image = new window.Image();
        image.src = objectUrl;
        await image.decode();
        if (controller.signal.aborted) return;
        setPhoto(objectUrl);
        if (!cached) savePhoto(session, blob, controller.signal);
      } catch {
        if (controller.signal.aborted) return;
        if (objectUrl) URL.revokeObjectURL(objectUrl);
        if (attempt < 3) timer = setTimeout(() => load(attempt + 1), 1500 * 3 ** attempt);
      }
    }
    load(0);
    return () => {
      controller.abort();
      clearTimeout(timer);
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [url, userId, expiresAt, source]);
  return url ? photo : null;
}

function Avatar({ name, photoUrl }) {
  if (photoUrl) return <img className="avatar" src={photoUrl} alt="" />;
  return <span className="avatar" aria-hidden="true">{name.trim().split(/\s+/).slice(0, 2).map(part => part[0]).join('').toUpperCase()}</span>;
}

export function CabinetLayout({ name, user, current, path, go, logout, children }) {
  const photoUrl = useAvatar(user);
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
        <Avatar name={name} photoUrl={photoUrl} />Профиль
      </RouteLink>
      <ActionButton className="quiet icon-button" icon="logout" onClick={logout} aria-label="Выйти из кабинета" />
    </header>
    <main id="content" className="content" key={path}>
      {account ? <>
        <PageTitle title="Профиль" />
        <Panel className="account">
          <div className="row"><Avatar name={name} photoUrl={photoUrl} /><div><h2>{name}</h2>
            <p className="muted">РТУ МИРЭА · Pulse</p></div></div>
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
      <footer className="site-note"><span>UniBio</span><span>РТУ МИРЭА</span></footer>
    </main>
    <nav className="bottom-nav" aria-label="Навигация на телефоне">{nav.map(navLink)}</nav>
  </div>;
}
