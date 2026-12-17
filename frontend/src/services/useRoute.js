import { useCallback, useEffect, useState } from 'react';

export function useRoute() {
  const [path, setPath] = useState(window.location.pathname);
  useEffect(() => {
    const pop = () => setPath(window.location.pathname);
    window.addEventListener('popstate', pop);
    return () => window.removeEventListener('popstate', pop);
  }, []);
  const go = useCallback((to, replace = false) => {
    if (to !== window.location.pathname) {
      if (replace) window.history.replaceState(null, '', to);
      else window.history.pushState(null, '', to);
    }
    setPath(to);
    window.scrollTo(0, 0);
  }, []);
  useEffect(() => {
    const id = requestAnimationFrame(() => document.querySelector('main h1')?.focus({ preventScroll: true }));
    return () => cancelAnimationFrame(id);
  }, [path]);
  return [path, go];
}
