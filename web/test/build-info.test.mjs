// Кой код върти уеб app-ът (УА14): SHA на checkout-а при пускане, за „Настройка“ и лога.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readBuildInfo } from '../src/build-info.mjs';

const startedAt = '2026-11-20T05:04:23.000Z';

/** Информацията при тези отговори на `git`, по първия му аргумент. */
const infoWith = (answers) => readBuildInfo({
  cwd: '/x',
  exec: (_cmd, args) => {
    const answer = answers[args[0]];
    if (answer instanceof Error) throw answer;
    return answer;
  },
  now: new Date('2026-11-20T05:04:23Z'),
});

test('SHA и дали има промени в проследените файлове; без git сървърът пак тръгва', () => {
  const sha = 'abc1234\n';
  assert.deepEqual(infoWith({ 'rev-parse': sha, status: '' }), { sha: 'abc1234', dirty: false, startedAt });
  assert.equal(infoWith({ 'rev-parse': sha, status: ' M web/src/x.mjs\n' }).dirty, true);
  const noGit = infoWith({ 'rev-parse': new Error('not a git repository'), status: new Error('x') });
  assert.deepEqual(noGit, { sha: null, dirty: false, startedAt });
});
