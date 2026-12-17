import { useCallback, useEffect, useState } from 'react';
import { api, isId } from '../services/api.js';
import { useLoad } from '../services/requestHooks.js';
import { ErrorNotice, Icon, ScannerArt, PageTitle, Panel, RouteLink } from '../components/index.js';
import { CabinetLayout } from '../layouts/CabinetLayout.jsx';
import { scheduleCache } from '../features/schedule/cache.js';
import { Agenda } from '../features/schedule/Agenda.jsx';
import { Biometric } from '../features/biometrics/Biometric.jsx';
import { Scan } from '../features/attendance/Scan.jsx';
import { AttemptStatus } from '../features/attendance/AttemptStatus.jsx';
import { DataControls } from '../features/privacy/DataControls.jsx';

export function CabinetRoutes({ user, path, go, logout, error }) {
  const [schedule] = useState(scheduleCache);
  useEffect(() => schedule.close, [schedule]);
  const profile = useLoad(useCallback(signal => path.startsWith('/profile') || path === '/data' || path === '/scan' ? api.profile(signal) : Promise.resolve(null), [path]));
  const match = /^\/profile\/(enrollments|renewals)\/([a-f0-9-]+)$/i.exec(path);
  const restore = match && isId(match[2]) ? { kind: match[1], id: match[2] } : null;
  const [recent, remember] = useState(null);
  const attempt = path.startsWith('/attempts/') ? path.slice(10) : null;
  const services = [
    ['/schedule', 'calendar', 'Расписание', 'Занятия на день и неделю'],
    ['/profile', 'profile', 'Биометрия', 'Регистрация и проверка профиля'],
    ['/data', 'shield', 'Мои данные', 'Согласия и управление данными'],
  ];
  return <CabinetLayout name={user.displayName || 'Аккаунт МИРЭА'} user={user} current={isId(attempt) ? '/scan' : restore ? '/profile' : path} path={path} go={go} logout={logout}>
    <ErrorNotice error={error} />
    {isId(attempt) ? <AttemptStatus key={attempt} id={attempt} go={go} /> : path === '/schedule' ? <Agenda cache={schedule} /> : path === '/profile' || restore ? <Biometric profile={profile} refresh={profile.refresh} go={go} restore={restore} /> : path === '/data' ? <DataControls profile={profile} refresh={profile.refresh} logout={logout} /> : path === '/scan' ? <Scan profile={profile} go={go} recent={recent} remember={remember} />
      : <>
        <PageTitle title="Личный кабинет" description={user.displayName || 'Аккаунт МИРЭА'} />
        <section className="hero">
          <div className="hero-content"><h2>Отметка по QR</h2>
            <p>Отсканируйте код занятия и подтвердите личность, чтобы отправить отметку в Пульс.</p>
            <RouteLink className="button" to="/scan" go={go}><Icon name="scan" />Сканировать QR</RouteLink>
          </div>
          <ScannerArt />
        </section>
        <div className="service-links">{services.map(([href, icon, title, text]) =>
          <RouteLink key={href} to={href} go={go}>
            <Icon name={icon} size={32} /><Icon name="arrow" /><h2>{title}</h2><p>{text}</p>
          </RouteLink>)}</div>
      </>}
  </CabinetLayout>;
}
