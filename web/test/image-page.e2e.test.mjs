// Картинките на страницата в истински браузър: бутонът, paste-ът, смаляването и какво стига до Mac-а.
// Файлът при Mac-а е този, който mock-ът е записал; видът му се чете пак в браузъра.
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { promisify } from 'node:util';
import { openPage } from './helpers/browser.mjs';
import { pause, waitFor } from './helpers/mock.mjs';

const { mock, page, e2e, worktree, openTab, tab, focusTerminal, typeInTerminal, saveKey, waitPath, inputsSince } = await openPage();

const CLAUDE = 'content-claude';

/** Записаните при Mac-а картинки след `from`. */
const pasted = (from) => mock.log().slice(from).split('\n').filter((l) => l.includes('image pasted,'))
  .map((l) => /path: (\S+)/.exec(l)[1]);

async function firstPasted(from) {
  await waitFor(() => pasted(from).length, 'картинка при Mac-а');
  return readFile(pasted(from)[0]);
}

/** Картинка от браузъра: лявата половина е червена, дясната — синя. */
async function drawn(width, height, type = 'image/jpeg') {
  const b64 = await page.evaluate(async ([w, h, mime]) => {
    const canvas = new OffscreenCanvas(w, h);
    const g = canvas.getContext('2d');
    g.fillStyle = '#f00';
    g.fillRect(0, 0, w / 2, h);
    g.fillStyle = '#00f';
    g.fillRect(w / 2, 0, w / 2, h);
    const bytes = new Uint8Array(await (await canvas.convertToBlob({ type: mime })).arrayBuffer());
    let text = '';
    for (const b of bytes) text += String.fromCharCode(b);
    return btoa(text);
  }, [width, height, type]);
  return Buffer.from(b64, 'base64');
}

/** EXIF с „завърти на 90° надясно“ (6) и описание, което не бива да стигне до Mac-а. */
function withExif(jpeg, secret) {
  const tiff = Buffer.alloc(8 + 2 + 2 * 12 + 4);
  tiff.write('MM', 0, 'latin1');
  tiff.writeUInt16BE(42, 2);
  tiff.writeUInt32BE(8, 4);
  tiff.writeUInt16BE(2, 8);
  const text = Buffer.from(`${secret}\0`);
  tiff.writeUInt16BE(0x010e, 10); // ImageDescription
  tiff.writeUInt16BE(2, 12);
  tiff.writeUInt32BE(text.length, 14);
  tiff.writeUInt32BE(tiff.length, 18);
  tiff.writeUInt16BE(0x0112, 22); // Orientation
  tiff.writeUInt16BE(3, 24);
  tiff.writeUInt32BE(1, 26);
  tiff.writeUInt16BE(6, 30);
  const body = Buffer.concat([Buffer.from('Exif\0\0', 'latin1'), tiff, text]);
  const head = Buffer.from([0xff, 0xe1, 0, 0]);
  head.writeUInt16BE(body.length + 2, 2);
  return Buffer.concat([jpeg.subarray(0, 2), head, body, jpeg.subarray(2)]);
}

/** Размерът на картинката и цветът в точка, дадена като част от ширината и височината. */
const look = (bytes, x, y) => page.evaluate(async ([b64, fx, fy]) => {
  const blob = new Blob([Uint8Array.from(atob(b64), (c) => c.charCodeAt(0))]);
  const image = await createImageBitmap(blob, { imageOrientation: 'none' });
  const g = new OffscreenCanvas(image.width, image.height).getContext('2d');
  g.drawImage(image, 0, 0);
  const [r, , b] = g.getImageData(image.width * fx, image.height * fy, 1, 1).data;
  return { width: image.width, height: image.height, colour: r > b ? 'червено' : 'синьо' };
}, [bytes.toString('base64'), x, y]);

const choose = (...files) => page.locator('#image-file').setInputFiles(files);
const photo = (buffer, name = 'photo.jpg') => ({ name, mimeType: 'image/jpeg', buffer });

/** Paste на clipboard с файл и/или текст върху елемента, който е на фокус. */
const paste = (bytes, text) => page.evaluate(([b64, plain]) => {
  const data = new DataTransfer();
  if (plain) data.setData('text/plain', plain);
  if (b64) data.items.add(new File([Uint8Array.from(atob(b64), (c) => c.charCodeAt(0))], 'image.png', { type: 'image/png' }));
  const event = new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true });
  document.activeElement.dispatchEvent(event);
}, [bytes?.toString('base64') ?? null, text ?? null]);

/** Табът само за четене на mock-а, без презареждане: полето остава както е. */
async function openReadOnlyTab() {
  await page.locator('.row-wt', { hasText: 'resume-pi' }).click();
  await openTab('compacting');
}

const buttonIdle = () => waitFor(async () => (await page.locator('#image-button').textContent()) === 'Картинка', 'свободен бутон');

