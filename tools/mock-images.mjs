// `image.paste`: както Mac-ът записва картинката във файл и пише пътя му в терминала — в bracketed
// paste при таб с агент, иначе като обикновен текст. Папката е временна и се трие при изход.

import { randomUUID } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { send } from './mock-clients.mjs';
import { log } from './mock-log.mjs';

const MAX_IMAGE_BYTES = 2 * 1024 * 1024;

let directory = null;

function imageDirectory() {
  if (!directory) {
    directory = mkdtempSync(join(tmpdir(), 'supacode-mock-images-'));
    process.once('exit', () => rmSync(directory, { recursive: true, force: true }));
  }
  return directory;
}

/** Видът по първите байтове, както на Mac-а: клиентът не праща нито име, нито тип. */
function imageExtension(bytes) {
  const ascii = (from, to) => bytes.subarray(from, to).toString('latin1');
  if (bytes.subarray(0, 3).equals(Buffer.from([0xff, 0xd8, 0xff]))) return 'jpg';
  if (ascii(0, 8) === '\x89PNG\r\n\x1a\n') return 'png';
  if (ascii(0, 4) === 'GIF8') return 'gif';
  if (ascii(0, 4) === 'RIFF' && ascii(8, 12) === 'WEBP') return 'webp';
  return null;
}

/** Причината картинката да не стигне до терминала: `[code, message]` с текстовете на Mac-а, или `null`. */
function refusal({ client, session, tab, bytes }) {
  if (bytes.length === 0) return ['image_invalid', 'image.paste needs base64 b64'];
  if (bytes.length > MAX_IMAGE_BYTES) return ['image_invalid', 'the image is larger than 2 MiB'];
  if (!imageExtension(bytes)) return ['image_invalid', 'the image must be PNG, JPEG, GIF or WebP'];
  if (!session || !client.attachments.has(session.contentId)) return ['image_unavailable', 'terminal not attached'];
  if (tab?.readOnly) return ['image_unavailable', 'this terminal is read-only'];
  if (session.imageMode === 'fail') return ['image_failed', 'the image could not be saved on the Mac'];
  return null;
}

export function pasteImage(c, host, msg) {
  const session = host.sessions.get(msg.contentId);
  const tab = host.repos.flatMap((r) => r.worktrees.flatMap((w) => w.tabs)).find((t) => t.contentId === msg.contentId);
  const bytes = Buffer.from(typeof msg.b64 === 'string' ? msg.b64 : '', 'base64');
  const refused = refusal({ client: c, session, tab, bytes });
  if (refused) {
    const [code, message] = refused;
    log('image refused', { host: host.id, content: msg.contentId ?? null, code, bytes: bytes.length });
    send(c, { t: 'error', id: msg.id ?? null, code, message, contentId: msg.contentId });
    return;
  }
  const path = join(imageDirectory(), `${randomUUID()}.${imageExtension(bytes)}`);
  writeFileSync(path, bytes, { mode: 0o600 });
  const bracketed = tab?.agents?.length > 0;
  session.proc.write(Buffer.from(bracketed ? `\x1b[200~${path}\x1b[201~` : path));
  log('image pasted', { host: host.id, content: msg.contentId, client: c.id, lan: c.lan, bracketed, bytes: bytes.length, path });
  if (session.imageMode !== 'silent') send(c, { t: 'image.paste', id: msg.id ?? null, contentId: msg.contentId });
}
