// Страницата в истински браузър: mock, локалният сървър и Chrome без прозорец. Иска инсталиран
// Google Chrome; без него тестовете се прескачат.
import { after, test } from 'node:test';
import { mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { createServer } from '../../src/http-server.mjs';
import { startMock, waitFor } from './mock.mjs';

/** Общите mock, сървър и страница на тестовия файл; затварят се в края му. `e2e` е `test` върху тях. */
export async function openPage({ mockOptions, ...serverOptions } = {}) {
  // Всяко се затваря поотделно: ако следващото не тръгне, отвореното не бива да държи `npm test`.
  const mock = await startMock(mockOptions);
  after(() => mock.stop());
  const app = createServer({
    port: 0,
    configDir: await mkdtemp(join(tmpdir(), 'supacode-web-e2e-')),
    // Както при `connectHost`: пътят се връща на LAN бързо, а не след 10 s.
    relayTiming: { lanRetryFirstMs: 300, lanRetryMaxMs: 600 },
    ...serverOptions,
  });
  after(() => app.close());
  const base = `http://localhost:${await app.listen()}`;
  const browser = await chromium.launch({ channel: 'chrome', headless: true }).catch(() => null);
  after(() => browser?.close());
  const page = await browser?.newPage({ viewport: { width: 1400, height: 850 } });
  await page?.context().grantPermissions(['clipboard-read', 'clipboard-write', 'notifications'], { origin: base });
  const e2e = (name, fn) => test(name, { skip: !browser && 'няма Google Chrome' }, fn);
  return { mock, app, page, e2e, ...pageActions({ mock, page, base }) };
}

/** Какво прави потребителят и какво вижда. */
function pageActions({ mock, page, base }) {
  const visible = '.term-view:not([hidden])';
  const tab = (title) => page.locator('.tab', { hasText: title });
  const worktree = (name) => page.locator('.row-wt', { hasText: name });
  const waitLive = () => page.waitForFunction(() => document.getElementById('term-status').hidden, null, { timeout: 8_000 });
  return {
    tab, worktree, waitLive,
    focusTerminal: () => page.locator(`${visible} .xterm-helper-textarea`).focus(),
    async typeInTerminal(text) {
      await page.locator(`${visible} .xterm-helper-textarea`).focus();
      await page.keyboard.type(text);
      await page.keyboard.press('Enter');
    },
    async openTab(title) {
      await tab(title).click();
      await waitLive();
    },
    /** Отваря страницата и записва ключа в „Настройка“. */
    async saveKey() {
      await page.goto(base);
      await page.locator('#setup-key').fill(mock.connectionKey);
      await page.locator('#setup-save').click();
    },
    screenText: () => page.evaluate((v) => [...document.querySelectorAll(`${v} .xterm-rows > div`)].map((d) => d.textContent).join('\n'), visible),
    rowCount: () => page.evaluate((v) => document.querySelectorAll(`${v} .xterm-rows > div`).length, visible),
    waitPath: (path) => waitFor(async () => (await page.locator('#path-chip').textContent()) === path, `чип ${path}`, 20_000),
    waitUrl: (pattern) => waitFor(() => pattern.test(page.url()), `адрес ${pattern}`),
    /** Входът към даден таб от лога на mock-а след позиция `from`, като hex. */
    inputsSince: (from, contentId) => mock.log().slice(from).split('\n')
      .filter((l) => l.includes('input received,') && l.includes(`content: ${contentId},`))
      .map((l) => /hex: ([0-9a-f]*)/.exec(l)[1]),
  };
}
