import { ScannerArt, Icon, ErrorNotice, Notice, PageTitle, Panel, Pill, RouteLink, Skeleton } from '../components/index.js';
import { dayLabel, dayMoscow } from '../services/dates.js';
import { profileReady, profileState } from '../features/biometrics/profileState.js';
import { Upcoming } from '../features/schedule/Agenda.jsx';

export function Dashboard({ name, profile, recent, go }) {
  const ready = profileReady(profile.data);
  const [label, tone] = profileState(profile.data);
  const today = dayMoscow();
  return <>
    <PageTitle crumb="Студенческий кабинет" title={name === 'Тестовый студент' ? 'Личный кабинет' : 'Здравствуйте, ' + name}
      description="Управляйте профилем и отмечайтесь на тестовых занятиях."
      after={<div className="today"><Icon name="calendar" size={18} />{dayLabel(today)}</div>} />
    <section className="hero">
      <div className="hero-content"><h2>Отметка по QR</h2>
        <p>{ready ? 'Наведите камеру на QR занятия и подтвердите личность. Результат покажем после ответа сервера.'
          : 'Чтобы отметить посещение, сначала подготовьте профиль. Затем отсканируйте QR занятия.'}</p>
        <div className="row"><RouteLink className="button" to="/scan" go={go}><Icon name="scan" />Сканировать QR</RouteLink>
          {!ready && <RouteLink className="text-button" to="/profile" go={go}>Подготовить профиль <Icon name="arrow" size={17} /></RouteLink>}</div>
      </div>
      <ScannerArt />
    </section>
    <div className="split dashboard-grid">
      <Panel title="Биометрический профиль" icon="shield" intro="Ваш доступ к проверке">
        {profile.loading && !profile.data ? <Skeleton rows={2} /> : profile.error ? <ErrorNotice error={profile.error} /> : <>
          <Pill kind={tone}>{label}</Pill><p className="muted">{ready ? 'Действуют профиль и согласие. Можно перейти к сканированию тестового QR.'
            : 'Оформите тестовое согласие и завершите проверку. Настоящее фото не используется.'}</p></>}
        <RouteLink to="/profile" go={go} className="text-button">Состояние профиля <Icon name="arrow" size={17} /></RouteLink>
      </Panel>
      <Upcoming go={go} />
    </div>
    {recent && <Panel title="Последняя попытка в этом сеансе" icon="clock">
      <RouteLink to={'/attempts/' + recent} go={go} className="text-button">Открыть статус <Icon name="arrow" size={17} /></RouteLink>
    </Panel>}
    {!ready && <Notice>Тестовые действия не меняют посещаемость в университете.</Notice>}
  </>;
}