e2e('paste без отворен таб не оставя страницата да чака', async () => {
  await saveKey();
  await worktree('Remote access').waitFor();
  await waitPath('LAN');
  await page.locator('.term-view:not([hidden]) .xterm-helper-textarea').focus();
  await paste(await drawn(30, 30, 'image/png'));
  await waitFor(async () => /не е свързан/.test(await page.locator('#toast').textContent()), 'съобщението');
});

e2e('голяма завъртяна снимка стига изправена, до 2048 px и без EXIF', async () => {
  await worktree('Remote access').click();
  await openTab('claude');
  const from = mock.log().length;
  await choose(photo(withExif(await drawn(3000, 2000), 'тайно място')));
  const got = await firstPasted(from);
  // Завъртяна надясно: лявата половина отива горе.
  assert.deepEqual(await look(got, 0.5, 0.1), { width: 1365, height: 2048, colour: 'червено' });
  assert.equal((await look(got, 0.5, 0.9)).colour, 'синьо');
  assert.equal(got.includes('Exif'), false);
  assert.equal(got.includes('тайно място'), false);
  assert.ok(got.length <= 1024 * 1024);
  await buttonIdle();
});

const thumbnails = (status = '') => page.locator(`.line-image${status}`);
const waitThumbnails = (count, status = '') => waitFor(async () => (await thumbnails(status).count()) === count, `${count} миниатюри ${status}`);
const fieldText = () => page.locator('#line-input').inputValue();
const hex = (text) => Buffer.from(text).toString('hex');
/** Какво е стигнало до Mac-а по ред: „картинка“ или байтовете на входа. */
const arrived = (from) => mock.log().slice(from).split('\n').filter((l) => /image pasted,|input received,/.test(l))
  .map((l) => (l.includes('image pasted,') ? 'картинка' : /hex: ([0-9a-f]*)/.exec(l)[1]));

e2e('картинките в полето чакат Enter: после по ред картинките, текстът и Enter', async () => {
  await page.locator('#line-button').click();
  await page.locator('#line-input').fill('виж тези');
  const from = mock.log().length;
  await choose(photo(await drawn(40, 20)), photo(await drawn(20, 40)));
  await page.locator('#line-input').focus();
  await paste(await drawn(30, 30, 'image/png'));
  await waitThumbnails(3, '.ready');
  await thumbnails().nth(2).locator('button').click();
  await waitThumbnails(2);
  await pause(300);
  assert.deepEqual(arrived(from), [], 'нищо не тръгва преди Enter');

  await page.locator('#line-input').press('Enter');
  await waitFor(() => arrived(from).length === 4, 'картинките, текстът и Enter');
  assert.deepEqual(arrived(from), ['картинка', 'картинка', hex('виж тези'), '0d']);
  const widths = [];
  for (const path of pasted(from)) widths.push((await look(await readFile(path), 0.1, 0.1)).width);
  assert.deepEqual(widths, [40, 20]);
  assert.equal(await fieldText(), '');
  await waitThumbnails(0);

  // Само картинка, без текст.
  const alone = mock.log().length;
  await paste(await drawn(30, 30, 'image/png'));
  await waitThumbnails(1, '.ready');
  await page.locator('#line-input').press('Enter');
  await waitFor(() => arrived(alone).length === 2, 'картинката и Enter');
  assert.deepEqual(arrived(alone), ['картинка', '0d']);
});

e2e('предложение, избрано докато полето се праща, не сменя текста и не тръгва', async () => {
  await typeInTerminal('mock-image-silent');
  await page.locator('#line-input').fill('опиши я');
  await paste(await drawn(30, 30, 'image/png'));
  await waitThumbnails(1, '.ready');
  await page.locator('#suggest-button').click();
  await page.locator('.suggestions .item', { hasText: 'ls -la' }).waitFor();
  await page.locator('#line-input').press('Enter');
  await waitThumbnails(1, '.sending');
  await page.locator('.suggestions .item', { hasText: 'ls -la' }).click();
  assert.equal(await fieldText(), 'опиши я');
  await page.reload();
  await page.waitForFunction(() => document.getElementById('term-status').hidden);
  await typeInTerminal('mock-image-ok');
  await page.locator('#line-button').click();
});

e2e('провалена картинка: причината, тя и текстът остават, а Enter не тръгва', async () => {
  await typeInTerminal('mock-image-fail');
  await page.locator('#line-input').fill('опиши я');
  const from = mock.log().length;
  await paste(await drawn(30, 30, 'image/png'));
  await waitThumbnails(1, '.ready');
  await page.locator('#line-input').press('Enter');
  await waitThumbnails(1, '.failed');
  assert.match(await page.locator('#line-images-error').textContent(), /could not be saved/);
  assert.equal(await fieldText(), 'опиши я');
  await pause(300);
  assert.deepEqual(arrived(from), []);

  await typeInTerminal('mock-image-ok');
  const again = mock.log().length;
  await page.locator('#line-input').press('Enter');
  await waitFor(() => arrived(again).length === 3, 'картинката, текстът и Enter');
  assert.deepEqual(arrived(again), ['картинка', hex('опиши я'), '0d']);
  assert.equal(await page.locator('#line-images-error').isHidden(), true);
});

