import { useCallback, useEffect, useEffectEvent, useRef, useState } from 'react';
import { ActionButton, Icon, Notice } from '../../components/index.js';
import { acceptQr } from './qr.js';

const cameraMessages = {
  NotAllowedError: 'Не удалось получить разрешение камеры. Проверьте настройки браузера и попробуйте снова.',
  NotFoundError: 'Камера не найдена. Подключите устройство и попробуйте снова.',
  NotReadableError: 'Камера занята или недоступна. Закройте другие приложения и попробуйте снова.',
  OverconstrainedError: 'Эта камера недоступна. Выберите другую.',
};

function useCamera(facing, autoStart) {
  const video = useRef(null);
  const stream = useRef(null);
  const generation = useRef(0);
  const requesting = useRef(false);
  const [state, setState] = useState({ status: 'idle', note: '' });
  const [devices, setDevices] = useState([]);
  const stop = useCallback((note = '') => {
    generation.current += 1;
    requesting.current = false;
    const running = stream.current;
    stream.current = null;
    running?.getTracks().forEach(track => { track.onended = null; track.stop(); });
    if (video.current) video.current.srcObject = null;
    setState({ status: 'idle', note: typeof note === 'string' ? note : '' });
  }, []);
  const start = useCallback(async (deviceId) => {
    stop();
    const id = generation.current;
    if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia) {
      setState({ status: 'error', note: 'Камере нужен защищённый HTTPS и современный браузер.' });
      return;
    }
    requesting.current = true;
    setState({ status: 'starting', note: '' });
    try {
      const incoming = await navigator.mediaDevices.getUserMedia({ audio: false, video: deviceId
        ? { deviceId: { exact: deviceId }, width: { ideal: 900 } }
        : { facingMode: { ideal: facing }, width: { ideal: 900 } } });
      if (id !== generation.current || !video.current || document.hidden) {
        incoming.getTracks().forEach(track => track.stop());
        if (id === generation.current) stop('Для продолжения снова включите камеру.');
        return;
      }
      requesting.current = false;
      stream.current = incoming;
      incoming.getVideoTracks().forEach(track => {
        track.onended = () => { if (id === generation.current) stop('Камера перестала передавать изображение.'); };
      });
      video.current.srcObject = incoming;
      await video.current.play();
      if (id !== generation.current) return;
      setState({ status: 'ready', note: '' });
      const entries = await navigator.mediaDevices.enumerateDevices().catch(() => []);
      if (id === generation.current) setDevices(entries.filter(device => device.kind === 'videoinput'));
    } catch (error) {
      if (id !== generation.current) return;
      stop();
      setState({ status: 'error', note: cameraMessages[error.name] || 'Не удалось запустить камеру. Попробуйте ещё раз.' });
    }
  }, [facing, stop]);
  useEffect(() => {
    const hide = () => {
      if (document.hidden && (stream.current || requesting.current)) stop('Для продолжения снова включите камеру.');
    };
    document.addEventListener('visibilitychange', hide);
    return () => {
      document.removeEventListener('visibilitychange', hide);
      generation.current += 1;
      stream.current?.getTracks().forEach(track => { track.onended = null; track.stop(); });
      stream.current = null;
    };
  }, [stop]);
  useEffect(() => {
    if (!autoStart || document.hidden) return;
    const id = generation.current;
    async function openPreview() {
      if (facing === 'environment') {
        try {
          const permission = await navigator.permissions.query({ name: 'camera' });
          if (permission.state !== 'granted') return;
        } catch {
          // Если браузер не поддерживает проверку разрешения, оставляем ручной запуск.
          return;
        }
      }
      if (id === generation.current && !document.hidden) start();
    }
    openPreview();
  }, [autoStart, facing, start]);
  return { video, start, stop, devices, ...state };
}

