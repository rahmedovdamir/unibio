import { api } from '../../services/api.js';

export function scheduleCache() {
  const days = new Map();
  const controller = new AbortController();

  function load(date, force = false) {
    const cached = days.get(date);
    if (cached && (cached.pending || (!force && cached.until > Date.now()))) return cached.promise;
    const entry = { pending: true };
    entry.promise = api.schedule(date, date, controller.signal).then(data => {
      if (data.source !== 'PULSE' || !Array.isArray(data.lessons)) throw new Error('DEPENDENCY_UNAVAILABLE');
      entry.pending = false;
      entry.until = Date.now() + (data.lessons.length ? 300000 : 60000);
      return data;
    }).catch(error => {
      days.delete(date);
      throw error;
    });
    days.set(date, entry);
    return entry.promise;
  }

  return { load, close: () => { controller.abort(); days.clear(); } };
}
