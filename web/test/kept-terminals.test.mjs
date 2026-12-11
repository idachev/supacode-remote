// HostController с `watch` и живите терминали (`attach keep`, ДЗ5, ДЗ7–ДЗ12, ДЗ22) срещу mock-а.
// Mock-ът е без LAN, освен за смяната на пътя: тя е нова сесия с attach-ове, които другаде не се гледат.
// Броят се кадрите в лога на mock-а („message received … type: attach“), а `list` — по
// изпратеното от `RelayClient`, защото mock-ът не пише `list` в лога.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { connectHost } from './helpers/host.mjs';
import { b64, LEGACY, pause, startMock, waitFor } from './helpers/mock.mjs';
import { connect as rawConnect } from './helpers/mock-client.mjs';

const [mock, lanMock] = await Promise.all([startMock({ lan: false }), startMock()]);
after(() => Promise.all([mock.stop(), lanMock.stop()]));

async function connect(t, { target = mock, path = 'relay', ...options } = {}) {
  const c = connectHost(t, target, options);
  await c.onPath(path);
  return c;
}

/** `list` без дадения таб. */
function listWithout(list, contentId) {
  const without = structuredClone(list);
  for (const r of without.repos) for (const w of r.worktrees) w.tabs = w.tabs.filter((tab) => tab.contentId !== contentId);
  return without;
}

test('с watch в caps списъкът идва без питане на 3 s', async (t) => {
  const c = await connect(t, { listIntervalMs: 200 });
  await waitFor(() => c.sent.some((m) => m.t === 'watch' && m.on), 'watch on');
  const lists = () => c.sent.filter((m) => m.t === 'list').length;
  const before = lists();
  await pause(1_000);
  assert.equal(lists(), before, 'list по таймера при watch');
  // Промяна на Mac-а стига сама, като push (`id:null`).
  await c.open('content-idle');
  const mark = c.messages.length;
  c.type('mock-await');
  await waitFor(() => c.messages.slice(mark).some((m) => m.t === 'list' && JSON.stringify(m).includes('"awaitingInput"')), 'list с промяната');
  assert.equal(lists(), before);
  // Без страница watch-ът спира.
  c.type('mock-busy');
  c.host.setActive(false);
  assert.deepEqual(c.sent.filter((m) => m.t === 'watch').map((m) => m.on), [true, false]);
});

test('без watch в caps (стар Mac) списъкът се пита по таймера', async (t) => {
  const legacy = await startMock(LEGACY);
  t.after(() => legacy.stop());
  const c = await connect(t, { target: legacy, hostId: 'default', listIntervalMs: 200 });
  // ДЗ26: стар Supacode (`default`) не праща `caps`.
  assert.deepEqual(c.relay.state.caps, []);
  const before = c.sent.filter((m) => m.t === 'list').length;
  await pause(1_000);
  assert.ok(c.sent.filter((m) => m.t === 'list').length >= before + 3, 'list по таймера');
  assert.equal(c.sent.some((m) => m.t === 'watch'), false);
  // RF5: смяната на таб е detach + attach без keep, както преди.
  const list = await waitFor(() => c.host.lastList, 'list');
  const [a, b] = list.repos.flatMap((r) => r.worktrees.flatMap((w) => w.tabs.map((tab) => tab.contentId)));
  const from = c.mark();
  await c.open(a);
  await c.open(b);
  assert.equal(c.frames(from, 'detach', a).length, 1);
  assert.equal(c.frames(from, 'attach').some((l) => l.includes('"keep"')), false);
  assert.deepEqual(c.released(), [a]);
  assert.deepEqual(c.host.kept, [b]);
});

