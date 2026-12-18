// Страницата на терминала от Android приложението (`app/src/main/assets/terminal/`) в истински Chrome с
// размерите на телефон. Тук е, защото тук са Node и playwright; Kotlin страната е подменена. Картинките в
// изхода: клетките им вече са невидимият текст, който прави `KittyFilter`.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { chromium } from 'playwright-core';
import { b64, waitFor } from './helpers/mock.mjs';

const PAGE = join(dirname(fileURLToPath(import.meta.url)), '..', '..', 'app', 'src', 'main', 'assets', 'terminal', 'index.html');
const ID = 0x8f652e;
const COLOR = '\x1b[38;2;143;101;46m';
const OFF = '\x1b[39m';

const browser = await chromium.launch({ channel: 'chrome', headless: true }).catch(() => null);
after(() => browser?.close());

/** Невидимата клетка на картинка с номерата ѝ (ред, колона, старши байт). */
const cell = (...marks) => String.fromCodePoint(0xa0, 0xe0001, ...marks.map((m) => 0xe0100 + m));
const imageRow = (row, cols) => COLOR + Array.from({ length: cols }, (_, col) => cell(row, col)).join('') + OFF;

/** Отворена страница с терминал 40 × 10; `told` е каквото е казала на приложението. */
async function openTerminal(t) {
  const page = await browser.newPage({ viewport: { width: 411, height: 700 }, deviceScaleFactor: 3 });
  t.after(() => page.close());
  await page.addInitScript(() => {
    window.told = [];
    const tell = (name) => (...args) => window.told.push([name, ...args]);
    window.SupaBridge = Object.fromEntries(['ready', 'text', 'copy', 'selection', 'selectionGone', 'tapText', 'tapImage'].map((n) => [n, tell(n)]));
  });
  await page.goto(pathToFileURL(PAGE).href);
  const supa = (name, ...args) => page.evaluate(([n, a]) => { window.supa[n](...a); }, [name, args]);
  let grid = [40, 10];
  await supa('init', ...grid);
  const told = (name) => page.evaluate((n) => window.told.filter((m) => m[0] === n).at(-1)?.slice(1), name);
  return {
    page, supa, told,
    resize: (cols, rows) => {
      grid = [cols, rows];
      return supa('resize', cols, rows);
    },
    write: (text) => supa('write', b64(text)),
    /** Тап в средата на клетка; Android дава пиксели на екрана, не CSS. */
    tap: async (x, y) => supa('tap', ...await page.evaluate(([cx, cy, cols, rows]) => {
      const r = document.querySelector('.xterm-screen').getBoundingClientRect();
      return [r.left + ((cx + 0.5) * r.width) / cols, r.top + ((cy + 0.5) * r.height) / rows].map((css) => css * devicePixelRatio);
    }, [x, y, ...grid])),
    /** Какво е нарисувано в средата на клетка: червено, синьо, друго („рамка“) или нищо. */
    at: (x, y) => page.evaluate(([cx, cy, cols, rows]) => {
      const canvas = document.querySelector('.terminal-images');
      if (!canvas || !canvas.width) return 'нищо';
      const px = (n, count, size) => Math.floor(((n + 0.5) * size) / count);
      const [r, , b, a] = canvas.getContext('2d').getImageData(px(cx, cols, canvas.width), px(cy, rows, canvas.height), 1, 1).data;
      if (a === 0) return 'нищо';
      return r > 200 && b < 50 ? 'червено' : b > 200 && r < 50 ? 'синьо' : 'рамка';
    }, [x, y, ...grid]),
    /** Canvas-ът е точно върху екрана на xterm.js, където и да е той. */
    coversScreen: () => page.evaluate(() => {
      const [canvas, screen] = ['.terminal-images', '.xterm-screen'].map((s) => document.querySelector(s).getBoundingClientRect());
      return ['left', 'top', 'width', 'height'].every((side) => Math.abs(canvas[side] - screen[side]) < 1);
    }),
    /** Чака записания [text]: с него е минало и всичко преди него в опашката на xterm.js. */
    waitForText: (text) => waitFor(async () => {
      await supa('copyText');
      return (await told('text'))[0].includes(text);
    }, `текстът „${text}“`),
  };
}

