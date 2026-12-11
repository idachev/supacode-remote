// „Mac-ове“ в истински браузър срещу mock-а с няколко Mac-а (нов relay): версията на Supacode
// (УА6) стои на реда на свързания Mac.
import assert from 'node:assert/strict';
import { join } from 'node:path';
import { openPage } from './helpers/browser.mjs';

const { page, e2e, saveKey } = await openPage({ mockOptions: { lan: false, env: { MOCK_SINGLE_HOST: '0', MOCK_OLD_RELAY: '0' } } });

e2e('„Mac-ове“: версията на Supacode е само на реда на свързания Mac', async () => {
  await saveKey();
  // Два Mac-а на линия и нищо записано: „Mac-ове“ се отваря сам (АН2).
  await page.locator('#hosts').waitFor({ state: 'visible' });
  await page.locator('.host-row', { hasText: 'Office Mac' }).click();
  await page.locator('.row-wt').first().waitFor();
  await page.locator('#host-name').click();
  const office = page.locator('.host-row', { hasText: 'Office Mac' });
  await office.locator('.app').waitFor();
  assert.equal(await office.locator('.app').textContent(), 'Supacode 0.0.0-mock (1)');
  assert.equal(await page.locator('.host-row', { hasText: 'Home Mac' }).locator('.app').count(), 0);
  if (process.env.SHOT_DIR) await page.locator('#hosts .dialog').screenshot({ path: join(process.env.SHOT_DIR, 'hosts-web.png') });
});
