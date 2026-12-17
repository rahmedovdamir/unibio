import { useCallback, useState } from 'react';
import { api, isId } from '../services/api.js';
import { useLoad } from '../services/requestHooks.js';
import { Empty, ErrorNotice, Icon, ScannerArt, PageTitle, Panel, RouteLink } from '../components/index.js';
import { CabinetLayout } from '../layouts/CabinetLayout.jsx';
import { Dashboard } from './DashboardPage.jsx';
import { Agenda } from '../features/schedule/Agenda.jsx';
import { Biometric } from '../features/biometrics/Biometric.jsx';
import { Scan } from '../features/attendance/Scan.jsx';
import { AttemptStatus } from '../features/attendance/AttemptStatus.jsx';
import { Camera } from '../features/camera/Camera.jsx';
import { DataControls } from '../features/privacy/DataControls.jsx';
import { BatchManager } from '../features/batch/BatchManager.jsx';

function MockCabinetRoutes({ user, path, go, logout, error, fixture, batchBuild }) {
  const profile = useLoad(api.profile);
  const [recent, setRecent] = useState(null);
  const remember = useCallback(id => { if (isId(id)) setRecent(id); }, []);
  const admin = batchBuild && user.roles?.includes('ADMIN');
  const id = path.startsWith('/attempts/') ? path.substring('/attempts/'.length) : null;
  const pendingParts = /^\/profile\/(enrollments|renewals)\/([a-f0-9-]+)$/i.exec(path);
  const restore = pendingParts && isId(pendingParts[2]) ? { kind: pendingParts[1], id: pendingParts[2] } : null;
  const name = user.displayName === 'Mock Student' ? 'Тестовый студент' : (user.displayName || 'Студент');

  const current = restore ? '/profile' : id && isId(id) ? '/scan' : path;
  return <CabinetLayout name={name} user={user} admin={admin} current={current} path={path} go={go} logout={logout}>
        {error && <ErrorNotice error={error} />}
        {path === '/' ? <Dashboard name={name} go={go} profile={profile} recent={recent} />
          : path === '/schedule' ? <Agenda />
          : path === '/profile' || restore ? <Biometric profile={profile} refresh={profile.refresh} fixture={fixture} go={go} restore={restore} />
          : path === '/data' ? <DataControls profile={profile} refresh={profile.refresh} logout={logout} />
          : path === '/scan' ? <Scan profile={profile} fixture={fixture} go={go} recent={recent} remember={remember} />
          : id && isId(id) ? <AttemptStatus id={id} go={go} />
          : path === '/batch' && admin ? <BatchManager />
          : <><PageTitle title="Раздел не найден" /><Panel><Empty title="Страница недоступна" action={<RouteLink className="button" to="/" go={go}>На главную</RouteLink>} /></Panel></>}
  </CabinetLayout>;
}

export function CabinetRoutes(props) {
  return props.user.source === 'PULSE' ? <PulseCabinet {...props} /> : <MockCabinetRoutes {...props} />;
}

function PulseCabinet({ user, path, go, logout, error }) {
  const profile = useLoad(useCallback(signal => path.startsWith('/profile') || path === '/data' ? api.profile(signal) : Promise.resolve(null), [path]));
  const match = /^\/profile\/(enrollments|renewals)\/([a-f0-9-]+)$/i.exec(path);
  const restore = match && isId(match[2]) ? { kind: match[1], id: match[2] } : null;
  const services = [
    ['/schedule', 'calendar', 'Расписание', 'Занятия на день и неделю'],
    ['/profile', 'profile', 'Биометрия', 'Регистрация и проверка профиля'],
    ['/data', 'shield', 'Мои данные', 'Согласия и управление данными'],
  ];
  return <CabinetLayout name={user.displayName || 'Аккаунт МИРЭА'} user={user} current={restore ? '/profile' : path} path={path} go={go} logout={logout}>
    <ErrorNotice error={error} />
    {path === '/scan' && <PageTitle title="Отметиться на занятии" />}
    {path === '/schedule' ? <Agenda /> : path === '/profile' || restore ? <Biometric profile={profile} refresh={profile.refresh} fixture={null} go={go} restore={restore} /> : path === '/data' ? <DataControls profile={profile} refresh={profile.refresh} logout={logout} /> : path === '/scan' ? <ReadOnlyScanner />
      : <>
        <PageTitle title="Личный кабинет" description={user.displayName || 'Аккаунт МИРЭА'} />
        <section className="hero">
          <div className="hero-content"><h2>Отметка по QR</h2>
            <p>Проверьте QR-код занятия с помощью камеры. На стенде посещаемость не записывается.</p>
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

function ReadOnlyScanner() {
  const [read, setRead] = useState(false);
  return <Panel title="Сканер QR-кода">
    <p className="muted">На локальном стенде запись посещаемости отключена. Можно проверить чтение QR камерой.</p>
    {read ? <p role="status">QR-код прочитан.</p> : <Camera scanner onCode={() => setRead(true)} />}
  </Panel>;
}