/** PNG `width` × `height`: лявата половина е червена, дясната — синя. */
const halves = (page, width, height) => page.evaluate(([w, h]) => {
  const canvas = document.createElement('canvas');
  canvas.width = w;
  canvas.height = h;
  const g = canvas.getContext('2d');
  g.fillStyle = '#f00';
  g.fillRect(0, 0, w / 2, h);
  g.fillStyle = '#00f';
  g.fillRect(w / 2, 0, w / 2, h);
  return canvas.toDataURL('image/png').split(',')[1];
}, [width, height]);

const e2e = (name, fn) => test(name, { skip: !browser && 'няма Google Chrome' }, fn);

e2e('картинката е върху клетките си, следва скрола и изчезва с тях', async (t) => {
  const term = await openTerminal(t);
  // Широка като мястото си (8 × 2 клетки по ~10 × 20 px), за да го запълни.
  await term.supa('showImage', ID, await halves(term.page, 800, 400), 8, 2);
  await term.write(`горе\r\n  ${imageRow(0, 8)}\r\n  ${imageRow(1, 8)}\r\nдолу`);
  await waitFor(async () => (await term.at(3, 1)) === 'червено', 'картинката');
  assert.deepEqual([await term.at(8, 2), await term.at(1, 1), await term.at(10, 1), await term.at(3, 0)], ['синьо', 'нищо', 'нищо', 'нищо']);
  assert.ok(await term.coversScreen());
  assert.equal(await term.page.evaluate(() => getComputedStyle(document.querySelector('.terminal-images')).pointerEvents), 'none');

  // Текст върху част от картинката я закрива само там.
  await term.write('\x1b[2;4HXX\x1b[4;5H');
  await waitFor(async () => (await term.at(3, 1)) === 'нищо', 'текстът върху нея');
  assert.deepEqual([await term.at(5, 1), await term.at(3, 2)], ['червено', 'червено']);

  // Скрол: първият ѝ ред е излязъл, вторият е най-горе.
  await term.write(`\x1b[10;1H${'\r\n'.repeat(2)}`);
  await waitFor(async () => (await term.at(3, 0)) === 'червено' && (await term.at(3, 1)) === 'нищо', 'скролът');
  await term.supa('scrollPages', -1);
  await waitFor(async () => (await term.at(8, 2)) === 'синьо', 'историята');

  await term.supa('fontSize', 8);
  await waitFor(() => term.coversScreen(), 'новият размер');
  assert.equal(await term.at(8, 2), 'синьо');

  await term.write('\x1b[2J\x1b[3J\x1b[H');
  await waitFor(() => term.page.evaluate(() => document.querySelector('.terminal-images').width === 0), 'празен canvas');
});

e2e('картинката остава на клетките си при друг размер от Mac-а, alternate буфер, по-висок и по-широк от екрана терминал', async (t) => {
  const term = await openTerminal(t);
  await term.supa('showImage', ID, await halves(term.page, 800, 400), 8, 2);
  await term.write(`горе\r\n  ${imageRow(0, 8)}\r\n  ${imageRow(1, 8)}\r\nдолу`);
  await waitFor(async () => (await term.at(3, 1)) === 'червено', 'картинката');

  await term.resize(60, 12);
  await waitFor(async () => (await term.coversScreen()) && (await term.at(3, 1)) === 'червено', 'новият размер');
  assert.deepEqual([await term.at(8, 2), await term.at(1, 1), await term.at(10, 1)], ['синьо', 'нищо', 'нищо']);

  await term.write('\x1b[?1049h\x1b[Hmenu');
  await waitFor(() => term.page.evaluate(() => document.querySelector('.terminal-images').width === 0), 'alternate буферът е без нея');
  await term.write('\x1b[?1049l');
  await waitFor(async () => (await term.at(3, 1)) === 'червено', 'обратно от alternate буфера');

  // Съдържанието е горе, затова страницата мести високия терминал надолу, за да се вижда то.
  await term.supa('fontSize', 20);
  await term.resize(60, 50);
  await term.write(`\x1b[2J\x1b[H${imageRow(0, 8)}\r\n${imageRow(1, 8)}\r\n`);
  await waitFor(async () => (await term.at(1, 0)) === 'червено', 'картинката горе');
  await waitFor(() => term.page.evaluate(() => document.querySelector('.xterm').style.transform !== ''), 'преместеният терминал');
  assert.ok(await term.coversScreen(), 'по вертикала');
  await term.page.evaluate(() => window.scrollTo(200, 0));
  assert.ok((await term.page.evaluate(() => window.scrollX)) > 0, 'терминалът е по-широк от екрана');
  assert.ok(await term.coversScreen(), 'по хоризонтала');
});

