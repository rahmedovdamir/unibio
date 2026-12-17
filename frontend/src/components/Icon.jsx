const shapes = {
  calendar: 'M6 3v4m12-4v4M3 9h18M5 5h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2m2 8h2m4 0h2m-8 4h2',
  home: 'm3 10 9-7 9 7v9a2 2 0 0 1-2 2h-4v-7H9v7H5a2 2 0 0 1-2-2z',
  scan: 'M8 3H4a1 1 0 0 0-1 1v4m13-5h4a1 1 0 0 1 1 1v4M3 16v4a1 1 0 0 0 1 1h4m13-5v4a1 1 0 0 1-1 1h-4M7 12h10',
  profile: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zm-8 8v-1a5 5 0 0 1 5-5h6a5 5 0 0 1 5 5v1',
  file: 'M8 3h7l4 4v13a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V4a1 1 0 0 1 1-1h2zm6 0v5h5m-10 4h6m-6 4h6',
  shield: 'M12 22s8-3.5 8-11V6l-8-3-8 3v5c0 7.5 8 11 8 11zm-3-10 2 2 4-4',
  logout: 'M10 4H5a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h5m5-4 4-4-4-4m-6 4h10',
  next: 'm9 6 6 6-6 6',
  back: 'm15 6-6 6 6 6',
  arrow: 'M4 12h15m-6-6 6 6-6 6',
  plus: 'M12 5v14M5 12h14',
  camera: 'M4 7h3l2-3h6l2 3h3a1 1 0 0 1 1 1v11H3V8a1 1 0 0 1 1-1zm8 9a3 3 0 1 0 0-6 3 3 0 0 0 0 6z',
  lock: 'M6 10V7a6 6 0 0 1 12 0v3M5 10h14a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1zm7 4v3',
  info: 'M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20zm0-11v5m0-8h.01',
  check: 'm5 12 4 4L19 6',
  clock: 'M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20zm0-15v5l3 2',
  close: 'm6 6 12 12M18 6 6 18',
  layers: 'm12 3 9 5-9 5-9-5zm-9 9 9 5 9-5M3 16l9 5 9-5',
  menu: 'M4 6h16M4 12h16M4 18h16',
  refresh: 'M20 5v5h-5M4 19v-5h5m-4.6-.8a8 8 0 0 1 13.5-6l2.1 2.8m-16 4 2.1 2.8a8 8 0 0 0 13.5-6',
};

export function Icon({ name, size = 20, className }) {
  return <svg className={className} width={size} height={size} viewBox="0 0 24 24" fill="none"
    stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
    <path d={shapes[name] || shapes.info} />
  </svg>;
}
