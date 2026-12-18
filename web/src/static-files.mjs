// Файловете на страницата, прочетени веднъж — при пускане на сървъра. Страницата и сървърът говорят свой
// протокол: четена от диска, нова страница би дошла при стар сървър (обновен checkout) и би се счупила.

import { readdirSync, readFileSync } from 'node:fs';
import { dirname, extname, join, relative, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const WEB_DIR = join(dirname(fileURLToPath(import.meta.url)), '..');
const PUBLIC_DIR = join(WEB_DIR, 'public');
const XTERM_DIR = join(WEB_DIR, 'node_modules', '@xterm', 'xterm');

const VENDOR = {
  '/vendor/xterm.js': join(XTERM_DIR, 'lib', 'xterm.js'),
  '/vendor/xterm.css': join(XTERM_DIR, 'css', 'xterm.css'),
  // Рисуването на картинките е едно за Android и уеб.
  '/vendor/terminal-images.js': join(WEB_DIR, '..', 'app', 'src', 'main', 'assets', 'terminal', 'terminal-images.js'),
};

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
};

function publicFiles() {
  return readdirSync(PUBLIC_DIR, { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile() && extname(entry.name) in MIME)
    .map((entry) => join(entry.parentPath, entry.name))
    .map((file) => [`/${relative(PUBLIC_DIR, file).split(sep).join('/')}`, file]);
}

/** Път от URL-а → `{type, body}`. Друго сървърът не дава. */
export function loadStaticFiles() {
  const files = new Map([...publicFiles(), ...Object.entries(VENDOR)]
    .map(([path, file]) => [path, { type: MIME[extname(file)], body: readFileSync(file) }]));
  files.set('/', files.get('/index.html'));
  return files;
}
