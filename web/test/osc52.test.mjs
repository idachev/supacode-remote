// OSC 52 от програмата на Mac-а (УА4): какъв текст отива в clipboard-а на лаптопа.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { clipboardText } from '../public/osc52.js';
import { b64 } from './helpers/mock.mjs';


test('текстът от OSC 52 се декодира като UTF-8, а въпрос, празно и счупено не копират нищо', () => {
  const cases = [
    [`c;${b64('здравей, test')}`, 'здравей, test'],
    // Празен списък с clipboard-и и друг clipboard също копират.
    [`;${b64('ls -la')}`, 'ls -la'],
    [`p;${b64('ред')}`, 'ред'],
    ['c;?', null],
    ['c;', null],
    ['без точка и запетая', null],
    ['c;не е base64!', null],
  ];
  for (const [data, text] of cases) assert.equal(clipboardText(data), text, data);
});