e2e('без данни има рамка; с данните идва картинката, вписана в средата; счупена — пак рамка', async (t) => {
  const term = await openTerminal(t);
  await term.write([0, 1, 2, 3].map((row) => imageRow(row, 20)).join('\r\n'));
  await waitFor(async () => (await term.at(0, 0)) === 'рамка', 'рамката');
  await term.supa('showImage', ID, await halves(term.page, 2000, 2000), 20, 4);
  await waitFor(async () => (await term.at(9, 1)) === 'червено', 'картинката');
  // Квадратна в широко място: отстрани е празно.
  assert.deepEqual([await term.at(10, 1), await term.at(0, 1), await term.at(19, 1)], ['синьо', 'нищо', 'нищо']);
  // Счупено PNG на мястото ѝ не остава „декодира се“.
  const refused = term.page.waitForEvent('console', { predicate: (m) => m.text().includes('terminal image not decoded'), timeout: 8_000 });
  await term.supa('showImage', ID, await term.page.evaluate(() => btoa('\x89PNG\r\n\x1a\n'.padEnd(60, '\x01'))), 20, 4);
  await refused;
  // Рамката трябва да е и в ново рисуване, не само в това при отказа.
  await term.write('\x1b[1;4HX');
  await waitFor(async () => (await term.at(3, 0)) === 'нищо', 'новото рисуване');
  assert.equal(await term.at(0, 1), 'рамка');
});

e2e('триене, което още чака изхода, не маха нова картинка със същото id', async (t) => {
  const term = await openTerminal(t);
  await term.write(`${imageRow(0, 8)}\r\n${imageRow(1, 8)}`);
  const png = await halves(term.page, 800, 400);
  await term.supa('showImage', ID, png, 8, 2);
  await waitFor(async () => (await term.at(1, 0)) === 'червено', 'първата');
  await term.page.evaluate(([id, b64, after]) => {
    window.supa.dropImage(id);
    window.supa.showImage(id, b64, 8, 2);
    window.supa.write(after);
  }, [ID, png, b64('\r\nслед')]);
  // Записът е в опашката след триенето: щом се вижда, и то е минало.
  await term.waitForText('след');
  await waitFor(async () => (await term.at(1, 0)) === 'червено', 'новата');
  await term.write('\x1b[2J');
  await waitFor(async () => (await term.at(1, 0)) === 'нищо', 'празният екран');
  await term.write(`\x1b[H${imageRow(0, 8)}\r\n${imageRow(1, 8)}`);
  await waitFor(async () => (await term.at(1, 0)) !== 'нищо', 'клетките пак');
  assert.equal(await term.at(1, 0), 'червено');
});

e2e('изтрита картинка остава, докато клетките ѝ са на екрана: новите може да са в следващия изход', async (t) => {
  const term = await openTerminal(t);
  const cells = `${imageRow(0, 8)}\r\n${imageRow(1, 8)}`;
  await term.supa('showImage', ID, await halves(term.page, 800, 400), 8, 2);
  await term.write(cells);
  await waitFor(async () => (await term.at(1, 0)) === 'червено', 'картинката');
  await term.supa('dropImage', ID);
  await term.write('\x1b[5;1HX');
  await term.waitForText('X');
  assert.equal(await term.at(1, 0), 'червено');
  await term.write('\x1b[2J');
  await waitFor(async () => (await term.at(1, 0)) === 'нищо', 'празният екран');
  await term.write(`\x1b[H${cells}`);
  await waitFor(async () => (await term.at(1, 0)) === 'рамка', 'данните ѝ ги няма');
});

e2e('изтритите, които още са на екрана, са до 24: излизат най-старите', async (t) => {
  const term = await openTerminal(t);
  const png = await halves(term.page, 800, 400);
  const ids = Array.from({ length: 26 }, (_, i) => 100 + i);
  // По една лява клетка от всяка картинка (2 × 1), една до друга.
  for (const id of ids) await term.supa('showImage', id, png, 2, 1);
  await term.write(ids.map((id) => `\x1b[38;5;${id}m${cell(0, 0)}`).join(''));
  await waitFor(async () => (await term.at(25, 0)) === 'червено', 'последната');
  for (const id of ids) await term.supa('dropImage', id);
  await term.write('\r\nкрай');
  await term.waitForText('край');
  assert.deepEqual(await Promise.all([0, 1, 2, 25].map((x) => term.at(x, 0))), ['рамка', 'рамка', 'червено', 'червено']);
});

