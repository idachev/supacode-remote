// Картинка от файл или clipboard → JPEG за Mac-а: изправена, смалена и без метаданни, защото се
// рисува наново.

import { encodeWithin, fitWithin } from './image-sizing.js';
import { toB64 } from './terminal.js';

/** `createImageBitmap` сам завърта по EXIF. HEIC Chrome не чете: тогава JPEG прави локалният сървър. */
async function decode(file) {
  try {
    return await createImageBitmap(file);
  } catch {
    const response = await fetch('/image/jpeg', { method: 'POST', body: file });
    if (!response.ok) throw new Error(`image/jpeg: HTTP ${response.status}`);
    return createImageBitmap(await response.blob());
  }
}

function jpeg(image, { maxSide, quality }) {
  const { width, height } = fitWithin(image.width, image.height, maxSide);
  const canvas = new OffscreenCanvas(width, height);
  const g = canvas.getContext('2d');
  // JPEG няма прозрачност: без фон прозрачното става черно.
  g.fillStyle = '#fff';
  g.fillRect(0, 0, width, height);
  g.imageSmoothingQuality = 'high';
  g.drawImage(image, 0, 0, width, height);
  return canvas.convertToBlob({ type: 'image/jpeg', quality });
}

/** base64 на смаления JPEG; грешка, ако файлът не се чете или остава твърде голям. */
export async function reduceImage(file) {
  const image = await decode(file);
  try {
    const blob = await encodeWithin((encoding) => jpeg(image, encoding));
    if (!blob) throw new Error('картинката остава над тавана');
    return toB64(new Uint8Array(await blob.arrayBuffer()));
  } finally {
    image.close();
  }
}
