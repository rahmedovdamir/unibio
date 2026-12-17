import { useCallback, useState } from 'react';
import { api, isId } from '../services/api.js';
import { useLoad } from '../services/requestHooks.js';
import { Empty, ErrorNotice, PageTitle, Panel, RouteLink } from '../components/index.js';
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
  return <CabinetLayout name={name} admin={admin} current={current} path={path} go={go} logout={logout}>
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
  const sections = {
    '/schedule': ['Расписание', 'Ваши занятия из Pulse.'],
    '/profile': ['Биометрический профиль', 'Согласие и регистрация по фото МИРЭА и камере.'],
    '/scan': ['Отметиться на занятии', 'Проверка чтения QR на локальном стенде.'],
    '/data': ['Мои данные', 'Просмотр и отзыв согласий, управление профилем и сеансом.'],
  };
  const section = sections[path];
  return <CabinetLayout name={user.displayName || 'Аккаунт МИРЭА'} source="PULSE" current={path} path={path} go={go} logout={logout}>
    <ErrorNotice error={error} />
    {!['/profile', '/schedule', '/data'].includes(path) && !restore && <PageTitle title={section ? section[0] : 'Личный кабинет'} description={section ? undefined : 'Ваш аккаунт МИРЭА подключён'} />}
    {path === '/schedule' ? <Agenda /> : path === '/profile' || restore ? <Biometric profile={profile} refresh={profile.refresh} fixture={null} go={go} restore={restore} /> : path === '/data' ? <DataControls profile={profile} refresh={profile.refresh} logout={logout} /> : path === '/scan' ? <ReadOnlyScanner /> : section ? <Panel><Empty icon="lock" title="Раздел готовится к подключению" text={section[1]}
      action={<RouteLink className="button secondary" to="/" go={go}>На главную</RouteLink>} /></Panel>
      : <><section className="account-summary"><div><span className="account-monogram">М</span><h2>{user.displayName || 'Аккаунт МИРЭА'}</h2><p className="muted">Вход через Pulse подтверждён</p></div>
        <p>Сессия активна до {new Date(user.expiresAt).toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })}</p></section>
        <div className="service-links">{Object.entries(sections).map(([href, [title, text]]) => <RouteLink key={href} to={href} go={go}><h2>{title}</h2><p>{text}</p></RouteLink>)}</div></>}
  </CabinetLayout>;
}

function ReadOnlyScanner() {
  const [read, setRead] = useState(false);
  return <Panel title="Сканер QR-кода">
    <p className="muted">На локальном стенде запись посещаемости отключена. Можно проверить чтение QR камерой.</p>
    {read ? <p role="status">QR-код прочитан.</p> : <Camera scanner onCode={() => setRead(true)} />}
  </Panel>;
}
