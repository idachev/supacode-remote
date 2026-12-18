// Размерът и качеството на картинката преди пращане. Същите случаи са в `ImageSizingTest` на телефона.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ENCODINGS, MAX_IMAGE_BYTES, TARGET_IMAGE_BYTES, encodeWithin, fitWithin } from '../public/image-sizing.js';

test('дългата страна става най-много толкова, а малка картинка не се уголемява', () => {
  const cases = [
    [[4000, 3000], [2048, 1536]],
    [[3000, 4000], [1536, 2048]],
    [[2048, 100], [2048, 100]],
    [[640, 480], [640, 480]],
    // Много тясна картинка не бива да остане без пиксели.
    [[10000, 2], [2048, 1]],
  ];
  for (const [[width, height], [w, h]] of cases) assert.deepEqual(fitWithin(width, height, 2048), { width: w, height: h });
});

/** Кодиране, което при всяка стъпка дава следващия размер от `sizes`; последният се повтаря. */
function encoder(sizes) {
  const tried = [];
  const encode = async (encoding) => {
    tried.push(encoding);
    return { size: sizes[Math.min(tried.length, sizes.length) - 1] };
  };
  return { tried, encode };
}

test('взема се първото кодиране до целта, после най-малкото до тавана, а над тавана — нищо', async () => {
  const first = encoder([TARGET_IMAGE_BYTES]);
  assert.equal((await encodeWithin(first.encode)).size, TARGET_IMAGE_BYTES);
  assert.deepEqual(first.tried, [ENCODINGS[0]]);

  const third = encoder([3e6, 2e6, 900_000]);
  assert.equal((await encodeWithin(third.encode)).size, 900_000);
  assert.deepEqual(third.tried, ENCODINGS.slice(0, 3));

  const heavy = encoder([5e6, MAX_IMAGE_BYTES]);
  assert.equal((await encodeWithin(heavy.encode)).size, MAX_IMAGE_BYTES);
  assert.equal(heavy.tried.length, ENCODINGS.length);

  assert.equal(await encodeWithin(encoder([MAX_IMAGE_BYTES + 1]).encode), null);
});
