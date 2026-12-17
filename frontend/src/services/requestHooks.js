import { useCallback, useEffect, useRef, useState } from 'react';

export function useLoad(loader) {
  const [stamp, setStamp] = useState(0);
  const [value, setValue] = useState({ loading: true, data: null, error: null });
  const refresh = useCallback(() => setStamp(current => current + 1), []);
  useEffect(() => {
    const controller = new AbortController();
    setValue(old => ({ ...old, loading: true, error: null }));
    loader(controller.signal).then(data => {
      if (!controller.signal.aborted) setValue({ loading: false, data, error: null });
    }).catch(error => {
      if (!controller.signal.aborted) setValue({ loading: false, data: null, error });
    });
    return () => controller.abort();
  }, [loader, stamp]);
  return { ...value, refresh };
}

export function useMutation() {
  const active = useRef(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => () => active.current?.abort(), []);
  const run = useCallback(async (action) => {
    if (active.current) return;
    const controller = new AbortController();
    active.current = controller;
    setBusy(true);
    try { await action(controller.signal); }
    finally {
      if (active.current === controller) active.current = null;
      if (!controller.signal.aborted) setBusy(false);
    }
  }, []);
  const cancel = useCallback(() => {
    active.current?.abort();
    active.current = null;
    setBusy(false);
  }, []);
  return { busy, run, cancel };
}
