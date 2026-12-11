// Mock-ът говори новите съобщения на отдалечения клиент в Supacode (branch `remote-client-host`,
// docs/remote-access-protocol.md): `caps`, `attach keep`, `layout`, `watch`, `tab.close`,
// `pane.split`, `pane.close`, `tab.new paneId`. Без `resize hold`: още не е в host-а.
// Суров WebSocket клиент, без `RelayClient`: тестът проверява самите кадри.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { b64, pause, startMock, waitFor } from './helpers/mock.mjs';
import { allTabs, allWorktrees, connect as connectTo, takeId, worktreeOf } from './helpers/mock-client.mjs';

const mock = await startMock({ lan: false });
after(() => mock.stop());

/** Клиент и един worktree с табове. */
async function connect(t) {
  const c = await connectTo(t, mock);
  const list = await c.request({ t: 'list' });
  const worktree = allWorktrees(list).find((w) => w.tabs.length > 0);
  return { c, list, worktree, newTab: (extra) => c.request({ t: 'tab.new', worktreeId: worktree.id, ...extra }) };
}

const attach = (c, contentId, extra) => c.request({ t: 'attach', contentId, scrollback: 0, ...extra });

test('hello има всички caps на host-а, а list без id получава id null (ревю F5)', async (t) => {
  const c = await connectTo(t, mock);
  c.send({ t: 'hello', v: 1 });
  const hello = await waitFor(() => c.frames.find((f) => f.t === 'hello'), 'hello');
  assert.deepEqual(hello.caps, ['attach.keep', 'watch', 'layout', 'tab.close', 'pane.split', 'pane.close', 'resize.hold']);
  c.send({ t: 'list' });
  const list = await waitFor(() => c.frames.find((f) => f.t === 'list'), 'list');
  assert.ok(Object.hasOwn(list, 'id'));
  assert.equal(list.id, null);
});

test('всеки worktree с табове има layout с един pane и всичките му табове, а те носят busy', async (t) => {
  const { list } = await connect(t);
  for (const w of allWorktrees(list)) {
    if (w.tabs.length === 0) {
      assert.equal(w.layout, undefined, `${w.id} без табове е без layout`);
      continue;
    }
    const [pane] = w.layout.panes;
    assert.equal(w.layout.mode, 'tabsPerSplit');
    assert.equal(w.layout.activeGroupId, 'main');
    assert.deepEqual(w.layout.groups.map((g) => g.id), ['main']);
    assert.deepEqual(w.layout.groups[0].tree, { pane: pane.id });
    assert.deepEqual(pane.tabIds, w.tabs.map((tab) => tab.id));
  }
  // КЛ13 (974aeeb1 във fork-а): `busy` — затварянето на таба би прекъснало програма. В mock-а:
  // таб с агент или `working` е зает, чист shell — не.
  const tabs = allTabs(list);
  assert.ok(tabs.some((tab) => tab.agents.length > 0), 'има таб с агент');
  for (const tab of tabs) assert.equal(tab.busy, tab.agents.length > 0 || tab.working, tab.title);
});

test('attach с keep държи два таба, detach спира само своя, а attach без keep откача другите', async (t) => {
  const { c, worktree, newTab } = await connect(t);
  const a = worktree.tabs[0].contentId;
  const b = (await newTab()).contentId;
  let cols = 80;
  /** `resize` на двата таба: `size` идва само за закачените. */
  const assertAttached = async (expected, message) => {
    const mark = c.frames.length;
    cols += 1;
    for (const contentId of [a, b]) c.send({ t: 'resize', contentId, cols, rows: 30 });
    const sizes = () => c.framesAfter(mark).filter((f) => f.t === 'size' && f.cols === cols).map((f) => f.contentId);
    // b е последен в реда и винаги закачен: след него за a вече няма какво да дойде.
    await waitFor(() => sizes().includes(b), `size за втория таб: ${message}`);
    assert.deepEqual(sizes(), expected, message);
  };
  await attach(c, a);
  await attach(c, b, { keep: true });
  await assertAttached([a, b], 'keep');
  c.send({ t: 'detach', contentId: a });
  await assertAttached([b], 'detach на първия');
  await attach(c, a, { keep: true });
  await assertAttached([a, b], 'пак закачен');
  await attach(c, b);
  await assertAttached([b], 'attach без keep');
});

