// RelayClient и HostController срещу истинския mock (relay + Mac с истински shell-ове).
// Проверките са по кадрите на протокола, не по текста на shell-а, освен ехото на `input`.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { RelayClient } from '../src/relay-client.mjs';
import { connectHost } from './helpers/host.mjs';
import { b64, pause, startMock, waitFor } from './helpers/mock.mjs';
import { allTabs } from './helpers/mock-client.mjs';

const mock = await startMock();
after(() => mock.stop());

async function connectLan(t) {
  const c = connectHost(t, mock);
  await c.onPath('lan');
  return c;
}

test('грешен ключ — unauthorized и нов опит няма', async (t) => {
  const c = connectHost(t, mock, { settings: { ...mock.settings, apiKey: 'wrong' } });
  await waitFor(() => c.relay.state.connection === 'unauthorized', 'unauthorized');
  await pause(1_300);
  assert.equal(c.relay.state.connection, 'unauthorized');
});

test('невалиден адрес на relay-а — чакане с причина, процесът живее', () => {
  const relay = new RelayClient();
  relay.configure({ baseUrl: 'https://example.com:bad', apiKey: 'k' });
  assert.equal(relay.state.connection, 'waiting');
  assert.equal(relay.state.reason, 'невалиден адрес');
  relay.stop();
});

test('онлайн Mac — hello, LAN път, list и терминал с вход; LAN пада и се връща — нов attach сам', async (t) => {
  const c = await connectLan(t);
  assert.equal(c.relay.state.hostName, 'Mock Mac');
  assert.equal(c.relay.state.hostOnline, true);
  assert.equal((await c.message({ t: 'list' })).repos.length, 3);

  await c.open('content-shell-main');
  assert.equal((await c.message({ t: 'attached' })).cols, 120);
  c.type('echo web-$((40+2))');
  await waitFor(() => c.text('content-shell-main').includes('web-42'), 'ехото на командата');
  // Вход за друг таб (закъснял Enter след смяна) не тръгва.
  assert.equal(c.host.input(b64('\r'), 'content-idle'), false);

  const session = c.relay.state.hostSession;
  c.type('mock-lan-off');
  await waitFor(() => c.relay.state.path === 'relay', 'relay път');
  assert.ok(c.relay.state.hostSession > session);
  await waitFor(() => c.attachedFor('content-shell-main') === 2, 'attached по relay-а');
  c.type('mock-lan-on');
  // Нов hello по relay-а носи пак `lan` и пътят се връща на LAN, с нов attach.
  await waitFor(() => c.relay.state.path === 'lan', 'пак LAN', 10_000);
  await waitFor(() => c.attachedFor('content-shell-main') === 3, 'attached по LAN');
});

test('нов таб с размера на прозореца, предложения и „Опресни“ (ЗД13): отговорът е с ref-а на страницата', async (t) => {
  const c = await connectLan(t);
  c.host.newTab({ worktreeId: 'wt-missing', cols: 90, rows: 30, ref: 'r2' });
  assert.match((await c.message({ t: 'error', ref: 'r2' })).message, /unknown worktree/);
  c.host.newTab({ worktreeId: 'wt-main', cols: 90, rows: 30, ref: 'r1' });
  const reply = await c.message({ t: 'tab.new', ref: 'r1' });
  assert.equal(reply.worktreeId, 'wt-main');
  await c.open(reply.contentId);
  const attached = await c.message({ t: 'attached' });
  assert.deepEqual([attached.cols, attached.rows], [90, 30]);
  await waitFor(() => c.messages.some((m) => m.t === 'list' && allTabs(m).some((tab) => tab.contentId === reply.contentId)), 'табът в list');

  c.host.suggest('s1');
  assert.ok((await c.message({ t: 'suggest', ref: 's1' })).suggestions.length > 0);

  const lists = () => c.messages.filter((m) => m.t === 'list').length;
  const before = lists();
  c.host.refreshWorktrees({ ref: 'r9' });
  // `list` със същото id приключва чакането.
  assert.equal((await c.message({ t: 'worktrees.refresh', ref: 'r9' })).kind, 'worktrees.refresh');
  assert.ok(lists() > before);
  assert.equal(c.host.requests.pending.size, 0);
});

test('нов worktree с размера на прозореца, после изтрит — изчезва от list с терминала си (ЗД11, ЗД13)', async (t) => {
  const c = await connectLan(t);
  const list = await c.message({ t: 'list' });
  assert.equal(list.canRefreshWorktrees, true);
  const supacode = list.repos.find((r) => r.id === 'repo-supacode');
  assert.equal(supacode.canCreateWorktree, true);
  assert.equal(list.repos.find((r) => r.id === 'repo-notes').canCreateWorktree, false);
  assert.equal(supacode.worktrees.find((w) => w.id === 'wt-main').canDeleteWorktree, false);
  assert.equal(supacode.worktrees.find((w) => w.id === 'wt-picker').canDeleteWorktree, true);

  c.host.newWorktree({ repositoryId: 'repo-supacode', name: '  wt-web-test  ', cols: 88, rows: 28, ref: 'w1' });
  const created = await c.message({ t: 'worktree.new', ref: 'w1' });
  assert.equal(created.name, 'wt-web-test');
  await c.open(created.contentId);
  const attached = await c.message({ t: 'attached' });
  assert.deepEqual([attached.cols, attached.rows], [88, 28]);
  const inList = (repo) => repo.worktrees.some((w) => w.id === created.worktreeId);
  const inRows = (repo) => Boolean(repo.rowIds?.includes(created.worktreeId));
  await waitFor(() => c.messages.some((m) => m.t === 'list' &&
    m.repos.some((r) => r.id === 'repo-supacode' && inList(r) && inRows(r))), 'worktree-то в list');

  c.host.deleteWorktree({ worktreeId: created.worktreeId, ref: 'd4' });
  assert.equal((await c.message({ t: 'worktree.delete', ref: 'd4' })).repositoryId, 'repo-supacode');
  await c.message({ t: 'detached', contentId: created.contentId });
  const afterDelete = () => c.messages.slice(c.messages.findIndex((m) => m.ref === 'd4'));
  await waitFor(() => afterDelete().some((m) => m.t === 'list' && !m.repos.some((r) => inList(r) || inRows(r))), 'вече го няма в list');
});

