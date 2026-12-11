// Табовете и worktree-тата на страницата в истински браузър срещу mock-а: размер, известия, живи
// терминали, нов и изтрит worktree.
import assert from 'node:assert/strict';
import { mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { openPage } from './helpers/browser.mjs';
import { pause, waitFor } from './helpers/mock.mjs';
import { RESIZE_REPLY_MS } from '../public/resize-feedback.js';

const { mock, app, page, e2e, tab, worktree, openTab, waitLive, focusTerminal, typeInTerminal, saveKey, screenText, rowCount, waitPath, waitUrl, inputsSince } =
  await openPage();

const toastText = () => page.locator('#toast').textContent();

e2e('Ctrl+⌘+↓ сменя таба, нов таб тръгва с размера на прозореца', async () => {
  await saveKey();
  await worktree('Remote access').click();
  await openTab('claude');
  await waitPath('LAN');
  await waitLive();
  await focusTerminal();
  await page.keyboard.press('Control+Meta+ArrowDown');
  await waitUrl(/#c=content-codex$/);
  await waitLive();
  const from = mock.log().length;
  await page.locator('.new-tab').click();
  await waitUrl(/#c=content-new-\d+$/);
  await waitLive();
  const line = mock.log().slice(from).split('\n').find((l) => l.includes('tab opened,') && l.includes('worktree: wt-remote,'));
  const [, cols, rows] = /cols: (\d+), rows: (\d+)$/.exec(line);
  // При 14 px в 1400 × 850 влизат над 100 колони и над 30 реда, не 120 × 40 по подразбиране.
  assert.ok(Number(cols) > 100 && Number(cols) !== 120, `cols ${cols}`);
  assert.ok(Number(rows) > 30 && Number(rows) !== 40, `rows ${rows}`);
});

e2e('„Размер по този екран“ сменя таба на Mac-а, шрифтът се вписва в новия размер', async () => {
  // Табът codex е с размера на Mac-а (120 × 40): шрифтът е вписан, не 14 px.
  await openTab('codex review');
  const fontPx = () => page.evaluate(() => parseFloat(getComputedStyle(document.querySelector('.term-view:not([hidden]) .xterm-rows')).fontSize));
  assert.ok(Math.abs((await fontPx()) - 14) >= 0.5, `шрифт ${await fontPx()}`);
  const from = mock.log().length;
  await page.locator('#fit-button').click();
  const resized = /resize applied, .*content: content-codex, .*cols: (\d+), rows: (\d+)/;
  await waitFor(() => resized.test(mock.log().slice(from)), 'resize в mock-а');
  const [, cols, rows] = resized.exec(mock.log().slice(from));
  assert.notDeepEqual([Number(cols), Number(rows)], [120, 40]);
  // Потребителят вижда отговора на Mac-а, а второ натискане казва, че размерът вече е такъв.
  // Отговорът на Mac-а носи и версията на Supacode там.
  await waitFor(async () => (await toastText()) === `Mac-ът смени таба на ${cols} × ${rows} · Supacode 0.0.0-mock (1)`, 'съобщение за отговора');
  assert.equal(await page.locator('#host-name').getAttribute('title'), 'Supacode 0.0.0-mock (1)');
  // Мрежата е сметната при 14 px; дошлият `size` вписва шрифта наново: малко над 14 px.
  await waitFor(async () => (await rowCount()) === Number(rows), 'редовете на страницата са поисканите');
  await waitFor(async () => { const f = await fontPx(); return f >= 14 && f < 15; }, 'шрифтът е между 14 и 15 px');
  // Целият терминал влиза в мястото.
  const fits = await page.evaluate(() => {
    const screen = document.querySelector('.term-view:not([hidden]) .xterm-screen').getBoundingClientRect();
    const area = document.getElementById('term-area').getBoundingClientRect();
    return screen.width <= area.width && screen.height <= area.height;
  });
  assert.equal(fits, true);
  await page.locator('#fit-button').click();
  await waitFor(async () => (await toastText()) === `Табът вече е ${cols} × ${rows}`, 'същият размер');
  // Shell-ът на Mac-а вижда поискания размер.
  await typeInTerminal('stty size');
  await waitFor(async () => (await screenText()).includes(`${rows} ${cols}`), 'stty size');
  // Mac-ът връща своя размер (тук: mock-resize) — шрифтът пак се вписва.
  await typeInTerminal('mock-resize');
  await waitFor(async () => (await rowCount()) === 30, 'размерът на Mac-а');
});

e2e('„Размер по този екран“: отказ от Mac-а се казва веднага, без „не отговори“ после', async () => {
  // След предишния тест табът е 100 × 30 (mock-resize), а при 14 px тук влиза друг размер.
  await waitFor(async () => (await rowCount()) === 30, 'табът е 100 × 30');
  const sent = mock.log().length;
  await typeInTerminal('mock-resize-fail');
  const failHex = Buffer.from('mock-resize-fail\r').toString('hex');
  await waitFor(() => inputsSince(sent, 'content-codex').join('').includes(failHex), 'mock-resize-fail в mock-а');
  await page.locator('#fit-button').click();
  const failed = 'Размерът не се смени: terminal did not start · Supacode 0.0.0-mock (1)';
  await waitFor(async () => (await toastText()) === failed, 'съобщение за отказа');
  // Отговорът е дошъл: след срока за `size` не идва „Mac-ът не отговори“.
  await pause(RESIZE_REPLY_MS + 500);
  assert.equal(await toastText(), failed);
  const okSent = mock.log().length;
  await typeInTerminal('mock-resize-ok');
  const okHex = Buffer.from('mock-resize-ok\r').toString('hex');
  await waitFor(() => inputsSince(okSent, 'content-codex').join('').includes(okHex), 'mock-resize-ok в mock-а');
  const from = mock.log().length;
  await page.locator('#fit-button').click();
  await waitFor(async () => /^Mac-ът смени таба на \d+ × \d+ · /.test(await toastText()), 'resize пак минава');
  assert.ok(/resize applied, .*content: content-codex,/.test(mock.log().slice(from)));
});

e2e('„агент чака“: известие при преход, когато страницата не е пред очите (УА2)', async () => {
  // Chrome без прозорец не показва известия: записваме ги и казваме, че прозорецът не е на фокус.
  await page.evaluate(() => {
    window.notes = [];
    window.Notification = class {
      static permission = 'granted';
      static requestPermission = async () => 'granted';
      constructor(title, options) { Object.assign(this, { title, ...options }); window.notes.push(this); }
      close() {}
    };
    document.hasFocus = () => false;
  });
  await page.locator('#setup-button').click();
  await page.locator('#setup-notify').check();
  await page.locator('#setup-cancel').click();
  await openTab('codex review');
  await typeInTerminal('mock-await');
  await waitFor(async () => (await page.evaluate(() => window.notes.length)) === 1, 'едно известие');
  const note = await page.evaluate(() => ({ title: window.notes[0].title, body: window.notes[0].body }));
  assert.equal(note.title, 'Агент чака вход');
  assert.match(note.body, /codex review$/);
  // Щракване по известието отваря таба.
  await openTab('claude');
  await page.evaluate(() => window.notes[0].onclick());
  await waitUrl(/#c=content-codex$/);
  await waitLive();
  await typeInTerminal('mock-busy');
});

// ---- живи терминали: смяната на таб е без мрежа ----

/** Има ли в лога на mock-а след `from` attach за този таб (по relay-а или по LAN). */
const attachSince = (from, contentId) => new RegExp(`type: attach,.*"contentId":"${contentId}"`).test(mock.log().slice(from));

e2e('A → B → A връща същия екран без нов attach', async () => {
  await openTab('claude');
  // `%s`: редът на командата не съдържа маркера, само изходът.
  await typeInTerminal("clear; printf 'маркер-%s\\n' A");
  await waitFor(async () => (await screenText()).includes('маркер-A'), 'маркерът в A');
  await openTab('codex review');
  assert.ok(!(await screenText()).includes('маркер-A'), 'B показва своя екран');
  const from = mock.log().length;
  await tab('claude').click();
  // Веднага, без чакане на `attached`: терминалът на A е същият, xterm.js само го рисува в
  // следващия кадър.
  assert.equal(await page.locator('#term-status').isHidden(), true);
  await waitFor(async () => (await screenText()).includes('маркер-A'), 'екранът на A', 500);
  await pause(300);
  assert.equal(attachSince(from, 'content-claude'), false);
  assert.equal(await page.locator('.term-view').count() >= 3, true, 'празният и двата таба');
});

e2e('A → B → A пази скрола в историята', async () => {
  const firstRow = () => page.evaluate(() => document.querySelector('.term-view:not([hidden]) .xterm-rows > div')?.textContent.trim());
  await typeInTerminal('clear; seq 1 300');
  await waitFor(async () => /^300$/m.test(await screenText()), 'seq до края');
  const bottom = await firstRow();
  const area = await page.locator('#term-area').boundingBox();
  await page.mouse.move(area.x + area.width / 2, area.y + area.height / 2);
  await page.mouse.wheel(0, -1200);
  await waitFor(async () => (await firstRow()) !== bottom, 'скрол нагоре');
  await pause(200);
  const scrolled = await firstRow();
  await openTab('codex review');
  await tab('claude').click();
  await waitFor(async () => (await firstRow()) === scrolled, `същият скрол (${scrolled})`, 1_000);
});

e2e('изходът на скрит таб стига до него', async () => {
  // Shell-ът чака файл: изходът идва чак след като табът е скрит.
  const ready = join(await mkdtemp(join(tmpdir(), 'supacode-web-e2e-')), 'ready');
  await typeInTerminal(`clear; until [ -e ${ready} ]; do sleep 0.1; done; printf 'късно-%s\\n' A`);
  await openTab('codex review');
  let sent = '';
  app.host.on('message', (m) => { if (m.t === 'out' && m.contentId === 'content-claude') sent += Buffer.from(m.b64, 'base64'); });
  await writeFile(ready, '');
  await waitFor(() => sent.includes('късно-A'), 'изходът, пратен към страницата');
  await pause(200);
  assert.ok(!(await screenText()).includes('късно-A'));
  await tab('claude').click();
  await waitFor(async () => (await screenText()).includes('късно-A'), 'изходът на A, докато беше скрит', 1_000);
});

e2e('вход отива само във видимия таб', async () => {
  await openTab('codex review');
  const from = mock.log().length;
  await typeInTerminal('echo samo-$((2*4))');
  await waitFor(async () => (await screenText()).includes('samo-8'), 'ехото в B');
  assert.ok(inputsSince(from, 'content-codex').length > 0);
  assert.deepEqual(inputsSince(from, 'content-claude'), []);
});

e2e('над тавана най-отдавна видяният терминал изчезва от страницата', async () => {
  const terminalOf = (contentId) => page.locator(`.term-view[data-content-id="${contentId}"]`).count();
  app.host.keptLimit = 2;
  try {
    await openTab('claude');
    await openTab('codex review');
    assert.equal(await terminalOf('content-claude'), 1);
    // Третият таб на worktree-то (новият от теста с Ctrl+⌘+↓).
    await page.keyboard.press('Control+Meta+ArrowDown');
    await waitUrl(/#c=content-new-\d+$/);
    await waitLive();
    await waitFor(async () => (await terminalOf('content-claude')) === 0, 'терминалът на A е махнат');
    assert.equal(await terminalOf('content-codex'), 1);
    // Празният и двата живи.
    assert.equal(await page.locator('.term-view').count(), 3);
    // Следващите тестове чакат адрес `#c=content-new-…` от свой нов таб: тук се връщаме на codex.
    await openTab('codex review');
  } finally {
    app.host.keptLimit = 8;
  }
});

e2e('презареждане отваря същия таб наново', async () => {
  const url = page.url();
  await page.reload();
  await waitLive();
  assert.equal(page.url(), url);
  assert.equal(await page.locator('.tab.open').count(), 1);
});

e2e('„+“ на repository-то: подсказки, грешка от Mac-а в диалога, после новият worktree с отворен таб (ЗД11)', async () => {
  // notes-app е папка: Mac-ът казва `canCreateWorktree: false` и бутон няма.
  assert.equal(await page.locator('.row-repo', { hasText: 'notes-app' }).locator('.repo-new').count(), 0);
  await page.locator('.row-repo', { hasText: 'supacode' }).locator('.repo-new').click();
  assert.equal(await page.locator('#worktree-title').textContent(), 'Нов worktree в supacode');
  assert.ok(await page.locator('#worktree-create').isDisabled(), 'празно име');
  await page.locator('#worktree-name').fill('a b');
  assert.equal(await page.locator('#worktree-hint').textContent(), 'Без интервали в името');
  assert.ok(await page.locator('#worktree-create').isDisabled());
  await page.locator('#worktree-name').fill('Resume-Picker');
  assert.match(await page.locator('#worktree-hint').textContent(), /Вече има/);
  // Грешка от git на Mac-а: остава в диалога с името, без тост.
  await page.locator('#worktree-name').fill('mock-fail-e2e');
  await page.locator('#worktree-create').click();
  await page.locator('#worktree-error').waitFor({ state: 'visible', timeout: 5_000 });
  assert.match(await page.locator('#worktree-error').textContent(), /mock git failure/);
  assert.equal(await page.locator('#worktree-name').inputValue(), 'mock-fail-e2e');
  await page.locator('#worktree-name').fill('wt-e2e');
  await page.locator('#worktree-name').press('Enter');
  await waitUrl(/#c=content-new-\d+$/);
  await waitLive();
  assert.ok(await page.locator('#worktree').isHidden());
  await worktree('wt-e2e').waitFor({ timeout: 6_000 });
  assert.equal(await page.locator('.tab.open').count(), 1);
});

e2e('🗑 на worktree-то: потвърждение с текста на собственика, после го няма; ⟳ опреснява (ЗД13)', async () => {
  assert.ok(await page.locator('#refresh-button').isVisible());
  // Основният worktree не се трие: бутон няма.
  assert.equal(await worktree('main').first().locator('.wt-delete').count(), 0);
  const row = worktree('wt-e2e');
  await row.locator('.wt-delete').click();
  assert.equal(await page.locator('#confirm-delete-text').textContent(),
    'Изтрий worktree wt-e2e в supacode? Папката и терминалите му се затварят; branch-ът остава.');
  await page.locator('#confirm-delete-ok').click();
  await row.locator('.deleting').waitFor({ timeout: 3_000 });
  await row.waitFor({ state: 'detached', timeout: 6_000 });
  // Отвореният таб беше в него: терминалът е затворен.
  assert.ok(!page.url().includes('#c='));
  await page.locator('#refresh-button').click();
  await waitFor(async () => !(await page.locator('#refresh-button').isDisabled()), 'опреснено', 3_000);
});