test('седемнайстият attach с keep получава attach_limit и не променя нищо', async (t) => {
  const { c, newTab } = await connect(t);
  const contents = [];
  for (let i = 0; i < 17; i += 1) contents.push((await newTab()).contentId);
  for (const contentId of contents.slice(0, 16)) assert.equal((await attach(c, contentId, { keep: true })).t, 'attached');
  const refused = await attach(c, contents[16], { keep: true });
  assert.deepEqual([refused.t, refused.code, refused.contentId], ['error', 'attach_limit', contents[16]]);
  assert.equal(refused.message, 'too many attached terminals');
  const again = await attach(c, contents[0], { keep: true });
  assert.equal(again.t, 'attached', 'повторен attach на вече закачен таб не е нов');
});

test('pane.split добавя pane с нов таб, tab.new с paneId слага таба в него, а pane.close ги затваря', async (t) => {
  const { c, worktree, newTab } = await connect(t);
  const layout = async () => worktreeOf(await c.request({ t: 'list' }), worktree.id).layout;
  const first = worktree.layout.panes[0].id;
  const below = await c.request({ t: 'pane.split', paneId: first, direction: 'horizontal' });
  assert.equal(below.t, 'pane.split');
  await c.request({ t: 'pane.close', paneId: below.paneId });
  const split = await c.request({ t: 'pane.split', paneId: first, direction: 'vertical' });
  assert.equal(split.t, 'pane.split');
  assert.equal(split.worktreeId, worktree.id);
  assert.ok(split.paneId && split.tabId && split.contentId);
  assert.equal((await attach(c, split.contentId)).t, 'attached');

  const inFirst = await newTab({ paneId: first });
  const inSecond = await newTab({ paneId: split.paneId });
  const after = await layout();
  assert.deepEqual(after.groups[0].tree, { split: { direction: 'vertical', ratio: 0.5, left: { pane: first }, right: { pane: split.paneId } } });
  assert.ok(after.panes.find((p) => p.id === first).tabIds.includes(inFirst.tabId));
  assert.deepEqual(after.panes.find((p) => p.id === split.paneId).tabIds, [split.tabId, inSecond.tabId]);

  const closed = await c.request({ t: 'pane.close', paneId: split.paneId });
  assert.deepEqual(closed, { t: 'pane.close', id: closed.id, paneId: split.paneId, worktreeId: worktree.id });
  const left = await layout();
  assert.equal(left.panes.some((p) => p.id === split.paneId), false);
  assert.equal(JSON.stringify(left.groups[0].tree).includes(split.paneId), false);
});

test('грешен pane, посока или таб се отказват с pane_invalid и tab_invalid', async (t) => {
  const { c, worktree } = await connect(t);
  const pane = worktree.layout.panes[0].id;
  const cases = [
    [{ t: 'pane.split', direction: 'vertical' }, 'pane_invalid', 'pane.split needs a paneId'],
    [{ t: 'pane.split', paneId: 'pane-none', direction: 'vertical' }, 'pane_invalid', 'no such pane'],
    [{ t: 'pane.split', paneId: pane, direction: 'up' }, 'pane_invalid', 'direction must be horizontal or vertical'],
    [{ t: 'pane.close' }, 'pane_invalid', 'pane.close needs a paneId'],
    [{ t: 'pane.close', paneId: 'pane-none' }, 'pane_invalid', 'no such pane'],
    [{ t: 'tab.close' }, 'tab_invalid', 'tab.close needs a tabId'],
  ];
  for (const [msg, code, message] of cases) {
    const reply = await c.request(msg);
    assert.deepEqual([reply.t, reply.code, reply.message], ['error', code, message], JSON.stringify(msg));
  }
});

