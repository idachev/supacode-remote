// Картинка, която браузърът не чете (HEIC в Chrome), става JPEG със `sips` на macOS. Страницата после
// я смалява и кодира наново, както всяка друга.

import { execFile } from 'node:child_process';
import { mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { promisify } from 'node:util';

const run = promisify(execFile);

/** Снимка от телефон е до ~20 MB; над тавана заявката се прекъсва, без да се чете докрай. */
const MAX_SOURCE_BYTES = 64 * 1024 * 1024;
const SIPS = '/usr/bin/sips';
const SIPS_TIMEOUT_MS = 20_000;

/** JPEG байтовете; грешка, ако `sips` не чете файла или го няма (не е macOS). */
export async function toJpeg(bytes) {
  const dir = await mkdtemp(join(tmpdir(), 'supacode-web-image-'));
  try {
    const source = join(dir, 'source');
    const target = join(dir, 'target.jpg');
    await writeFile(source, bytes, { mode: 0o600 });
    await run(SIPS, ['-s', 'format', 'jpeg', source, '--out', target], { timeout: SIPS_TIMEOUT_MS });
    return await readFile(target);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
}

export async function readBody(req) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_SOURCE_BYTES) throw new Error('картинката е над тавана');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}
