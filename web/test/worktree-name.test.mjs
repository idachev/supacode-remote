import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existingNames, worktreeNameHint } from '../public/worktree-name.js';

test('добро име няма подсказка, а при лошо тя казва какво не е наред', () => {
  // Интервалите около името не пречат, а кирилицата е по 2 байта.
  for (const good of ['feature/x-1', '  fix-bug  ', 'поправка', 'a'.repeat(200)]) assert.equal(worktreeNameHint(good), null, good);
  const cases = [
    [['', '   '], /^Напиши име на branch$/],
    [['a b', 'a\tb'], /^Без интервали в името$/],
    [['-x'], /„-“/],
    [['a..b'], /„\.\.“/],
    [['a~b', 'a^b', 'a:b', 'a?b', 'a*b', 'a[b', 'a\\b'], /^Без знаците/],
    [['a/', 'a.lock'], /завършва/],
    [['a'.repeat(201), 'я'.repeat(101)], /200 байта/],
    [['Feature-X'], /^Вече има/],
  ];
  for (const [names, pattern] of cases) {
    for (const name of names) assert.match(worktreeNameHint(name, ['feature-x']), pattern, name);
  }
  assert.equal(worktreeNameHint('feature-y', ['feature-x']), null);
});

test('имената са от пълния списък на repository-то', () => {
  const list = { repos: [{ id: 'r1', worktrees: [{ name: 'main', branch: 'main' }, { name: 'wt', branch: 'feat/wt' }] }, { id: 'r2', worktrees: [{ name: 'other' }] }] };
  assert.deepEqual(existingNames(list, 'r1'), ['main', 'main', 'wt', 'feat/wt']);
  assert.deepEqual(existingNames(list, 'nope'), []);
  assert.deepEqual(existingNames(null, 'r1'), []);
});
