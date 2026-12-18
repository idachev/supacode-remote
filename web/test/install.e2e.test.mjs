// Инсталирането като приложение: питаме самия Chrome какво му пречи.
import assert from 'node:assert/strict';
import { openPage } from './helpers/browser.mjs';

const { page, e2e, saveKey } = await openPage();

e2e('Chrome приема страницата за инсталиране, без service worker', async () => {
  await saveKey();
  const cdp = await page.context().newCDPSession(page);
  const { installabilityErrors } = await cdp.send('Page.getInstallabilityErrors');
  // Страницата в теста е в отделен профил като инкогнито, а там Chrome не инсталира нищо.
  assert.deepEqual(installabilityErrors.map((e) => e.errorId).filter((id) => id !== 'in-incognito'), []);
  const { errors, manifest } = await cdp.send('Page.getAppManifest');
  assert.deepEqual(errors, []);
  assert.equal(manifest.name, 'Supacode Remote');
});