test('A → B → A не прави нов attach за A, а входът отива само във видимия', async (t) => {
  const c = await connect(t);
  const from = c.mark();
  await c.open('content-shell-main');
  await c.open('content-compact');
  assert.equal(c.host.input(b64('x'), 'content-shell-main'), false);
  assert.equal(c.host.line('echo x', 'content-shell-main'), false);
  assert.equal(c.host.resize({ contentId: 'content-shell-main', cols: 100, rows: 30 }), false);
  c.host.open('content-shell-main');
  assert.equal(c.host.openContentId, 'content-shell-main');
  assert.equal(c.type('echo kept-$((20+3))'), true);
  await waitFor(() => c.text('content-shell-main').includes('kept-23'), 'ехото в A');
  const attaches = c.frames(from, 'attach');
  assert.equal(attaches.length, 2, attaches.join('\n'));
  assert.ok(attaches.every((l) => l.includes('"keep":true')));
  assert.equal(c.frames(from, 'detach').length, 0);
  assert.deepEqual(c.host.kept, ['content-shell-main', 'content-compact']);
});

test('деветият таб пуска най-отдавна видяния', async (t) => {
  const c = await connect(t, { keptLimit: 2 });
  const from = c.mark();
  for (const id of ['content-shell-main', 'content-compact', 'content-idle']) {
    await c.open(id);
  }
  assert.deepEqual(c.released(), ['content-shell-main']);
  await waitFor(() => c.frames(from, 'detach', 'content-shell-main').length === 1, 'detach за A');
  assert.deepEqual(c.host.kept, ['content-idle', 'content-compact']);
  // Пуснатият таб при връщане прави attach наново.
  await c.open('content-shell-main', 2);
  assert.deepEqual(c.released(), ['content-shell-main', 'content-compact']);
});

test('нова hostSession: attach само на видимия, скритият при връщане', async (t) => {
  const c = await connect(t);
  await c.open('content-compact');
  await c.open('content-codex');
  const session = c.relay.state.hostSession;
  const from = c.mark();
  c.type('mock-offline');
  await waitFor(() => c.relay.state.hostSession == null, 'офлайн');
  await waitFor(() => c.relay.state.hostSession > session, 'нова сесия', 10_000);
  await waitFor(() => c.attachedFor('content-codex') === 2, 'нов attached на видимия');
  await pause(300);
  assert.equal(c.frames(from, 'attach', 'content-compact').length, 0);
  assert.ok(c.host.needsAttach.has('content-compact'));
  // Нова сесия: watch наново.
  assert.equal(c.sent.filter((m) => m.t === 'watch' && m.on).length, 2);
  await c.open('content-compact', 2);
  assert.equal(c.frames(from, 'attach', 'content-compact').length, 1);
  assert.equal(c.released().length, 0);
});

// Стар Mac затваря таб без `detached`: само следващият `list` е без него (ДЗ12). А `list`, поискан
// преди табът да съществува, може да дойде след отварянето му (ревю F4).
test('един стар list без скрития таб не го пуска, два поредни — пускат с detach', async (t) => {
  const c = await connect(t);
  await c.open('content-compact');
  await c.open('content-shell-main');
  const list = await waitFor(() => c.host.lastList, 'list');
  const without = listWithout(list, 'content-compact');
  const from = c.mark();
  c.relay.emit('message', without);
  assert.deepEqual(c.released(), []);
  // Табът се появява: броенето почва отначало.
  c.relay.emit('message', list);
  c.relay.emit('message', without);
  assert.deepEqual(c.released(), []);
  assert.deepEqual(c.host.kept, ['content-shell-main', 'content-compact']);
  // Докато табът е видим, броенето също почва отначало.
  c.host.open('content-compact');
  c.relay.emit('message', without);
  c.host.open('content-shell-main');
  c.relay.emit('message', without);
  assert.deepEqual(c.released(), []);
  c.relay.emit('message', without);
  assert.deepEqual(c.released(), ['content-compact']);
  assert.deepEqual(c.host.kept, ['content-shell-main']);
  await waitFor(() => c.frames(from, 'detach', 'content-compact').length === 1, 'detach за скрития');
  // Видимият не се пипа, дори да липсва в списъка: за него Mac-ът праща `detached`.
  for (let i = 0; i < 2; i += 1) c.relay.emit('message', { ...without, repos: [] });
  assert.deepEqual(c.host.kept, ['content-shell-main']);
});

