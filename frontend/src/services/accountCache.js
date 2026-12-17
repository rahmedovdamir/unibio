const profileKey = 'unibio.profile';
const photoKey = 'unibio.avatar';

export function clearAccount() {
  try {
    window.sessionStorage.removeItem(profileKey);
    window.sessionStorage.removeItem(photoKey);
  } catch { /* Хранилище может быть отключено в браузере. */ }
}

function read(key, session) {
  try {
    const item = JSON.parse(window.sessionStorage.getItem(key));
    if (!item) return null;
    if (!session.userId || item.userId !== session.userId || item.expiresAt !== session.expiresAt) {
      window.sessionStorage.removeItem(key);
      return null;
    }
    if (item.until > Date.now()) return item.value;
  } catch { /* Повреждённую запись заменим после загрузки. */ }
  return null;
}

function write(key, { userId, expiresAt }, value, ttl) {
  try {
    window.sessionStorage.setItem(key, JSON.stringify({ userId, expiresAt, value, until: Date.now() + ttl }));
  } catch { /* При нехватке места используем данные только в памяти. */ }
}

export function cachedProfile(session) {
  const me = read(profileKey, session);
  if (me && me.userId === session.userId && me.source === session.source) return me;
  return null;
}

export function saveProfile(session, me) {
  write(profileKey, session, me, 5 * 60_000);
}

export function cachedPhoto(session) {
  const data = read(photoKey, session);
  if (!data || !/^data:image\/(jpeg|png);base64,/.test(data)) return null;
  try {
    const bytes = window.atob(data.split(',')[1]);
    return new window.Blob([Uint8Array.from(bytes, c => c.charCodeAt(0))], { type: data.slice(5, data.indexOf(';')) });
  } catch { return null; }
}

export function savePhoto(session, blob, signal) {
  const reader = new window.FileReader();
  reader.onload = () => {
    if (!signal.aborted && cachedProfile(session)) write(photoKey, session, reader.result, 30 * 60_000);
  };
  reader.readAsDataURL(blob);
}
