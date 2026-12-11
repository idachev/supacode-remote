// Въпросите към терминала се махат от изхода на Mac-а: на тях вече е отговорил Ghostty там, а
// локалният Ghostty иначе би пратил втори отговор в PTY-то (виж дизайна на `attach`).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { MAX_PENDING, QueryFilter } from '../src/query-filter.mjs';

const run = (...chunks) => {
  const f = new QueryFilter();
  return Buffer.concat(chunks.map((c) => f.push(Buffer.from(c, 'binary')))).toString('binary');
};

/** Случаите `[какво, вход, очакван изход]`; вход от няколко парчета е масив. */
const assertFiltered = (cases) => {
  for (const [what, input, expected] of cases) assert.equal(run(...[input].flat()), expected, what);
};

test('въпросите се махат', () => assertFiltered([
  ['DA1, DA2, DA3', 'x\x1b[c\x1b[0c\x1b[>c\x1b[=cy', 'xy'],
  ['DSR и DECDSR', '\x1b[5n\x1b[6n\x1b[?6n', ''],
  ['DECRQM и частният DECRQM', '\x1b[4$p\x1b[?2004$p', ''],
  ['XTVERSION', '\x1b[>0q', ''],
  ['всички CSI t', '\x1b[14t\x1b[8;40;120t', ''],
  ['kitty въпросът, push и pop минават', '\x1b[?u\x1b[>1u\x1b[<u', '\x1b[>1u\x1b[<u'],
  ['DECRQSS и XTGETTCAP', '\x1bP$qm\x1b\\\x1bP+q544e\x1b\\', ''],
  ['OSC 4/10/11/12 с ?', '\x1b]11;?\x07\x1b]10;?\x1b\\\x1b]4;1;?\x07\x1b]12;?\x07', ''],
  ['четенето на clipboard-а с OSC 52', '\x1b]52;c;?\x07a\x1b]52;;?\x1b\\b', 'ab'],
  ['DECID (ESC Z), back-tab минава', 'a\x1bZb\x1b[Z', 'ab\x1b[Z'],
  ['след двоен ESC', 'a\x1b\x1b[cb', 'ab'],
  ['OSC 3008 (агентът на Supacode) с BEL', 'a\x1b]3008;start=1;agent=claude\x07b', 'ab'],
  ['OSC 3008 с ESC \\', 'a\x1b]3008;end=1\x1b\\b', 'ab'],
  ['OSC 3008 без параметри', 'a\x1b]3008\x07b', 'ab'],
  ['CSI на две парчета', ['a\x1b[', '6nb'], 'ab'],
  ['ESC в края на парчето чака следващото', ['a\x1b', '[cb'], 'ab'],
  ['OSC на две парчета', ['\x1b]11', ';?\x07z'], 'z'],
  ['OSC 3008 на две парчета', ['a\x1b]30', '08;start=1\x07b'], 'ab'],
]));

const title = Buffer.from('\x1b]2;заглавие\x07', 'utf8').toString('binary');

test('всичко друго минава', () => assertFiltered([
  ['текст и цветове', 'a\x1b[31mb\x1b[0m', 'a\x1b[31mb\x1b[0m'],
  ['заглавието', title, title],
  ['OSC 11 със стойност', '\x1b]11;rgb:00/00/00\x07', '\x1b]11;rgb:00/00/00\x07'],
  ['записът с OSC 52', '\x1b]52;c;aGk=\x07', '\x1b]52;c;aGk=\x07'],
  ['OSC 30080', '\x1b]30080;x\x07', '\x1b]30080;x\x07'],
  ['заглавие 3008', '\x1b]2;3008\x07', '\x1b]2;3008\x07'],
  ['режимите на мишката и alternate screen', '\x1b[?1049h\x1b[?1006h', '\x1b[?1049h\x1b[?1006h'],
  ['DCS, който не е въпрос', '\x1bPq#0;2;0;0;0\x1b\\', '\x1bPq#0;2;0;0;0\x1b\\'],
  ['ESC последователност без CSI', '\x1b7a\x1b8\x1b(B', '\x1b7a\x1b8\x1b(B'],
  ['двоен ESC пред обикновена последователност — с един ESC', '\x1b\x1b[31m', '\x1b[31m'],
  ['кирилица на две парчета', [...Buffer.from('ж', 'utf8').toString('binary')], Buffer.from('ж', 'utf8').toString('binary')],
]));

test('незатворен OSC се пуска след MAX_PENDING байта', () => {
  const f = new QueryFilter();
  const big = '\x1b]2;' + 'a'.repeat(MAX_PENDING);
  assert.equal(f.push(Buffer.from(big, 'binary')).toString('binary'), big);
  assert.equal(f.push(Buffer.from('b\x1b[6n', 'binary')).toString('binary'), 'b');
});

test('прекъсната последователност не гълта следващия текст', () => assertFiltered([
  // Ревю F1: затваря се с CAN, иначе махнатият въпрос след нея би оставил локалния терминал вътре
  // в нея и той би глътнал следващия текст.
  ['OSC от въпрос', '\x1b]2;old\x1b[6nhello\x07', '\x1b]2;old\x18hello\x07'],
  ['CSI от въпрос', '\x1b[1\x1b[6nX', '\x1b[1\x18X'],
  // Ревю F2: CAN и SUB прекъсват последователността и в терминала.
  ['OSC от CAN', '\x1b]11;?\x18hello\x07', '\x1b]11;?\x18hello\x07'],
  ['DCS от SUB', '\x1bP$q\x1ahi', '\x1bP$q\x1ahi'],
  ['CSI от CAN', '\x1b[6\x18n', '\x1b[6\x18n'],
]));