test('скрит таб, затворен на Mac-а, излиза от набора (detached)', async (t) => {
  const c = await connect(t);
  c.host.newTab({ worktreeId: 'wt-main', ref: 'n1' });
  const created = await c.message({ t: 'tab.new', ref: 'n1' });
  await c.open(created.contentId);
  await c.open('content-shell-main');
  const other = await rawConnect(t, mock);
  await other.request({ t: 'tab.close', tabId: created.tabId });
  await waitFor(() => c.released().includes(created.contentId), 'released');
  assert.deepEqual(c.host.kept, ['content-shell-main']);
  // `detached` за скрития не стига до страницата като край на видимия таб.
  assert.equal(c.messages.some((m) => m.t === 'detached'), false);
  assert.equal(c.type('echo still-$((3+4))'), true);
  await waitFor(() => c.text('content-shell-main').includes('still-7'), 'видимият работи');
});

test('attach_limit свива набора до видимия и закача пак', async (t) => {
  const limited = await startMock({ lan: false, env: { MOCK_ATTACH_LIMIT: '2' } });
  t.after(() => limited.stop());
  const c = await connect(t, { target: limited });
  await c.open('content-shell-main');
  await c.open('content-compact');
  const from = c.mark();
  await c.open('content-idle');
  assert.deepEqual(c.released().sort(), ['content-compact', 'content-shell-main']);
  assert.deepEqual(c.host.kept, ['content-idle']);
  assert.equal(c.frames(from, 'attach', 'content-idle').length, 2);
  // Грешката е обработена тук: страницата не я вижда.
  assert.equal(c.messages.some((m) => m.t === 'error'), false);
});

// RF1: Task 2 (watch по сокет), Task 4 (gate по терминал) и Task 5 (набора) заедно при LAN → relay → LAN.
//
// КЛ2 (R23 на Mac клиента): по новия път входът чака собствения `attached` — иначе Enter или `y`
// стигат до prompt, който потребителят още не вижда. Без опашка: изпуснатото не тръгва после.
test('LAN → relay → LAN при живи табове: вход чак след attached, detach за всички по relay-а, по LAN attach само на видимия', async (t) => {
  const c = await connect(t, { target: lanMock, path: 'lan' });
  await c.open('content-shell-main');
  const early = [];
  c.relay.on('state', (state) => {
    if (state.path !== 'relay' || state.hostSession == null || early.length) return;
    early.push(c.host.input(b64('x'), 'content-shell-main'), c.host.line('y', 'content-shell-main'));
  });
  const watches = () => c.sent.filter((m) => m.t === 'watch' && m.on).length;
  const watchesOnLan = watches();
  c.type('mock-lan-off');
  await c.onPath('relay');
  await waitFor(() => c.attachedFor('content-shell-main') === 2, 'attached по relay-а');
  assert.deepEqual(early, [false, false], 'вход веднага след смяната');
  assert.equal(c.host.input(b64(' '), 'content-shell-main'), true);
  await waitFor(() => watches() === watchesOnLan + 1, 'watch по relay-а');
  for (const id of ['content-compact', 'content-idle', 'content-codex']) {
    await c.open(id);
  }
  const from = c.mark();
  c.type('mock-lan-on');
  await waitFor(() => c.relay.state.path === 'lan', 'пак LAN', 10_000);
  await waitFor(() => c.attachedFor('content-codex') === 2, 'attached на видимия по LAN');
  const relayDetaches = ['content-codex', 'content-idle', 'content-compact', 'content-shell-main'];
  await waitFor(() => relayDetaches.every((id) => c.frames(from, 'detach', id).length === 1), 'detach по relay-а за всички');
  assert.equal(c.frames(from, 'watch').filter((l) => l.includes('"on":false')).length, 1);
  const lanAttaches = c.lanFrames(from, 'attach');
  assert.equal(lanAttaches.length, 1, lanAttaches.join('\n'));
  assert.ok(lanAttaches[0].includes('"contentId":"content-codex"'));
  assert.equal(c.lanFrames(from, 'detach').length, 0);
  // Изходът на видимия тече по LAN, нищо не е изгубено.
  c.type('echo lan-$((5*5))');
  await waitFor(() => c.text('content-codex').includes('lan-25'), 'ехото по LAN');
  // Скрит таб при връщане: един attach по LAN, с keep (caps на LAN сокета вече са дошли).
  await waitFor(() => c.relay.state.caps, 'caps по LAN');
  await c.open('content-idle', 2);
  const idle = c.lanFrames(from, 'attach', 'content-idle');
  assert.equal(idle.length, 1);
  assert.ok(idle[0].includes('"keep":true'));
  assert.deepEqual(c.released(), []);
});

