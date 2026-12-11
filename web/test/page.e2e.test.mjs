// Един терминал на страницата в истински браузър срещу mock-а с истински shell-ове: клавиши, полето за
// ред, clipboard, линкове. Байтовете, които стигат до Mac-а, се проверяват в лога на mock-а (hex).
import assert from 'node:assert/strict';
import { openPage } from './helpers/browser.mjs';
import { pause, waitFor } from './helpers/mock.mjs';

const { mock, page, e2e, worktree, openTab, waitLive, focusTerminal, typeInTerminal, saveKey, screenText, waitPath, inputsSince } =
  await openPage({
    // Докато Mac-ът е извън линия, тестът пише ред: под натоварване това иска време.
    mockOptions: { env: { MOCK_OFFLINE_MS: '5000' } },
    build: { sha: 'e2e1234', dirty: false, startedAt: '2026-11-20T05:04:23.000Z' },
  });

e2e('„Настройка“ с ключа, списъкът, LAN чипът и кой код върти уеб app-ът (УА14)', async () => {
  await saveKey();
  await page.locator('#setup').waitFor({ state: 'hidden' });
  await worktree('Remote access').waitFor();
  await waitPath('LAN');
  assert.equal(await page.locator('#host-name').textContent(), 'Mock Mac');
  await page.locator('#setup-button').click();
  assert.equal(await page.locator('#setup-version').textContent(), 'Уеб app e2e1234 · пуснат 2026-11-20 05:04 UTC');
  await page.locator('#setup-cancel').click();
  await page.locator('#setup').waitFor({ state: 'hidden' });
});

e2e('таб: клавишите стигат точно, xterm.js не отговаря на програмата', async () => {
  await worktree('Remote access').click();
  await openTab('claude');
  const from = mock.log().length;
  await typeInTerminal("printf '\\033[c\\033[6n\\033]11;?\\007'; echo e2e-$((6*7))");
  await waitFor(async () => (await screenText()).includes('e2e-42'), 'изпълнената команда');
  await pause(300);
  // Нито един ESC байт: въпросите DA, CPR и OSC 11 не получават отговор от браузъра.
  assert.ok(inputsSince(from, 'content-claude').every((hex) => !hex.includes('1b')));
  const keys = mock.log().length;
  await page.keyboard.press('ArrowUp');
  await page.keyboard.press('Control+c');
  await page.keyboard.press('Shift+Enter');
  await waitFor(() => inputsSince(keys, 'content-claude').length >= 3, 'три клавиша');
  assert.deepEqual(inputsSince(keys, 'content-claude'), ['1b5b41', '03', '1b0d']);
});

e2e('„Предложи“ само пълни полето, Esc не стига до агента, редът тръгва с Enter', async () => {
  const from = mock.log().length;
  await page.keyboard.press('Control+Meta+s');
  await page.locator('.suggestions .item', { hasText: 'git status' }).waitFor();
  await page.keyboard.press('Escape');
  assert.equal(await page.locator('#suggestions').isHidden(), true);
  await page.keyboard.press('Control+Meta+s');
  await page.locator('.suggestions .item', { hasText: 'ls -la' }).click();
  assert.equal(await page.locator('#line-input').inputValue(), 'ls -la');
  assert.deepEqual(inputsSince(from, 'content-claude'), []);
  await page.locator('#line-input').press('Enter');
  await waitFor(() => inputsSince(from, 'content-claude').length >= 2, 'текст и Enter');
  assert.deepEqual(inputsSince(from, 'content-claude'), [Buffer.from('ls -la').toString('hex'), '0d']);
});


e2e('OSC 52 от програмата копира в clipboard-а на браузъра (УА4)', async () => {
  await page.evaluate(() => navigator.clipboard.writeText('старо'));
  const b64 = Buffer.from('копирано от Mac-а', 'utf8').toString('base64');
  await typeInTerminal(`printf '\\033]52;c;%s\\007' ${b64}`);
  await waitFor(async () => (await page.evaluate(() => navigator.clipboard.readText())) === 'копирано от Mac-а', 'clipboard');
  // Въпрос за clipboard-а не получава отговор и не сменя нищо.
  const from = mock.log().length;
  await typeInTerminal(`printf '\\033]52;c;?\\007'`);
  await pause(500);
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), 'копирано от Mac-а');
  assert.ok(!/1b5d3532/.test(mock.log().slice(from)), 'отговор с OSC 52 към PTY-то');
});

