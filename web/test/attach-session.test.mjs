// `AttachSession` с фалшив host (unit) и с истинските `RelayClient` + `HostController` срещу mock-а.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import { AttachSession, CLEAR, RESTORE, sizeTitle } from '../src/attach-session.mjs';
import { listTabs } from '../src/attach-tabs.mjs';
import { connectHost } from './helpers/host.mjs';
import { startMock, waitFor } from './helpers/mock.mjs';

class FakeHost extends EventEmitter {
  constructor() {
    super();
    this.calls = [];
    this.lastAttachId = null;
    for (const name of ['setActive', 'open', 'close', 'input', 'resize']) {
      this[name] = (...args) => { this.calls.push([name, ...args]); return true; };
    }
  }
}

const b64 = (s) => Buffer.from(s, 'binary').toString('base64');

function setup({ local = { cols: 100, rows: 30 } } = {}) {
  const host = new FakeHost();
  const chunks = [];
  const session = new AttachSession({ host, contentId: 'c1', write: (buf) => chunks.push(Buffer.from(buf)), localSize: () => local });
  const written = () => Buffer.concat(chunks).toString('binary');
  const exits = [];
  session.on('exit', (e) => exits.push(e));
  return { session, host, written, exits, clear: () => { chunks.length = 0; } };
}

const utf8 = (s) => Buffer.from(s, 'utf8').toString('binary');

const attached = { t: 'attached', contentId: 'c1', cols: 120, rows: 40 };
const out = (text, contentId = 'c1') => ({ t: 'out', contentId, b64: b64(text) });

test('start отваря таба, attached чисти екрана, а изходът минава през филтъра на въпросите', () => {
  const { session, host, written, clear } = setup();
  session.start();
  assert.deepEqual(host.calls, [['setActive', true], ['open', 'c1']]);
  host.emit('message', out('x', 'c2'));
  assert.equal(written(), '', 'кадър за друг таб');
  host.emit('message', attached);
  assert.equal(written(), CLEAR + utf8('\x1b]2;Mac 120×40 · тук 100×30\x07'));
  clear();
  host.emit('message', out('a\x1b[6nb'));
  assert.equal(written(), 'ab');
  clear();
  // Нов път: пак чисти преди redraw-а.
  host.emit('message', attached);
  assert.ok(written().startsWith(CLEAR));
});

test('заглавието е с двата размера и следва и Mac-а, и прозореца', () => {
  assert.equal(sizeTitle(null, { cols: 1, rows: 2 }), '\x1b]2;Mac ? · тук 1×2\x07');
  const local = { cols: 100, rows: 30 };
  const { session, host, written, clear } = setup({ local });
  session.start();
  host.emit('message', attached);
  clear();
  host.emit('message', { t: 'size', contentId: 'c1', cols: 80, rows: 24 });
  assert.equal(written(), utf8('\x1b]2;Mac 80×24 · тук 100×30\x07'));
  clear();
  local.cols = 90;
  session.localResized();
  assert.equal(written(), utf8('\x1b]2;Mac 80×24 · тук 90×30\x07'));
});

test('входът отива към таба, Ctrl+] и r праща resize, а Ctrl+] и q завършва с изход', () => {
  const { session, host, exits } = setup();
  session.input(Buffer.from('ls\r'));
  session.input(Buffer.from('\x1dr', 'binary'));
  session.input(Buffer.from('\x1dq', 'binary'));
  assert.deepEqual(host.calls, [['input', b64('ls\r'), 'c1'], ['resize', { contentId: 'c1', cols: 100, rows: 30 }]]);
  assert.deepEqual(exits, [{ code: 0, reason: 'quit' }]);
});

test('detached завършва с причината', () => {
  const { session, host, exits } = setup();
  session.start();
  host.emit('message', { t: 'detached', contentId: 'c1', reason: 'ended' });
  assert.deepEqual(exits, [{ code: 0, reason: 'ended' }]);
});

// Ревю F7: Mac-ът отговаря на неуспешен attach с грешка с id, без contentId.
test('грешка за текущия attach завършва с нейния текст, а чужда — не', () => {
  const { session, host, exits } = setup();
  session.start();
  host.lastAttachId = 7;
  host.emit('message', { t: 'error', id: 3, contentId: null, message: 'x', code: null });
  assert.deepEqual(exits, []);
  host.emit('message', { t: 'error', id: 7, contentId: null, message: 'unknown content c1', code: null });
  assert.deepEqual(exits, [{ code: 1, reason: 'error', message: 'unknown content c1' }]);
});

test('stop затваря таба и връща терминала', () => {
  const { session, host, written } = setup();
  session.start();
  session.stop();
  assert.deepEqual(host.calls.slice(-2), [['close'], ['setActive', false]]);
  assert.ok(written().endsWith(RESTORE));
  // Ревю F9: вложени kitty push-ове; pop с голямо N нулира целия stack (Ghostty FlagStack.pop).
  assert.ok(RESTORE.includes('\x1b[<99u'));
});

test('срещу mock-а: echo стига до таба и обратно', async (t) => {
  const mock = await startMock({ lan: false });
  t.after(() => mock.stop());
  const { host, onPath } = connectHost(t, mock);
  await onPath('relay');
  const [tab] = listTabs(await waitFor(() => host.lastList, 'list'));
  const chunks = [];
  const session = new AttachSession({ host, contentId: tab.contentId, write: (buf) => chunks.push(Buffer.from(buf)), localSize: () => ({ cols: 80, rows: 24 }) });
  session.start();
  const text = () => Buffer.concat(chunks).toString('utf8');
  await waitFor(() => text().startsWith(CLEAR), 'attached');
  session.input(Buffer.from('echo supa-$((40+2))\r'));
  await waitFor(() => text().includes('supa-42'), 'изходът от echo');
  session.stop();
});
