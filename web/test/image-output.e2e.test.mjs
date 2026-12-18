// Картинките в изхода на страницата: mock-ът праща истински поток от shell, Node го чисти, а страницата рисува.
import assert from 'node:assert/strict';
import { mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { openPage } from './helpers/browser.mjs';
import { cell, command, transmit } from './helpers/kitty.mjs';
import { waitFor } from './helpers/mock.mjs';

const { page, e2e, worktree, openTab, typeInTerminal, saveKey, waitPath, screenText } = await openPage();
const dir = await mkdtemp(join(tmpdir(), 'supacode-web-kitty-'));
const ROW_MARKS = [0x305, 0x30d, 0x30e, 0x310];
const ID = 0x8f652e;

const pngOf = (color) => page.evaluate((fill) => {
  const canvas = document.createElement('canvas');
  canvas.width = 800;
  canvas.height = 400;
  const g = canvas.getContext('2d');
  g.fillStyle = fill;
  g.fillRect(0, 0, 800, 400);
  return canvas.toDataURL('image/png').split(',')[1];
}, color);

/** Изписва потока в отворения таб. */
async function show(name, stream) {
  await writeFile(join(dir, name), stream);
  await typeInTerminal(`clear; cat ${join(dir, name)}`);
}

/** Клетките на картинка 16 × 4 с цвета на id-то ѝ. */
const cells = (id) => ROW_MARKS.map((row) =>
  `  \x1b[38;2;${id >> 16};${(id >> 8) & 255};${id & 255}m${cell(row, 0x305)}${cell(row).repeat(15)}\x1b[39m`).join('\r\n');
const image = (id, png) => transmit(id, png, `a=T,U=1,q=2,f=100,i=${id},c=16,r=4`, 4096);

/** Колко пиксела от видимия терминал са в този цвят. */
const pixels = (r, g, b) => page.evaluate(([red, green, blue]) => {
  const canvas = document.querySelector('.term-view:not([hidden]) .terminal-images');
  if (!canvas?.width) return 0;
  const data = canvas.getContext('2d').getImageData(0, 0, canvas.width, canvas.height).data;
  let count = 0;
  for (let i = 0; i < data.length; i += 4) if (data[i] === red && data[i + 1] === green && data[i + 2] === blue && data[i + 3] === 255) count++;
  return count;
}, [r, g, b]);
const red = () => pixels(255, 0, 0);
const blue = () => pixels(0, 0, 255);
const frame = () => pixels(0x2a, 0x2a, 0x2a);

e2e('картинката се вижда вместо квадратчета, а копираното и линкът са без клетките ѝ', async () => {
  await saveKey();
  await worktree('Remote access').click();
  await openTab('claude');
  await waitPath('LAN');
  await show('red', `${image(ID, await pngOf('#f00'))}преди\r\n${cells(ID)} https://example.com/a\r\nслед\r\n`);
  await waitFor(async () => (await red()) > 1000, 'червената картинка');
  assert.equal(/[\u{10EEEE}]/u.test(await screenText()), false);
  await page.locator('#copy-all-button').click();
  const copied = await page.evaluate(() => navigator.clipboard.readText());
  assert.match(copied, /преди\n\n\n\n {19}https:\/\/example\.com\/a\nслед/);

  // Линкът е на последния ред на картинката, след клетките ѝ.
  const point = await page.evaluate(() => {
    const view = document.querySelector('.term-view:not([hidden])');
    const rows = [...view.querySelectorAll('.xterm-rows > div')];
    const row = rows.find((r) => r.textContent.includes('https://example.com/a')).getBoundingClientRect();
    const cellWidth = view.querySelector('.xterm-screen').getBoundingClientRect().width / 120;
    return { x: row.left + 25 * cellWidth, y: row.top + row.height / 2, image: row.left + 5 * cellWidth };
  });
  await page.context().route('https://example.com/**', (route) => route.fulfill({ body: 'ok' }));
  await page.mouse.move(point.x, point.y + 60);
  await page.mouse.move(point.x - 3, point.y);
  await page.mouse.move(point.x, point.y);
  const popup = page.waitForEvent('popup');
  await page.mouse.click(point.x, point.y);
  assert.equal((await popup).url(), 'https://example.com/a');
  await (await popup).close();
  await page.mouse.click(point.image, point.y, { clickCount: 3 });
  await page.keyboard.press('Meta+c');
  await waitFor(async () => (await page.evaluate(() => navigator.clipboard.readText())) === 'https://example.com/a', 'маркираният ред без клетките');
});

e2e('картинката остава след друг таб и след презареждане, а при пречертаване новата я сменя', async () => {
  await openTab('codex review');
  assert.equal(await red(), 0);
  await openTab('claude');
  await waitFor(async () => (await red()) > 1000, 'след друг таб');
  // Mock-ът връща последните 64 KiB сурово, а Mac-ът — само клетките: данните на картинката остават отвъд тях.
  await show('again', `${'x'.repeat(99)}\r\n`.repeat(800) + `\x1b[2J\x1b[H${cells(ID)}\r\n`);
  await waitFor(async () => (await red()) > 1000, 'само клетките');
  await page.reload();
  await waitFor(async () => (await red()) > 1000, 'след презареждане');
  await show('blue', `${command(`a=d,d=I,i=${ID},q=2`)}${image(ID + 1, await pngOf('#00f'))}${cells(ID + 1)}\r\n`);
  await waitFor(async () => (await blue()) > 1000, 'синята');
  assert.equal(await red(), 0);
  await show('unknown', `${cells(77)}\r\n`);
  await waitFor(async () => (await frame()) > 1000, 'рамката за картинка без данни');
});
