const TZ = 'Europe/Moscow';
const formatDay = new Intl.DateTimeFormat('sv-SE', { timeZone: TZ, year: 'numeric', month: '2-digit', day: '2-digit' });
const shortClock = new Intl.DateTimeFormat('ru-RU', { timeZone: TZ, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
export function dayMoscow(value = new Date()) {
  const date = new Date(value);
  return Number.isNaN(date.valueOf()) ? '' : formatDay.format(date);
}
export function eventTime(value) {
  const date = new Date(value);
  return value && !Number.isNaN(date.valueOf()) ? shortClock.format(date) : '';
}
export function dayLabel(day, options = { weekday: 'long', day: 'numeric', month: 'long' }) {
  return new Intl.DateTimeFormat('ru-RU', { ...options, timeZone: 'UTC' }).format(new Date(day + 'T12:00:00Z'));
}
export function shiftDay(day, count) {
  const d = new Date(day + 'T12:00:00Z');
  d.setUTCDate(d.getUTCDate() + count);
  return d.toISOString().slice(0, 10);
}
export function monday(day) {
  const weekday = new Date(day + 'T12:00:00Z').getUTCDay();
  return shiftDay(day, -(weekday + 6) % 7);
}
export function past(timestamp, now = Date.now()) {
  return Boolean(timestamp) && Number.isFinite(Date.parse(timestamp)) && Date.parse(timestamp) <= now;
}
