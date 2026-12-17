import { useCallback, useState } from 'react';
import { api } from '../../services/api.js';
import { dayLabel, dayMoscow, eventTime, monday, shiftDay } from '../../services/dates.js';
import { ActionButton, Empty, Icon, PageTitle, Panel, Skeleton, ErrorNotice } from '../../components/index.js';
import { useLoad } from '../../services/requestHooks.js';

const weekdays = ['Пн', 'Вт', 'Ср', 'Чт', 'Пт', 'Сб', 'Вс'];
export function LessonList({ lessons, emptyText = 'На эту дату нет занятий в расписании.' }) {
  if (!lessons.length) return <Empty title="Занятий нет" text={emptyText} />;
  return <ul className="lesson-list">{lessons.map(lesson => <li key={lesson.id}>
    <div className="lesson-time"><strong>{eventTime(lesson.startsAt)}</strong><small>{eventTime(lesson.endsAt) || '—'}</small></div>
    <div className="lesson-name"><strong>{lesson.title}</strong><small>{dayLabel(dayMoscow(lesson.startsAt), { day: 'numeric', month: 'long' })} · Москва</small></div>
  </li>)}</ul>;
}

export function Agenda() {
  const today = dayMoscow();
  const [selected, setSelected] = useState(today);
  const start = monday(selected);
  const end = shiftDay(start, 6);
  const loader = useCallback(signal => api.schedule(start, end, signal), [start, end]);
  const week = useLoad(loader);
  const dates = Array.from({ length: 7 }, (_, index) => shiftDay(start, index));
  const lessons = ['MOCK', 'PULSE'].includes(week.data?.source) ? (week.data.lessons || []) : [];
  return <>
    <PageTitle crumb="Студенческий кабинет" title="Расписание" description="Занятия на выбранный день. Время московское." />
    <div className="split agenda-grid">
      <Panel title="Календарь" icon="calendar">
        <div className="calendar-nav">
          <ActionButton aria-label="Предыдущая неделя" className="icon-button secondary" icon="back" onClick={() => setSelected(shiftDay(selected, -7))} />
          <strong>{dayLabel(start, { day: 'numeric', month: 'short' })} – {dayLabel(end, { day: 'numeric', month: 'short' })}</strong>
          <ActionButton aria-label="Следующая неделя" className="icon-button secondary" icon="next" onClick={() => setSelected(shiftDay(selected, 7))} />
        </div>
        <div className="week-grid">{dates.map((day, i) => <button key={day} type="button" className="day"
          aria-pressed={selected === day} aria-current={day === today ? 'date' : undefined}
          aria-label={dayLabel(day) + (day === today ? ', сегодня' : '')} onClick={() => setSelected(day)}>
          <small>{weekdays[i]}</small><b>{Number(day.slice(-2))}</b><span aria-hidden="true">{day === today ? 'сег.' : ''}</span>
        </button>)}</div>
        <ActionButton className="secondary" icon="calendar" onClick={() => setSelected(today)}>Сегодня</ActionButton>
      </Panel>
      <Panel title={dayLabel(selected)} icon="clock" intro="Занятия">
        {week.loading ? <Skeleton /> : week.error || (week.data && !['MOCK', 'PULSE'].includes(week.data.source))
          ? <><ErrorNotice error={week.error || 'DEPENDENCY_UNAVAILABLE'} /><ActionButton className="secondary" onClick={week.refresh}>Обновить</ActionButton></>
          : <LessonList lessons={lessons.filter(lesson => dayMoscow(lesson.startsAt) === selected)} />}
      </Panel>
    </div>
  </>;
}

export function Upcoming({ go }) {
  const day = dayMoscow();
  const loader = useCallback(signal => api.schedule(day, shiftDay(day, 6), signal), [day]);
  const week = useLoad(loader);
  const lessons = ['MOCK', 'PULSE'].includes(week.data?.source) ? (week.data.lessons || []).filter(lesson => Date.parse(lesson.endsAt) >= Date.now()).slice(0, 3) : [];
  return <Panel title="Ближайшие занятия" icon="calendar" className="upcoming">
    {week.loading ? <Skeleton rows={2} /> : week.error || (week.data && !['MOCK', 'PULSE'].includes(week.data.source))
      ? <Empty icon="info" title="Расписание недоступно" text="Отметка и профиль от расписания не зависят."
        action={<ActionButton className="secondary" onClick={week.refresh}>Обновить</ActionButton>} />
      : <LessonList lessons={lessons} emptyText="На ближайшую неделю занятий нет." />}
    <button type="button" className="text-button" onClick={() => go('/schedule')}>Всё расписание <Icon name="arrow" size={17} /></button>
  </Panel>;
}