e2e('Shift+стрелки местят маркираното, а копираното е без празното в началото и края (МК1, МК2)', async () => {
  await typeInTerminal("clear; printf '<%s>\\n' '  key-42  '");
  await waitFor(async () => (await screenText()).includes('<  key-42  >'), 'редът');
  const word = await pointOf('<  key-42', 4);
  await page.mouse.dblclick(word.x, word.y);
  const copied = async () => {
    await page.evaluate(() => document.execCommand('copy'));
    return page.evaluate(() => navigator.clipboard.readText());
  };
  assert.equal(await copied(), 'key-42');
  const from = mock.log().length;
  await page.keyboard.press('Shift+Alt+ArrowLeft');
  await page.keyboard.press('Shift+Alt+ArrowLeft');
  await page.keyboard.press('Shift+ArrowRight');
  await page.keyboard.press('Shift+ArrowRight');
  // Маркирано е „  key-42  “: празното около него не влиза в clipboard-а.
  assert.equal(await copied(), 'key-42');
  await page.keyboard.press('Shift+ArrowRight');
  assert.equal(await copied(), 'key-42  >');
  await page.keyboard.press('Shift+Alt+ArrowRight');
  await page.keyboard.press('Shift+Alt+ArrowRight');
  await page.keyboard.press('Shift+Alt+ArrowRight');
  assert.equal(await copied(), 'ey-42  >');
  await pause(300);
  assert.deepEqual(inputsSince(from, 'content-claude'), [], 'Shift+стрелка с маркирано не стига до PTY-то');
});

/** Средата на знака `offset` от първото срещане на `needle` в показаните редове на терминала. */
const pointOf = (needle, offset) => page.evaluate(({ needle, offset }) => {
  for (const row of document.querySelectorAll('.term-view:not([hidden]) .xterm-rows > div')) {
    let at = row.textContent.indexOf(needle);
    if (at < 0) continue;
    at += offset;
    const walker = document.createTreeWalker(row, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (at < node.length) {
        const range = document.createRange();
        range.setStart(node, at);
        range.setEnd(node, at + 1);
        const r = range.getBoundingClientRect();
        return { x: r.left + r.width / 2, y: r.top + r.height / 2 };
      }
      at -= node.length;
    }
  }
  return null;
}, { needle, offset });

/**
 * Клик като от човек: мишката идва от друг ред. xterm.js пази линковете на реда, над който е
 * мишката, докато тя не мине на друг ред — и след нов изход на същия ред.
 */
async function clickAt(point) {
  await page.mouse.move(point.x, point.y + 60);
  await page.mouse.move(point.x - 3, point.y);
  await page.mouse.move(point.x, point.y);
  await pause(100);
  await page.mouse.down();
  await page.mouse.up();
}

e2e('http/https адрес и OSC 8 линк в терминала се отварят с клик в нов таб', async () => {
  await page.evaluate(() => {
    window.opened = [];
    window.open = (...args) => { window.opened.push(args); return null; };
  });
  // Адресът се сглобява от printf, за да не е цял в командата на реда отгоре.
  await typeInTerminal("clear; printf 'виж https://relay.%s/e2e-link. и %s\\n' example.com край");
  await waitFor(async () => (await screenText()).includes('виж https://relay.example.com/e2e-link. и край'), 'адресът');
  await clickAt(await pointOf('виж https://relay.example.com', 10));
  await waitFor(async () => (await page.evaluate(() => window.opened.length)) === 1, 'отворен линк');
  assert.deepEqual(await page.evaluate(() => window.opened[0]),
    ['https://relay.example.com/e2e-link', '_blank', 'noopener,noreferrer']);
  // Нов изход на същия ред, докато мишката е на реда, но не върху адреса: xterm.js пази стария
  // отговор на provider-а за реда и после показва стария линк, но той не се отваря, защото адресът
  // вече не е там. (Мишка върху линка би накарала xterm.js да попита наново.)
  const old = await pointOf('виж https://relay.example.com', 10);
  await page.mouse.move(old.x + 500, old.y);
  await pause(100);
  await typeInTerminal("clear; printf 'обикновен текст без никакъв адрес в него\\n'");
  await waitFor(async () => (await screenText()).includes('обикновен текст без никакъв'), 'новият ред');
  await page.mouse.move(old.x, old.y);
  await pause(100);
  await page.mouse.down();
  await page.mouse.up();
  await pause(300);
  assert.equal(await page.evaluate(() => window.opened.length), 1);
  await typeInTerminal("clear; printf 'виж https://relay.%s/e2e-link. и %s\\n' example.com край");
  await waitFor(async () => (await screenText()).includes('виж https://relay.example.com/e2e-link. и край'), 'адресът пак');
  // Текст до адреса не отваря нищо.
  await clickAt(await pointOf('и край', 3));
  await pause(300);
  assert.equal(await page.evaluate(() => window.opened.length), 1);

  // OSC 8: текстът е друг, отваря се адресът от последователността; javascript: — нищо.
  await typeInTerminal("clear; printf '\\033]8;;https://relay.example.com/osc8\\033\\\\Документация\\033]8;;\\033\\\\ \\033]8;;javascript:alert(1)\\033\\\\Опасно\\033]8;;\\033\\\\\\n'");
  await waitFor(async () => (await screenText()).includes('Документация Опасно'), 'OSC 8 линковете');
  await clickAt(await pointOf('Документация Опасно', 2));
  await waitFor(async () => (await page.evaluate(() => window.opened.length)) === 2, 'отворен OSC 8 линк');
  assert.equal(await page.evaluate(() => window.opened[1][0]), 'https://relay.example.com/osc8');
  await clickAt(await pointOf('Документация Опасно', 15));
  await pause(300);
  assert.equal(await page.evaluate(() => window.opened.length), 2);

  // Claude Code чупи дълъг адрес на два реда сам (не е пренос на xterm.js), но двете части носят
  // пълния адрес в OSC 8: отваря се целият, не първата част от текста.
  const full = 'https://relay.example.com/long/first-second';
  await typeInTerminal(`clear; printf '\\033]8;;${full}\\033\\\\https://relay.example.com/long/first-\\033]8;;\\033\\\\\\n\\033]8;;${full}\\033\\\\second\\033]8;;\\033\\\\ край\\n'`);
  await waitFor(async () => (await screenText()).includes('second край'), 'адресът на два реда');
  await clickAt(await pointOf('https://relay.example.com/long/first-', 10));
  await waitFor(async () => (await page.evaluate(() => window.opened.length)) === 3, 'първата част');
  await clickAt(await pointOf('second край', 2));
  await waitFor(async () => (await page.evaluate(() => window.opened.length)) === 4, 'втората част');
  assert.deepEqual(await page.evaluate(() => window.opened.slice(2).map((o) => o[0])), [full, full]);
});

