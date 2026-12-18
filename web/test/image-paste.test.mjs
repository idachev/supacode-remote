// `image.paste` от Node: срещу mock-а и, за времената и смяната на пътя, срещу подменена връзка.
import { after, test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { readFile } from 'node:fs/promises';
import { dirname } from 'node:path';
import { HostController } from '../src/host-controller.mjs';
import { connectHost } from './helpers/host.mjs';
import { pause, startMock, waitFor } from './helpers/mock.mjs';

const mock = await startMock({ lan: false });
after(() => mock.stop());

const CLAUDE = 'content-claude';
/** Първите байтове стигат, за да познае host-ът JPEG. */
const JPEG = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 1, 2, 3]);
const jpeg = JPEG.toString('base64');

const pastedLine = (from) => mock.log().slice(from).split('\n').find((l) => l.includes('image pasted,'));

test('картинката стига цяла до Mac-а, отговорът носи ref, а пътят ѝ е в терминала', async (t) => {
  const c = connectHost(t, mock);
  await c.onPath('relay');
  await c.open(CLAUDE);
  const from = c.mark();
  c.host.pasteImage({ contentId: CLAUDE, b64: jpeg, ref: 'r1' });
  await c.message({ t: 'image.paste', ref: 'r1', contentId: CLAUDE });
  const line = pastedLine(from);
  assert.match(line, /bracketed: true/);
  const path = /path: (\S+)/.exec(line)[1];
  assert.deepEqual(await readFile(path), JPEG);
  // Без края: zsh оцветява поставеното, а дългият път минава на нов ред.
  const screen = () => c.text(CLAUDE).replaceAll(/\x1b\[[0-9;?]*[a-zA-Z]/g, '');
  await waitFor(() => screen().includes(dirname(path)), 'пътят в терминала');
  assert.ok(!mock.log().includes(jpeg), 'картинката не се логва');

  // Грешката на Mac-а идва с неговия текст и код.
  c.type('mock-image-fail');
  c.host.pasteImage({ contentId: CLAUDE, b64: jpeg, ref: 'r2' });
  const error = await c.message({ t: 'error', ref: 'r2' });
  assert.deepEqual([error.kind, error.code, error.message], ['image.paste', 'image_failed', 'the image could not be saved on the Mac']);
  c.type('mock-image-ok');
});

test('картинка веднага след ред: Enter тръгва пръв и в своето време', async (t) => {
  const c = connectHost(t, mock, { lineEnterDelayMs: 400 });
  await c.onPath('relay');
  await c.open(CLAUDE);
  const from = c.mark();
  c.host.line('echo ред', CLAUDE);
  c.host.pasteImage({ contentId: CLAUDE, b64: jpeg, ref: 'r1' });
  await c.message({ t: 'image.paste', ref: 'r1' });
  const order = mock.log().slice(from).split('\n').filter((l) => /input received|image pasted/.test(l));
  assert.equal(order.length, 3);
  assert.match(order[1], /hex: 0d/);
  assert.match(order[2], /image pasted/);
  const at = (line) => Date.parse(`1970-01-01T${line.slice(0, 12)}Z`);
  assert.ok(at(order[1]) - at(order[0]) >= 300, 'Enter не е съкратен');

  // Картинка без текст: Enter идва след същата пауза, защото пътят ѝ също е поставен текст.
  c.host.line('', CLAUDE, { afterImage: true });
  const enters = () => mock.log().slice(from).split('\n').filter((l) => /input received.*hex: 0d/.test(l));
  await waitFor(() => enters().length === 2, 'Enter след картинката');
  assert.ok(at(enters()[1]) - at(order[2]) >= 300, 'Enter след картинка');
});

test('друг таб или таб без attached: картинката не тръгва и страницата знае защо', async (t) => {
  const c = connectHost(t, mock);
  await c.onPath('relay');
  await c.open(CLAUDE);
  const from = c.mark();
  c.host.pasteImage({ contentId: 'content-idle', b64: jpeg, ref: 'r1' });
  const error = await c.message({ t: 'error', ref: 'r1' });
  assert.equal(error.kind, 'image.paste');
  assert.match(error.message, /картинката не е изпратена/);
  await pause(100);
  assert.equal(pastedLine(from), undefined);
});

// ---- подменена връзка ----

class FakeRelay extends EventEmitter {
  state = { hostSession: 1, caps: ['attach.keep', 'image.paste'] };
  sent = [];
  ids = 0;
  nextId() { return ++this.ids; }
  send(message) { this.sent.push(message); return true; }
  sendTracked(message) { this.sent.push(message); return this.connection; }
  connection = {};
  detach() { return true; }
  detachOtherPaths() {}
  session(hostSession) {
    this.state = { ...this.state, hostSession };
    this.emit('state', this.state);
  }
}

/** Отворен закачен таб и една пратена картинка. */
function waitingImage(options = {}) {
  const relay = new FakeRelay();
  const host = new HostController(relay, options);
  const messages = [];
  host.on('message', (m) => messages.push(m));
  host.open('c1');
  relay.emit('message', { t: 'attached', id: relay.sent.at(-1).id, contentId: 'c1', cols: 80, rows: 24 });
  host.pasteImage({ contentId: 'c1', b64: jpeg, ref: 'r1' });
  const image = relay.sent.at(-1);
  assert.equal(image.t, 'image.paste');
  const images = () => relay.sent.filter((m) => m.t === 'image.paste').length;
  const about = () => messages.filter((m) => m.ref === 'r1');
  return { relay, image, images, about };
}

test('нова сесия (relay → LAN) не прекъсва чакането: отговорът идва по стария път', () => {
  const { relay, image, images, about } = waitingImage();
  relay.session(2);
  assert.deepEqual(about(), []);
  relay.emit('message', { t: 'image.paste', id: image.id, contentId: 'c1' });
  assert.deepEqual(about().map((m) => m.t), ['image.paste']);
  assert.equal(images(), 1);
});

test('паднала връзка или няма отговор: изходът е неизвестен и нищо не се праща пак', async () => {
  const lost = waitingImage();
  // LAN падна, а relay-ят е горе: сесия има, но отговорът вече няма откъде да дойде.
  lost.relay.session(2);
  lost.relay.emit('connection-lost', {});
  assert.deepEqual(lost.about(), [], 'друга връзка');
  lost.relay.emit('connection-lost', lost.relay.connection);
  const silent = waitingImage({ imagePasteTimeoutMs: 20 });
  await waitFor(() => silent.about().length, 'срокът');
  for (const { about, images } of [lost, silent]) {
    assert.deepEqual(about().map((m) => [m.t, m.kind, m.code]), [['error', 'image.paste', 'image_lost']]);
    assert.match(about()[0].message, /Не знам дали картинката е стигнала/);
    assert.equal(images(), 1);
  }
});

test('паднала LAN връзка се съобщава и когато relay-ят поема веднага', async (t) => {
  const lanMock = await startMock();
  t.after(() => lanMock.stop());
  const c = connectHost(t, lanMock);
  await c.onPath('lan');
  await c.open(CLAUDE);
  c.type('mock-image-silent');
  c.host.pasteImage({ contentId: CLAUDE, b64: jpeg, ref: 'r1' });
  await waitFor(() => lanMock.log().includes('image pasted,'), 'картинката при Mac-а');
  c.type('mock-lan-off');
  const error = await c.message({ t: 'error', ref: 'r1' });
  assert.equal(error.code, 'image_lost');
});
