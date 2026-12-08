// Shift+← / Shift+→ местят маркираното в уеб терминала, както ◀ ▶ на телефона (МК2).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { moveSelection, selectionStep, selectionKey } from '../public/selection-keys.js';

// 10 колони, 5 реда; краят е изключен, както го дава xterm.js.
const range = (start, end) => ({ start, end, cols: 10, rows: 5 });

test('краят и началото се местят с дадената крачка, и през края на реда', () => {
  assert.deepEqual(moveSelection(range(13, 17), 'end', 1), { start: 13, end: 18 });
  assert.deepEqual(moveSelection(range(13, 17), 'end', -1), { start: 13, end: 16 });
  assert.deepEqual(moveSelection(range(13, 17), 'start', -10), { start: 3, end: 17 });
  assert.deepEqual(moveSelection(range(20, 25), 'start', -1), { start: 19, end: 25 });
});

test('остава поне една клетка и не излиза от буфера', () => {
  assert.deepEqual(moveSelection(range(13, 17), 'end', -10), { start: 13, end: 14 });
  assert.deepEqual(moveSelection(range(13, 17), 'start', 10), { start: 16, end: 17 });
  assert.deepEqual(moveSelection(range(2, 5), 'start', -10), { start: 0, end: 5 });
  assert.deepEqual(moveSelection(range(40, 47), 'end', 10), { start: 40, end: 50 });
});

test('крачката е 1, а след 2 s задържане — 10', () => {
  assert.equal(selectionStep(0), 1);
  assert.equal(selectionStep(1999), 1);
  assert.equal(selectionStep(2000), 10);
});

test('Shift+стрелка мести края, Shift+Option+стрелка — началото, другото не е за маркираното', () => {
  const key = (k, mods = {}) => ({ key: k, shiftKey: true, altKey: false, ctrlKey: false, metaKey: false, ...mods });
  assert.deepEqual(selectionKey(key('ArrowRight')), { end: 'end', sign: 1 });
  assert.deepEqual(selectionKey(key('ArrowLeft')), { end: 'end', sign: -1 });
  assert.deepEqual(selectionKey(key('ArrowLeft', { altKey: true })), { end: 'start', sign: -1 });
  assert.equal(selectionKey(key('ArrowLeft', { shiftKey: false })), null);
  assert.equal(selectionKey(key('ArrowLeft', { ctrlKey: true })), null);
  assert.equal(selectionKey(key('ArrowUp')), null);
});