test('нов и изтрит worktree: грешките на Mac-а идват с ref-а и кода', async (t) => {
  const c = await connectLan(t);
  const refused = async (ref, code) => {
    const error = await c.message({ t: 'error', ref });
    assert.equal(error.code, code, ref);
    return error;
  };
  c.host.newWorktree({ repositoryId: 'repo-supacode', name: 'mock-notab-1', ref: 'e5' });
  // Нов worktree с „dirty“ в името: mock-ът казва, че има незаписани промени.
  c.host.newWorktree({ repositoryId: 'repo-supacode', name: 'dirty-del', ref: 'n1' });
  c.host.newWorktree({ repositoryId: 'repo-supacode', name: 'main', ref: 'e1' });
  await refused('e1', 'worktree_failed');
  c.host.newWorktree({ repositoryId: 'repo-notes', name: 'x', ref: 'e2' });
  await refused('e2', 'worktree_unsupported');
  c.host.newWorktree({ repositoryId: 'repo-missing', name: 'x', ref: 'e3' });
  await refused('e3', 'worktree_invalid');
  // Празно име не тръгва към Mac-а.
  c.host.newWorktree({ repositoryId: 'repo-supacode', name: '   ', ref: 'e4' });
  await refused('e4', 'worktree_invalid');
  c.host.deleteWorktree({ worktreeId: 'wt-main', ref: 'd1' });
  await refused('d1', 'worktree_unsupported');
  c.host.deleteWorktree({ worktreeId: 'wt-missing', ref: 'd2' });
  await refused('d2', 'worktree_invalid');

  assert.equal((await c.message({ t: 'worktree.new', ref: 'e5' })).contentId, null);
  const dirty = await c.message({ t: 'worktree.new', ref: 'n1' });
  c.host.deleteWorktree({ worktreeId: dirty.worktreeId, ref: 'd3' });
  assert.match((await refused('d3', 'worktree_dirty')).message, /notes\.txt/);
});

test('нов worktree: смяна на пътя — отговорът няма да дойде, страницата го знае веднага', async (t) => {
  const c = await connectLan(t);
  c.host.newWorktree({ repositoryId: 'repo-supacode', name: 'mock-slow-path', ref: 'p1' });
  await c.open('content-shell-main');
  c.type('mock-lan-off');
  assert.equal((await c.message({ t: 'error', ref: 'p1' })).code, 'worktree_lost');
  await waitFor(() => c.attachedFor('content-shell-main') === 2, 'attached по relay-а');
  c.type('mock-lan-on');
  await waitFor(() => c.relay.state.path === 'lan', 'пак LAN', 10_000);
});

test('ред от полето: Enter след 150 ms, а след смяна на пътя — без Enter', async (t) => {
  const c = await connectLan(t);
  await c.open('content-compact');
  assert.equal(c.host.line('echo line-$((1+2))', 'content-compact'), true);
  await waitFor(() => c.text('content-compact').includes('line-3'), 'изпълненият ред');
  // Другият таб не получава нищо.
  assert.equal(c.host.line('echo x', 'content-idle'), false);

  const before = c.mark();
  assert.equal(c.host.line('echo never-$((2+3))', 'content-compact'), true);
  // LAN пада веднага след текста (сокетът изчезва отдолу): нова сесия по relay-а преди Enter.
  c.relay.lan.ws.terminate();
  await waitFor(() => c.relay.state.path === 'relay', 'relay път');
  await pause(400);
  const inputs = mock.log().slice(before).split('\n').filter((l) => l.includes('input received,') && l.includes('content: content-compact,'));
  assert.ok(!inputs.some((l) => l.includes('hex: 0d')), `Enter тръгна след смяната:\n${inputs.join('\n')}`);
  assert.ok(!c.text('content-compact').includes('never-5'));
});

test('размер по екрана: само за отворения таб, host-ът ограничава и отговаря със size', async (t) => {
  const c = await connectLan(t);
  const resize = (cols, rows, contentId = 'content-notes') => c.host.resize({ contentId, cols, rows });
  const sizes = () => c.messages.filter((m) => m.t === 'size').map((m) => [m.cols, m.rows]);
  c.host.open('content-notes');
  // Преди `attached` host-ът още не знае таба по тази връзка.
  assert.equal(resize(150, 45), false);
  await c.message({ t: 'attached' });
  assert.equal(resize(150, 45, 'content-idle'), false);
  assert.equal(resize(150.5, 45), false);
  assert.equal(resize(150, 45), true);
  await waitFor(() => sizes().length === 1, 'size');
  // Същият размер пак: по договора host-ът пак отговаря със `size`, за да не чака страницата.
  resize(150, 45);
  await waitFor(() => sizes().length === 2, 'втори size');
  resize(9999, 1);
  await waitFor(() => sizes().length === 3, 'ограничен size');
  assert.deepEqual(sizes(), [[150, 45], [150, 45], [500, 5]]);
});
