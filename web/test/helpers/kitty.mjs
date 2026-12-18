// Поток като този на Claude Code под Ghostty: картинка на части и клетките ѝ.

/** Началото на PNG с този размер; тялото не е истинско — декодира го само страницата. */
export function pngBytes({ width = 24, height = 16, body = 60 } = {}) {
  const head = Buffer.alloc(24);
  Buffer.from('\x89PNG\r\n\x1a\n', 'latin1').copy(head);
  head.writeUInt32BE(13, 8);
  head.write('IHDR', 12, 'latin1');
  head.writeUInt32BE(width, 16);
  head.writeUInt32BE(height, 20);
  return Buffer.concat([head, Buffer.alloc(body)]);
}

export const png = (size) => pngBytes(size).toString('base64');

export const command = (control) => `\x1b_G${control}\x1b\\`;

/** Командите за картинка `id`: първата с ключовете, останалите само с `m` и `q`. */
export function transmit(id, data, keys = `a=T,U=1,q=2,f=100,i=${id},c=24,r=8,p=1`, part = 32) {
  const parts = [];
  for (let at = 0; at < data.length; at += part) parts.push(data.slice(at, at + part));
  return parts.map((chunk, i) => {
    const more = i < parts.length - 1 ? 1 : 0;
    return command(`${i === 0 ? `${keys},m=${more}` : `m=${more},q=2`};${chunk}`);
  }).join('');
}

/** Клетка с тези комбиниращи знаци. */
export const cell = (...marks) => String.fromCodePoint(0x10eeee, ...marks);

/** Невидимата клетка за xterm.js с тези номера. */
export const hiddenCell = (...marks) => String.fromCodePoint(0xa0, 0xe0001, ...marks.map((m) => (m < 240 ? 0xe0100 + m : 0xe0020 + m - 240)));
