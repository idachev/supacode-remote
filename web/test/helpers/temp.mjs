// Временна папка на тест. Трие се в самия край на процеса: сървърът и mock-ът може да пишат в нея, докато се затварят.
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

export function tempDir(name) {
  const dir = mkdtempSync(join(tmpdir(), `supacode-web-${name}-`));
  process.on('exit', () => rmSync(dir, { recursive: true, force: true }));
  return dir;
}
