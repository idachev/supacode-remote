// Размерът и качеството на картинката преди пращане (протоколът, „image.paste“). Без DOM, за да се
// тества в Node. Същите стойности са в `ImageSizing` на телефона.

/** Над толкова Mac-ът отказва. */
export const MAX_IMAGE_BYTES = 2 * 1024 * 1024;

/** Целта: по бавна мрежа по-голямо съобщение бави `pong` и връзката се смята за паднала. */
export const TARGET_IMAGE_BYTES = 1024 * 1024;

/** Опитите по ред: първо по-ниско качество, после по-малка картинка — текстът в нея да се чете. */
export const ENCODINGS = Object.freeze([
  { maxSide: 2048, quality: 0.9 },
  { maxSide: 2048, quality: 0.8 },
  { maxSide: 2048, quality: 0.7 },
  { maxSide: 2048, quality: 0.55 },
  { maxSide: 1536, quality: 0.7 },
  { maxSide: 1024, quality: 0.7 },
]);

/** Размерът с дълга страна най-много `maxSide`; по-малка картинка остава както е. */
export function fitWithin(width, height, maxSide) {
  const scale = Math.min(1, maxSide / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

/**
 * Първото кодиране до целта; ако няма такова — най-малкото, стига да е до тавана. `null`, ако и то
 * е над него. `encode` връща нещо със `size` в байтове.
 */
export async function encodeWithin(encode) {
  let smallest = null;
  for (const encoding of ENCODINGS) {
    const encoded = await encode(encoding);
    if (encoded.size <= TARGET_IMAGE_BYTES) return encoded;
    if (!smallest || encoded.size < smallest.size) smallest = encoded;
  }
  return smallest.size <= MAX_IMAGE_BYTES ? smallest : null;
}