export function Camera({ scanner = false, autoCapture = false, autoStart = false, onCode, onCapture, busy = false, expiresAt, captureLabel = 'Подтвердить по камере' }) {
  const { video, start, stop, devices, status, note } = useCamera(scanner ? 'environment' : 'user', autoStart);
  const [cameraId, setCameraId] = useState('');
  const [capturing, setCapturing] = useState(false);
  useEffect(() => {
    if (!scanner || status !== 'ready') return;
    let live = true;
    let frameId, lastTime = 0, canvas, decoder, native;
    const decode = async (now) => {
      if (!live) return;
      const element = video.current;
      if (element?.videoWidth && now - lastTime >= 130) {
        lastTime = now;
        let code;
        try {
          if (native) {
            try { code = (await native.detect(element))[0]?.rawValue; } catch { native = null; }
          }
          if (!acceptQr(code)) {
            decoder ??= (await import('jsqr')).default;
            if (!live) return;
            canvas ??= document.createElement('canvas');
            const scale = Math.min(1, 720 / Math.max(element.videoWidth, element.videoHeight));
            canvas.width = Math.max(1, Math.round(element.videoWidth * scale));
            canvas.height = Math.max(1, Math.round(element.videoHeight * scale));
            const graphics = canvas.getContext('2d', { willReadFrequently: true });
            graphics.drawImage(element, 0, 0, canvas.width, canvas.height);
            const image = graphics.getImageData(0, 0, canvas.width, canvas.height);
            code = decoder(image.data, image.width, image.height, { inversionAttempts: 'attemptBoth' })?.data;
            image.data.fill(0);
          }
        } catch {
          if (live) stop('Не удалось прочитать изображение. Попробуйте включить камеру снова.');
          return;
        }
        if (live && acceptQr(code)) {
          live = false;
          stop();
          onCode?.(code);
          return;
        }
      }
      if (live) frameId = requestAnimationFrame(decode);
    };
    if ('BarcodeDetector' in globalThis) {
      try { native = new globalThis.BarcodeDetector({ formats: ['qr_code'] }); } catch { native = null; }
    }
    frameId = requestAnimationFrame(decode);
    return () => { live = false; cancelAnimationFrame(frameId); if (canvas) { canvas.width = 0; canvas.height = 0; } };
  }, [onCode, scanner, status, stop, video]);
  const [faceHint, setFaceHint] = useState('');
  const captureDetected = useEffectEvent(() => captureFrames());
  useEffect(() => {
    if (!autoCapture || status !== 'ready' || capturing || busy) return;
    let cancelled = false, timer, matches = 0, lastTime = -1;
    async function watch() {
      try {
        const { createFaceDetector } = await import('./face.js');
        if (cancelled) return;
        const detect = createFaceDetector();
        const check = () => {
          const element = video.current;
          if (cancelled || document.hidden || !element?.srcObject) return;
          if (element.readyState >= 2 && element.currentTime !== lastTime) {
            lastTime = element.currentTime;
            try {
              matches = detect(element) ? matches + 1 : 0;
            } catch {
              setFaceHint('Автосъёмка недоступна. Используйте кнопку ниже.');
              return;
            }
            setFaceHint(matches ? 'Лицо в рамке. Не двигайтесь…' : 'Поместите лицо в овал для автоматической съёмки');
            if (matches >= 3 && Date.parse(expiresAt) > Date.now()) {
              captureDetected();
              return;
            }
          }
          timer = setTimeout(check, 180);
        };
        check();
      } catch {
        if (!cancelled) setFaceHint('Автосъёмка недоступна. Используйте кнопку ниже.');
      }
    }
    watch();
    return () => { cancelled = true; clearTimeout(timer); };
  }, [autoCapture, busy, capturing, expiresAt, status, video]);
  async function captureFrames() {
    const element = video.current;
    if (!element?.videoWidth || !element.srcObject || capturing || busy) return;
    const source = element.srcObject;
    const canvas = document.createElement('canvas');
    const scale = Math.min(1, 640 / Math.max(element.videoWidth, element.videoHeight));
    canvas.width = Math.round(element.videoWidth * scale);
    canvas.height = Math.round(element.videoHeight * scale);
    const frames = [];
    setCapturing(true);
    try {
      for (let index = 0; index < 3; index += 1) {
        if (video.current?.srcObject !== source || document.hidden) return;
        canvas.getContext('2d').drawImage(element, 0, 0, canvas.width, canvas.height);
        frames.push(canvas.toDataURL('image/jpeg', 0.88).split(',')[1]);
        if (index < 2) await new Promise(resolve => setTimeout(resolve, 300));
      }
      if (video.current?.srcObject !== source) return;
      stop();
      await onCapture(frames);
    } finally {
      frames.length = 0;
      canvas.width = canvas.height = 0;
      setCapturing(false);
    }
  }
  return <div className="camera">
    <div className="camera-view">
      <video ref={video} muted playsInline aria-label="Предпросмотр камеры" className={status === 'ready' ? '' : 'camera-hidden'} />
      {status !== 'ready' && <div className="camera-placeholder"><Icon name={scanner ? 'scan' : 'camera'} size={34} />
        <span>{status === 'starting' ? 'Запрашиваем камеру…' : 'Камера выключена'}</span></div>}
      <span className={'camera-reticle ' + (scanner && status === 'ready' ? 'camera-reticle--scan' : '')} aria-hidden="true" />
    </div>
    {scanner && status === 'ready' && <p className="muted" role="status">Ищем QR в рамке.</p>}
    {autoCapture && status === 'ready' && <p role="status">{capturing ? 'Снимаем кадры…' : faceHint}</p>}
    {onCapture && <ActionButton className={autoCapture ? 'secondary' : ''} icon="camera" disabled={busy || capturing || status !== 'ready' || (expiresAt && Date.parse(expiresAt) <= Date.now())}
      onClick={captureFrames}>{capturing ? 'Снимаем кадры…' : busy ? 'Проверяем…' : captureLabel}</ActionButton>}
    {note && <Notice kind="warning">{note}</Notice>}
    <div className="row camera-controls">
      {status === 'ready' || status === 'starting'
        ? <ActionButton icon="close" className="secondary" onClick={stop}>Выключить камеру</ActionButton>
        : <ActionButton icon="camera" className="secondary" onClick={() => start(cameraId)}>
          {scanner ? 'Включить камеру' : 'Открыть предпросмотр камеры'}</ActionButton>}
      {devices.length > 1 && <label className="select-inline">Камера <select value={cameraId} onChange={event => {
        setCameraId(event.target.value);
        if (status === 'ready') start(event.target.value);
      }}><option value="">По умолчанию</option>{devices.map((device, index) =>
        <option key={device.deviceId || index} value={device.deviceId}>{device.label || 'Камера ' + (index + 1)}</option>)}</select></label>}
    </div>
  </div>;
}