// ДЗ8a без видим таб: скритите не чакат `attached` на видим по новия път — detach по стария веднага.
test('relay → LAN без видим таб: скритите получават detach по relay-а, при връщане — един attach по LAN', async (t) => {
  const c = await connect(t, { target: lanMock, path: 'lan' });
  await c.open('content-shell-main');
  c.type('mock-lan-off');
  await c.onPath('relay');
  await waitFor(() => c.attachedFor('content-shell-main') === 2, 'attached по relay-а');
  await c.open('content-compact');
  await c.open('content-idle');
  // Видимият се затваря (изтрит worktree): остават само скрити.
  c.host.close();
  assert.equal(c.host.visible, null);
  assert.deepEqual(c.host.kept, ['content-compact', 'content-shell-main']);
  const from = c.mark();
  // LAN се връща от друг клиент: на страницата няма видим таб, в който да се пише.
  const other = await rawConnect(t, lanMock);
  await other.request({ t: 'attach', contentId: 'content-codex', scrollback: 0 });
  other.send({ t: 'input', contentId: 'content-codex', b64: b64('mock-lan-on\r') });
  await waitFor(() => c.relay.state.path === 'lan', 'пак LAN', 10_000);
  await waitFor(() => ['content-compact', 'content-shell-main'].every((id) => c.frames(from, 'detach', id).length === 1), 'detach по relay-а за скритите');
  assert.equal(c.lanFrames(from, 'attach').length, 0);
  assert.equal(c.lanFrames(from, 'detach').length, 0);
  // Закъснял кадър на скрития по relay-а вече не стига до страницата.
  assert.equal(c.relay.gate.isAttached('content-compact'), false);
  await waitFor(() => c.relay.state.caps, 'caps по LAN');
  await c.open('content-compact', 2);
  const lan = c.lanFrames(from, 'attach', 'content-compact');
  assert.equal(lan.length, 1);
  assert.ok(lan[0].includes('"keep":true'));
  assert.equal(c.frames(from, 'attach', 'content-compact').length, 0, 'attach по relay-а');
  // Обратно на relay-а (LAN пада): за паднал сокет detach не тръгва.
  const back = c.mark();
  c.type('mock-lan-off');
  await waitFor(() => c.relay.state.path === 'relay', 'relay път');
  await waitFor(() => c.attachedFor('content-compact') === 3, 'attached по relay-а');
  await pause(300);
  assert.equal(c.frames(back, 'detach').length, 0);
  assert.equal(c.lanFrames(back, 'detach').length, 0);
});

// КЛ8: Enter на реда чака 150 ms; ако дотогава табът е откачен (`detached`), Enter не тръгва —
// както на телефона, където `sendRaw` иска закачен терминал.
test('Enter на реда не тръгва след detached на таба', async (t) => {
  const c = await connect(t, { lineEnterDelayMs: 300 });
  await c.open('content-compact');
  const from = c.sent.length;
  assert.equal(c.host.line('echo kl8', 'content-compact'), true);
  c.relay.emit('message', { t: 'detached', contentId: 'content-compact', reason: 'проба' });
  await pause(500);
  const inputs = c.sent.slice(from).filter((m) => m.t === 'input' && m.contentId === 'content-compact').map((m) => m.b64);
  assert.deepEqual(inputs, [b64('echo kl8')], 'само текстът, без Enter');
});
