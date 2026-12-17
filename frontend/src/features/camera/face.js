import jsfeat from 'jsfeat';
import source from 'jsfeat/cascades/bbf_face.js?raw';

// В пакете каскад обёрнут в скрипт для глобального jsfeat. Читаем только JSON.
const cascade = JSON.parse(source.slice(source.indexOf('{"count"'), source.lastIndexOf('};') + 1));
const { bbf } = jsfeat;
bbf.prepare_cascade(cascade);

export function createFaceDetector() {
  const size = 240;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = size;
  const context = canvas.getContext('2d', { willReadFrequently: true });
  const gray = new jsfeat.matrix_t(size, size, jsfeat.U8_t | jsfeat.C1_t);
  return video => {
    const { videoWidth: w, videoHeight: h } = video;
    const side = Math.min(w, h);
    context.drawImage(video, (w - side) / 2, (h - side) / 2, side, side, 0, 0, size, size);
    jsfeat.imgproc.grayscale(context.getImageData(0, 0, size, size).data, size, size, gray);
    const pyramid = bbf.build_pyramid(gray, 48, 48, 4);
    const faces = bbf.group_rectangles(bbf.detect(pyramid, cascade), 2);
    if (faces.length !== 1) return false;
    const { x, y, width, height } = faces[0];
    return width >= 64 && Math.abs(x + width / 2 - 120) < 38 && Math.abs(y + height / 2 - 120) < 48;
  };
}