// Ревю F1: Mac-ът затваря таба и когато shell-ът му свърши (`exit`).
test('tab.close и exit в shell-а затварят таба, а закаченият получава detached', async (t) => {
  const { c, worktree, newTab } = await connect(t);
  const assertGone = async ({ tabId, contentId }) => {
    await waitFor(() => c.frames.some((f) => f.t === 'detached' && f.contentId === contentId), 'detached');
    const after = worktreeOf(await c.request({ t: 'list' }), worktree.id);
    assert.equal(after.tabs.some((x) => x.id === tabId), false);
    assert.equal(after.layout.panes.some((p) => p.tabIds.includes(tabId)), false);
    assert.equal((await attach(c, contentId)).t, 'error');
  };
  const [closing, exiting] = [await newTab(), await newTab()];
  await attach(c, closing.contentId);
  await attach(c, exiting.contentId, { keep: true });
  const closed = await c.request({ t: 'tab.close', tabId: closing.tabId });
  assert.deepEqual(closed, { t: 'tab.close', id: closed.id, tabId: closing.tabId, worktreeId: worktree.id });
  await assertGone(closing);
  const again = await c.request({ t: 'tab.close', tabId: closing.tabId });
  assert.deepEqual([again.code, again.message], ['tab_invalid', 'no such tab'], 'вече затворен');
  c.send({ t: 'input', contentId: exiting.contentId, b64: b64('exit\r') });
  await assertGone(exiting);
});

/** Списъците, които Mac-ът е пратил сам. */
const pushed = (c, mark = 0) => c.framesAfter(mark).filter((f) => f.t === 'list' && f.id === null);

test('watch праща list с id null само при промяна, а watch off спира', async (t) => {
  const { c, worktree, newTab } = await connect(t);
  // КЛ6: по протокола `watch` без `on` значи `on:true`; отговорът винаги носи `on`.
  for (const request of [{ t: 'watch' }, { t: 'watch', on: true }]) {
    const reply = await c.request(request);
    assert.deepEqual([reply.t, reply.on], ['watch', true]);
  }
  await pause(700);
  assert.equal(pushed(c).length, 0, 'без промяна');
  const tab = await newTab();
  await waitFor(() => pushed(c).some((l) => worktreeOf(l, worktree.id).tabs.some((x) => x.id === tab.tabId)), 'list с новия таб');

  await c.request({ t: 'watch', on: false });
  await pause(300);
  const mark = c.frames.length;
  await newTab();
  await pause(600);
  assert.equal(pushed(c, mark).length, 0, 'след watch off няма list');
});

// Ревю F3: строгите полета с грешен тип спират кадъра без отговор, в каквото и да е съобщение.
test('строги полета с грешен тип спират кадъра без отговор', async (t) => {
  const { c, worktree, newTab } = await connect(t);
  await c.request({ t: 'watch', on: true });
  const dropped = [
    { t: 'watch', on: 'false' },
    { t: 'tab.close', tabId: 5 },
    { t: 'pane.close', paneId: 123 },
    { t: 'attach', contentId: worktree.tabs[0].contentId, keep: 'yes' },
    { t: 'tab.new', worktreeId: worktree.id, paneId: 7 },
    { t: 'list', hold: 1 },
  ];
  const ids = dropped.map((msg) => { const id = takeId(); c.send({ ...msg, id }); return id; });
  const tab = await newTab();
  await waitFor(() => pushed(c).some((l) => worktreeOf(l, worktree.id).tabs.some((x) => x.id === tab.tabId)), 'watch още тече: `on:"false"` е пропуснат');
  assert.deepEqual(c.frames.filter((f) => ids.includes(f.id)), []);
});

// Ревю F2: Mac-ът, който е бил извън линия, вижда нова връзка: `watch` трябва да се прати наново.
test('watch свършва, когато Mac-ът излезе от линия', async (t) => {
  const { c, newTab } = await connect(t);
  const tab = await newTab();
  await attach(c, tab.contentId);
  await c.request({ t: 'watch', on: true });
  const mark = c.frames.length;
  c.send({ t: 'input', contentId: tab.contentId, b64: b64('mock-offline\r') });
  await waitFor(() => c.framesAfter(mark).some((f) => f.t === 'relay' && !f.hostOnline), 'Mac извън линия');
  await waitFor(() => c.framesAfter(mark).some((f) => f.t === 'relay' && f.hostOnline), 'Mac пак на линия', 10_000);
  const back = c.frames.length;
  await newTab();
  await pause(700);
  assert.equal(pushed(c, back).length, 0);
});
