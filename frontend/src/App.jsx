import { useCallback, useEffect, useRef, useState } from 'react';
import { mockBuild, batchBuild, fixture } from 'virtual:unibio-mock';
import { acceptsFixtureOrigin, api, onExpiry } from './services/api.js';
import { past } from './services/dates.js';
import { useRoute } from './services/useRoute.js';
import { Brand, Skeleton } from './components/index.js';
import { Login } from './features/auth/Login.jsx';
import { Closed } from './pages/ClosedPage.jsx';
import { CabinetRoutes } from './pages/CabinetRoutes.jsx';

export function App() {
  if (!window.isSecureContext || (mockBuild && !acceptsFixtureOrigin(mockBuild, window.location))) return <Closed />;
  return <LocalApp />;
}

function LocalApp() {
  const [path, go] = useRoute();
  const [session, setSession] = useState({ loading: true, user: null, error: null });
  const [expired, announceExpiry] = useState(false);
  const controller = useRef(null);
  const expire = useCallback(() => {
    controller.current?.abort();
    announceExpiry(true);
    setSession({ loading: false, user: null, error: null });
  }, []);
  const load = useCallback(async (showLoading = false) => {
    if (showLoading) setSession(old => ({ ...old, loading: true, error: null }));
    controller.current?.abort();
    const abort = new AbortController();
    controller.current = abort;
    try {
      const result = await api.session(abort.signal);
      if (abort.signal.aborted) return;
      if (!result.authenticated || !['MOCK', 'PULSE'].includes(result.source) || !Number.isFinite(Date.parse(result.expiresAt)) || past(result.expiresAt)) {
        setSession({ loading: false, user: null, error: null });
        return;
      }
      const me = await api.me(abort.signal);
      if (abort.signal.aborted) return;
      if (past(result.expiresAt)) { expire(); return; }
      setSession({ loading: false,
        user: me.source === result.source ? { ...me, expiresAt: result.expiresAt } : null, error: null });
    } catch (error) {
      if (!abort.signal.aborted) setSession(old => ({
        loading: false, user: past(old.user?.expiresAt) ? null : old.user, error,
      }));
    }
  }, [expire]);
  useEffect(() => {
    const off = onExpiry(expire);
    const visible = () => { if (!document.hidden) load(); };
    load();
    document.addEventListener('visibilitychange', visible);
    return () => { controller.current?.abort(); off(); document.removeEventListener('visibilitychange', visible); };
  }, [expire, load]);
  const expiresAt = session.user?.expiresAt;
  useEffect(() => {
    if (!expiresAt) return;
    let timer;
    const localCheck = () => {
      clearTimeout(timer);
      const left = Date.parse(expiresAt) - Date.now();
      if (left <= 0) expire();
      else timer = setTimeout(localCheck, Math.min(left, 2_147_000_000));
    };
    timer = setTimeout(localCheck, Math.min(2_147_000_000, Math.max(0, Date.parse(expiresAt) - Date.now())));
    document.addEventListener('visibilitychange', localCheck);
    return () => { clearTimeout(timer); document.removeEventListener('visibilitychange', localCheck); };
  }, [expiresAt, expire]);
  const logout = useCallback(async () => {
    controller.current?.abort();
    setSession(old => ({ ...old, user: null, loading: true }));
    try {
      await api.logout();
      announceExpiry(false);
      setSession({ loading: false, user: null, error: null });
      go('/');
    } catch (error) {
      if (error.status === 401) {
        setSession({ loading: false, user: null, error: null });
        go('/');
      } else {
        await load();
        setSession(old => ({ ...old, loading: false, error }));
      }
    }
  }, [go, load]);
  if (session.loading && !session.user) return <main className="boot"><Brand /><Skeleton /></main>;
  if (!session.user) return <>
    {expired && <div className="expiry-strip" role="status">Локальный сеанс закончился. Войдите снова.</div>}
    <Login fixture={fixture} error={session.error} refresh={() => load(true)}
      loggedIn={() => { announceExpiry(false); return load(); }} />
  </>;
  return <CabinetRoutes fixture={fixture} batchBuild={batchBuild} user={session.user} path={path} go={go} logout={logout} error={session.error} />;
}
