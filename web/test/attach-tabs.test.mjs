import { test } from 'node:test';
import assert from 'node:assert/strict';
import { findTab, listTabs } from '../src/attach-tabs.mjs';

const list = {
  repos: [{
    name: 'app',
    worktrees: [
      { name: 'main', tabs: [{ contentId: 'c1', title: 'claude' }, { contentId: 'c2' }] },
      { name: 'feat', tabs: [{ contentId: 'c3', title: 'vim' }] },
    ],
  }],
};

test('табовете са в реда на list с етикет repo / worktree / заглавие', () => assert.deepEqual(listTabs(list), [
  { contentId: 'c1', label: 'app / main / claude' },
  { contentId: 'c2', label: 'app / main / таб' },
  { contentId: 'c3', label: 'app / feat / vim' },
]));
test('счупен list дава празен списък', () => {
  assert.deepEqual(listTabs({ repos: [{ worktrees: [{ tabs: [{}] }] }] }), []);
  assert.deepEqual(listTabs({ repos: 'x' }), []);
  assert.deepEqual(listTabs(null), []);
});
test('таб се намира по contentId или по част от етикета, а нула и няколко съвпадения са грешка', () => {
  const find = (query) => findTab(listTabs(list), query);
  assert.equal(find('c3').tab.contentId, 'c3');
  assert.equal(find('CLAUDE').tab.contentId, 'c1', 'без значение на главни букви');
  assert.equal(find('nope').error, 'Няма таб „nope“');
  assert.equal(find('app').error, '„app“ съвпада с 3 таба');
});
