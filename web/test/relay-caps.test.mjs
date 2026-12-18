// `caps` по сокет и `watch` на стария път.
//
// mock-ът праща едни и същи `caps` по relay-а и по LAN, затова тук LAN сесията е подставена в
// `relay.lanPath`: така двата сокета носят различни `caps` и се вижда чии са в `state.caps`.
// Relay сокетът е истински (mock без LAN), за да се види в лога му какво е стигнало до Mac-а.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { connectHost } from './helpers/host.mjs';
import { pause, startMock, waitFor } from './helpers/mock.mjs';

const MOCK_CAPS = ['attach.keep', 'watch', 'layout', 'tab.close', 'pane.split', 'pane.close', 'resize.hold', 'image.paste'];

const mock = await startMock({ lan: false });
after(() => mock.stop());

function fakeLan(relay) {
  const lan = {
    address: 'fake-lan', closed: false, sent: [],
    send(text) {
      if (lan.closed) return false;
      lan.sent.push(text);
      return true;
    },
    close() { lan.closed = true; },
    cancel() { lan.closed = true; },
    /** `hello` на Mac-а по LAN. */
    hello: (caps) => relay.lanPath.events.text(lan, JSON.stringify({ t: 'hello', v: 1, host: 'Mock Mac', hostId: '0f1ce0ff1ce0ff1c', caps })),
    /** Както `LanPath.#onClosed`: сесията изчезва, после `closed`. */
    drop() {
      lan.closed = true;
      relay.lanPath.session = null;
      relay.lanPath.events.closed(lan);
    },
  };
  return lan;
}

/** Както `LanPath.#adopt`: сесията става текуща, после `opened`. */
function openFakeLan(relay) {
  const lan = fakeLan(relay);
  relay.lanPath.session = lan;
  relay.lanPath.events.opened(lan);
  return lan;
}

async function connectRelay(t) {
  const c = connectHost(t, mock);
  const states = [];
  c.relay.on('state', (s) => states.push(s));
  await waitFor(() => c.relay.state.path === 'relay' && c.relay.state.caps, 'caps по relay-а');
  return { ...c, states };
}

test('caps идват от hello на текущия път, а след падане на LAN — пазените на relay сокета', async (t) => {
  const { relay, states } = await connectRelay(t);
  assert.deepEqual(relay.state.caps, MOCK_CAPS);
  let mark = states.length;
  /** Състоянието, с което пътят се е сменил. */
  const switchedTo = (path) => states.slice(mark).find((s) => s.path === path);

  const lan = openFakeLan(relay);
  assert.equal(relay.state.path, 'lan');
  // Нов LAN сокет още без hello: пътят и caps се сменят в едно събитие.
  assert.ok(switchedTo('lan').hostSession != null);
  assert.equal(switchedTo('lan').caps, null);
  assert.equal(relay.state.caps, null);
  lan.hello([]);
  assert.deepEqual(relay.state.caps, []);
  lan.hello(['watch', 'attach.keep']);
  assert.deepEqual(relay.state.caps, ['watch', 'attach.keep']);

  mark = states.length;
  lan.drop();
  // Нов hello по relay-а не е тръгнал, а новата сесия идва в едно събитие с caps на своя път.
  assert.equal(relay.state.path, 'relay');
  assert.deepEqual(relay.state.caps, MOCK_CAPS);
  assert.deepEqual(switchedTo('relay').caps, MOCK_CAPS);

  // hello по relay-а, докато LAN е текущ (нов опит за LAN), сменя само caps на relay сокета.
  openFakeLan(relay).hello(['watch', 'attach.keep']);
  let relayHello = false;
  relay.on('message', (m) => { if (m.t === 'hello') relayHello = true; });
  relay.lanPath.events.askHello();
  await waitFor(() => relayHello, 'hello по relay-а');
  assert.deepEqual(relay.state.caps, ['watch', 'attach.keep']);
});

test('watch по relay-а се спира там при преминаване на LAN', async (t) => {
  const { relay, frames, mark } = await connectRelay(t);
  const from = mark();
  const watchFrames = (on) => frames(from, 'watch').filter((l) => l.includes(`"on":${on}`));
  assert.equal(relay.send({ t: 'watch', id: relay.nextId(), on: true }), true);
  await waitFor(() => watchFrames(true).length === 1, 'watch on по relay-а');
  const lan = openFakeLan(relay);
  await waitFor(() => watchFrames(false).length === 1, 'watch off по relay-а');
  assert.equal(lan.sent.some((text) => text.includes('"watch"')), false);
  // Обратно на relay-а: watch-ът там вече е спрян, нищо не тръгва само.
  lan.drop();
  await pause(300);
  assert.equal(watchFrames(false).length, 1);
  assert.equal(watchFrames(true).length, 1);
});

// Последен: Mac-ът изчезва за всички връзки към този mock.
test('Mac-ът изчезва от relay-а и се връща — caps чакат новия hello, а табът прави нов attach', async (t) => {
  const c = await connectRelay(t);
  c.host.setActive(true);
  await c.open('content-codex');
  const mark = c.states.length;
  c.type('mock-offline');
  await waitFor(() => c.states.slice(mark).some((s) => !s.hostOnline && s.hostSession === null && s.caps === null), 'офлайн, без сесия и caps');
  await waitFor(() => c.relay.state.hostOnline && c.relay.state.caps, 'пак онлайн, с caps от новия hello', 10_000);
  assert.deepEqual(c.relay.state.caps, MOCK_CAPS);
  await waitFor(() => c.attachedFor('content-codex') === 2, 'нов attached');
});
