import { useCallback, useEffect, useState } from 'react';
import { dayLabel, dayMoscow, eventTime, monday, shiftDay } from '../../services/dates.js';
import { ActionButton, Empty, Icon, PageTitle, Panel, Skeleton, ErrorNotice } from '../../components/index.js';
import { useLoad } from '../../services/requestHooks.js';

const weekdays = ['Пн', 'Вт', 'Ср', 'Чт', 'Пт', 'Сб', 'Вс'];
function LessonList({ lessons }) {
  if (!lessons.length) return <Empty title="Занятий нет" text="На эту дату нет занятий в расписании." />;
  return <ul className="lesson-list">{lessons.map(lesson => <li key={lesson.id}>
    <div className="lesson-time"><strong>{eventTime(lesson.startsAt)}</strong><small>{eventTime(lesson.endsAt) || '—'}</small></div>
    <div className="lesson-name"><strong>{lesson.title}</strong><small>{dayLabel(dayMoscow(lesson.startsAt), { day: 'numeric', month: 'long' })} · Москва</small></div>
  </li>)}</ul>;
}

function DayPanel({ selected, cache }) {
  const [revision, update] = useState(0);
  const refresh = () => update(n => n + 1);
  const loader = useCallback(() => cache.load(selected, revision > 0), [cache, selected, revision]);
  const day = useLoad(loader);
  const lessons = day.data?.lessons || [];
  return <Panel title={dayLabel(selected)} icon="clock" intro="Занятия">
    {day.loading ? <Skeleton /> : day.error ? <ErrorNotice error={day.error} />
      : <LessonList lessons={lessons.filter(lesson => dayMoscow(lesson.startsAt) === selected)} />}
    <ActionButton className="secondary" icon="refresh" disabled={day.loading} onClick={refresh}>Обновить</ActionButton>
  </Panel>;
}

export function Agenda({ cache }) {
  const today = dayMoscow();
  const [selected, setSelected] = useState(today);
  const start = monday(selected);
  const end = shiftDay(start, 6);
  const dates = Array.from({ length: 7 }, (_, index) => shiftDay(start, index));
  useEffect(() => {
    let stopped = false;
    const queue = Array.from({ length: 7 }, (_, index) => shiftDay(start, index)).filter(date => date !== selected);
    // Отдельные запросы позволяют показать выбранный день, даже если соседний недоступен.
    async function preload() {
      while (!stopped && queue.length) {
        try { await cache.load(queue.shift()); } catch { /* Повторим при выборе даты. */ }
      }
    }
    const timer = setTimeout(() => { preload(); preload(); }, 250);
    return () => { stopped = true; clearTimeout(timer); };
  }, [start, selected, cache]);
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
      <DayPanel key={selected} selected={selected} cache={cache} />
    </div>
  </>;
}
