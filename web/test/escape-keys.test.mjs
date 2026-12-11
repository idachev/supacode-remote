import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EscapeKeys } from '../src/escape-keys.mjs';

const utf8 = (text) => Buffer.from(text, 'utf8').toString('binary');

/** Случаите `[какво, [вход, към Mac-а, действия]…]` — по едно за всяко парче от stdin. */
const assertFed = (cases) => {
  for (const [what, ...chunks] of cases) {
    const keys = new EscapeKeys();
    const fed = chunks.map(([input]) => {
      const { forward, actions } = keys.feed(Buffer.from(input, 'binary'));
      return [input, forward.toString('binary'), actions];
    });
    assert.deepEqual(fed, chunks, what);
  }
};

test('обикновеният вход минава', () => assertFed([
  ['байтове', ['ls\r', 'ls\r', []]],
  ['стрелка', ['\x1b[A', '\x1b[A', []]],
  ['самотен Esc минава веднага', ['\x1b', '\x1b', []]],
  ['кирилица', [utf8('жq'), utf8('жq'), []]],
  ['последователност на две парчета, която не е Ctrl+]', ['\x1b[9', '', []], ['9~', '\x1b[99~', []]],
]));

test('Ctrl+] и клавиш след него са за програмата, не за Mac-а', () => assertFed([
  ['r иска resize', ['a\x1dr', 'a', ['resize']]],
  ['q иска изход', ['\x1dq', '', ['quit']]],
  // Ревю F4: нищо след изхода не стига до Mac-а.
  ['входът след изхода се изхвърля', ['\x1dqrm\r', '', ['quit']]],
  ['двоен Ctrl+] праща един 0x1d', ['\x1d\x1d', '\x1d', []]],
  ['друг клавиш се изхвърля', ['\x1dxb', 'b', []]],
  ['на две парчета', ['\x1d', '', []], ['r', '', ['resize']]],
  ['kitty форма', ['\x1b[93;5u\x1b[114u', '', ['resize']]],
  ['kitty форма на двоен Ctrl+]', ['\x1b[93;5u\x1b[93;5u', '\x1d', []]],
  ['kitty клавиш след Ctrl+] се изхвърля цял', ['\x1d\x1b[97;5ub', 'b', []]],
  // Ревю F3: kitty форма, разделена между две събития на stdin.
  ['kitty на парчета', ['\x1b[93;', '', []], ['5u', '', []], ['q', '', ['quit']]],
]));