e2e('paste в терминала тръгва веднага и без Enter, а текстът се поставя както досега', async () => {
  const png = await drawn(30, 30, 'image/png');
  await page.locator('#line-input').fill('недописано');
  await focusTerminal();
  let from = mock.log().length;
  await paste(png);
  // PNG става JPEG.
  assert.deepEqual([...(await firstPasted(from)).subarray(0, 2)], [0xff, 0xd8]);
  await buttonIdle();
  assert.deepEqual([arrived(from), await fieldText(), await thumbnails().count()], [['картинка'], 'недописано', 0]);

  // Фокусът е останал на бутон: при отворено поле картинката чака в него.
  from = mock.log().length;
  await page.locator('#image-button').focus();
  await paste(png);
  await waitThumbnails(1, '.ready');
  await pause(200);
  assert.deepEqual(arrived(from), []);
  await thumbnails().locator('button').click();
  await focusTerminal();

  // Файл, копиран във Finder, носи и името си като текст.
  from = mock.log().length;
  await paste(png, 'image.png');
  await firstPasted(from);
  await buttonIdle();
  assert.deepEqual(arrived(from), ['картинка']);

  // Clip с друг текст и картинка (напр. от таблица) е текст.
  from = mock.log().length;
  await paste(png, 'само текст');
  await waitFor(() => inputsSince(from, CLAUDE).length, 'текстът в терминала');
  await pause(300);
  assert.equal(pasted(from).length, 0);
  assert.ok(Buffer.from(inputsSince(from, CLAUDE).join(''), 'hex').toString().includes('само текст'));
});

e2e('ред, докато се праща картинка, чака в полето', async () => {
  // Отговор няма, затова картинката остава „праща се“.
  await typeInTerminal('mock-image-silent');
  await focusTerminal();
  const from = mock.log().length;
  await paste(await drawn(30, 30, 'image/png'));
  await firstPasted(from);
  assert.equal(await page.locator('#image-button').textContent(), 'Пращам картинка 1 от 1…');
  await page.locator('#line-input').fill('опиши я');
  await page.locator('#line-input').press('Enter');
  assert.equal(await fieldText(), 'опиши я');
  assert.match(await page.locator('#toast').textContent(), /Картинката още се праща/);
  assert.deepEqual(inputsSince(from, CLAUDE), []);
  // Презаредената страница не чака стария отговор.
  await page.reload();
  await page.waitForFunction(() => document.getElementById('term-status').hidden);
  await typeInTerminal('mock-image-ok');
});

e2e('HEIC, който браузърът не чете, става JPEG на локалния сървър', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'supacode-heic-'));
  try {
    await writeFile(join(dir, 'a.jpg'), await drawn(64, 48));
    await promisify(execFile)('/usr/bin/sips', ['-s', 'format', 'heic', join(dir, 'a.jpg'), '--out', join(dir, 'a.heic')]);
    const from = mock.log().length;
    await choose({ name: 'a.heic', mimeType: 'image/heic', buffer: await readFile(join(dir, 'a.heic')) });
    const got = await firstPasted(from);
    assert.deepEqual([...got.subarray(0, 2)], [0xff, 0xd8]);
    assert.deepEqual(await look(got, 0.1, 0.5), { width: 64, height: 48, colour: 'червено' });
    await buttonIdle();
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

e2e('нечетим файл и грешка от Mac-а се виждат, а таб само за четене няма бутон', async () => {
  await choose({ name: 'a.txt', mimeType: 'text/plain', buffer: Buffer.from('не съм картинка') });
  await waitFor(async () => /не се чете/.test(await page.locator('#toast').textContent()), 'съобщението за файла');
  await typeInTerminal('mock-image-fail');
  await choose(photo(await drawn(40, 20)));
  await waitFor(async () => /could not be saved/.test(await page.locator('#toast').textContent()), 'грешката на Mac-а');
  await typeInTerminal('mock-image-ok');
  assert.equal(await page.locator('#image-button').isVisible(), true);
  // Полето е общо за табовете: картинка, добавена за единия, не тръгва към таб само за четене.
  await page.locator('#line-button').click();
  await page.locator('#line-input').fill('виж я');
  await paste(await drawn(30, 30, 'image/png'));
  await waitThumbnails(1, '.ready');
  await openReadOnlyTab();
  assert.equal(await page.locator('#image-button').isVisible(), false);
  const from = mock.log().length;
  await page.locator('#line-input').press('Enter');
  await waitFor(async () => /само за четене/.test(await page.locator('#toast').textContent()), 'защо не тръгва');
  assert.deepEqual([await fieldText(), await thumbnails('.ready').count()], ['виж я', 1]);
  await pause(200);
  assert.equal(/image (pasted|refused)/.test(mock.log().slice(from)), false);
});