e2e('програма, която следи мишката: обикновеният клик е неин, линкът се отваря с ⌘+клик (ЛК1)', async () => {
  await page.evaluate(() => { window.opened = []; });
  // `cat` поема mouse report-ите, за да не стигнат до реда на shell-а.
  await typeInTerminal("clear; printf '\\033[?1000h\\033[?1006hвиж https://relay.%s/mouse\\n' example.com; cat > /dev/null");
  await waitFor(async () => (await screenText()).includes('виж https://relay.example.com/mouse'), 'адресът');
  const from = mock.log().length;
  await clickAt(await pointOf('виж https://relay.example.com', 10));
  await waitFor(() => /text: '\\u001b\[<0;/.test(mock.log().slice(from)), 'кликът при програмата');
  await pause(300);
  assert.equal(await page.evaluate(() => window.opened.length), 0);
  await page.keyboard.down('Meta');
  await clickAt(await pointOf('виж https://relay.example.com', 10));
  await page.keyboard.up('Meta');
  await waitFor(async () => (await page.evaluate(() => window.opened.length)) === 1, '⌘+клик');
  assert.equal(await page.evaluate(() => window.opened[0][0]), 'https://relay.example.com/mouse');
  await focusTerminal();
  await page.keyboard.press('Control+c');
  await typeInTerminal("printf '\\033[?1006l\\033[?1000l'; clear");
});

// Докато табът не е на живо (тук Mac-ът е изчезнал), редът не се праща, остава в полето и
// страницата казва защо.
e2e('ред без връзка с таба остава в полето със съобщение', async () => {
  await waitLive();
  // При LAN `mock-offline` спира само relay-а: първо пътят минава на relay.
  await typeInTerminal('mock-lan-off');
  await waitPath('Relay');
  await waitLive();
  await typeInTerminal('mock-offline');
  await page.waitForFunction(() => !document.getElementById('term-status').hidden, null, { timeout: 5_000 });
  const from = mock.log().length;
  await page.locator('#line-input').fill('echo kl5');
  await page.locator('#line-input').press('Enter');
  assert.equal(await page.locator('#line-input').inputValue(), 'echo kl5');
  assert.equal(await page.locator('#toast').textContent(), 'Терминалът не е свързан — редът не е изпратен');
  await page.waitForFunction(() => document.getElementById('term-status').hidden, null, { timeout: 15_000 });
  assert.deepEqual(inputsSince(from, 'content-claude'), []);
  await page.locator('#line-input').fill('');
  await typeInTerminal('mock-lan-on');
  await waitPath('LAN');
  await waitLive();
});