e2e('номерата на клетка може да дойдат в следващия запис', async (t) => {
  const term = await openTerminal(t);
  // Две клетки: средата на първата е в червената половина, а не на границата ѝ със синята.
  await term.supa('showImage', 2 * 0x1000000 + 42, await halves(term.page, 800, 400), 2, 1);
  await term.write(`\x1b[38;5;42m${cell(0)}`);
  await waitFor(async () => (await term.at(0, 0)) === 'рамка', 'клетката без старши байт');
  await term.write(String.fromCodePoint(0xe0100));
  await term.write(String.fromCodePoint(0xe0102));
  await waitFor(async () => (await term.at(0, 0)) === 'червено', 'картинката');
});

e2e('клетка без номера ги взима от лявата, а id-то идва и от палитрата, и от третия знак', async (t) => {
  const term = await openTerminal(t);
  const png = await halves(term.page, 800, 400);
  await term.supa('showImage', 42, png, 8, 2);
  await term.supa('showImage', 2 * 0x1000000 + 42, png, 8, 2);
  await term.write(`\x1b[38;5;42m${cell(0)}${cell().repeat(7)}${OFF}\r\n\x1b[38;5;42m${cell(1)}${cell(1).repeat(7)}${OFF}\r\n`);
  await term.write(`\x1b[38;5;42m${cell(0, 0, 2)}${cell(0, 1)}${cell().repeat(6)}${OFF}\r\n\x1b[38;5;42m${cell(0, 0, 3)}`);
  await waitFor(async () => (await term.at(1, 0)) === 'червено' && (await term.at(1, 2)) === 'червено', 'двете картинки');
  assert.deepEqual([await term.at(6, 0), await term.at(1, 1), await term.at(6, 1), await term.at(6, 2)], ['синьо', 'червено', 'синьо', 'синьо']);
  assert.equal(await term.at(0, 3), 'рамка', 'друг старши байт е друга картинка');
});

e2e('при копиране пренесеният ред пази празното между текста и картинката', async (t) => {
  const term = await openTerminal(t);
  await term.write(`abc${imageRow(0, 37)}def`);
  await term.waitForText('def');
  assert.deepEqual(await term.told('text'), [`abc${' '.repeat(37)}def`]);
});

e2e('тап върху картинка я дава на приложението, а до нея — не', async (t) => {
  const term = await openTerminal(t);
  await term.supa('showImage', ID, await halves(term.page, 800, 400), 8, 2);
  await term.write(`горе\r\n  ${imageRow(0, 8)}\r\n  ${imageRow(1, 8)}\r\n\x1b[38;5;42m${cell(0, 0)}${OFF}`);
  await waitFor(async () => (await term.at(3, 1)) === 'червено', 'картинката');
  const tapped = () => term.page.evaluate(() => window.told.filter((m) => m[0] === 'tapImage').map((m) => m[1]));
  await term.tap(1, 1);
  await term.tap(10, 1);
  await term.tap(3, 0);
  assert.deepEqual(await tapped(), []);
  await term.tap(9, 2);
  const size = await term.page.evaluate(async (png) => {
    const image = new Image();
    image.src = `data:image/png;base64,${png}`;
    await image.decode();
    return [image.width, image.height];
  }, (await tapped())[0]);
  // Страницата държи картинката до 512 px.
  assert.deepEqual(size, [512, 256]);
  await term.tap(0, 3);
  assert.equal((await tapped())[1], '', 'без данни');
  // Вдясно от по-тесен терминал е празно, макар най-близката клетка да е картинка.
  await term.supa('fontSize', 8);
  await term.write(`\x1b[5;33H${imageRow(0, 8)}`);
  await waitFor(async () => (await term.at(33, 4)) === 'червено', 'картинката до края');
  await term.tap(45, 4);
  assert.equal((await tapped()).length, 2, 'извън терминала');
});

e2e('копирането и линковете виждат празно място вместо клетките', async (t) => {
  const term = await openTerminal(t);
  await term.write(`преди\r\n${imageRow(0, 4)}\r\n${imageRow(1, 4)} https://example.com/a\r\nслед`);
  await term.waitForText('след');
  assert.deepEqual(await term.told('text'), ['преди\n\n     https://example.com/a\nслед']);
  await term.supa('selectRange', 0, 1, 39, 3);
  await term.supa('copySelection');
  assert.deepEqual(await term.told('copy'), ['\n     https://example.com/a\nслед']);
  await term.tap(10, 2);
  assert.deepEqual(await term.told('tapText'), ['     https://example.com/a'.padEnd(40), 10]);
});
