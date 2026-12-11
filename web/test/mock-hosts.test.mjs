// Mock-ът с няколко Mac-а (`MOCK_LEGACY=1`): „Home Mac“ и `default` — стар Supacode без `caps`.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { LEGACY, startMock } from './helpers/mock.mjs';
import { allTabs, allWorktrees, connect } from './helpers/mock-client.mjs';

const HOME = '40be40be40be40be';
const OLD = 'default';

const mock = await startMock(LEGACY);
after(() => mock.stop());

const contentIds = async (c) => allTabs(await c.request({ t: 'list' })).map((tab) => tab.contentId);

// Нов таб на единия Mac не бива да се вижда в списъка на другия: там `attach` към него би върнал
// грешка.
test('нов таб на единия Mac не е в списъка на другия, а attach работи само при своя Mac', async (t) => {
  const home = await connect(t, mock, HOME);
  const old = await connect(t, mock, OLD);
  for (const [own, other] of [[old, home], [home, old]]) {
    const [worktree] = allWorktrees(await own.request({ t: 'list' }));
    const { contentId } = await own.request({ t: 'tab.new', worktreeId: worktree.id });
    assert.ok((await contentIds(own)).includes(contentId));
    assert.ok(!(await contentIds(other)).includes(contentId));
    assert.equal((await own.request({ t: 'attach', contentId })).t, 'attached');
    assert.equal((await other.request({ t: 'attach', contentId })).t, 'error');
  }
});

// Ревю F4: старият host не знае `paneId` и го пренебрегва, без да спира кадъра. КЛ13: и `busy`.
test('старият host не праща layout и busy и пренебрегва paneId от грешен тип', async (t) => {
  const c = await connect(t, mock, OLD);
  const list = await c.request({ t: 'list' });
  const [worktree] = allWorktrees(list);
  assert.equal(worktree.layout, undefined);
  const tabs = allTabs(list);
  assert.ok(tabs.length > 0 && tabs.every((tab) => !Object.hasOwn(tab, 'busy')));
  const reply = await c.request({ t: 'tab.new', worktreeId: worktree.id, paneId: 7 });
  assert.equal(reply.t, 'tab.new');
});
