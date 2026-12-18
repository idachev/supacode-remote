import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  ATTACH_LIMIT, CAPS, clientUrl, decode, encode, formatConnectionKey, parseConnectionKey, relayLabel,
} from '../src/protocol.mjs';

/** Кадрите `[текст, прочетеното]`: сравняват се само изброените полета. */
function assertDecodes(cases) {
  for (const [text, expected] of cases) {
    const message = decode(text);
    for (const [name, value] of Object.entries(expected)) assert.deepEqual(message[name], value, `${name} в ${text}`);
  }
}

// ---- адрес и ключ за връзка ----

test('адресът на relay-а става wss или ws към client, а без схема или host е грешка', () => {
  const cases = [
    ['https://relay.example.com', 'wss://relay.example.com/client'],
    ['http://10.0.2.2:8787', 'ws://10.0.2.2:8787/client'],
    ['ws://10.0.2.2:8787/', 'ws://10.0.2.2:8787/client'],
    ['  WSS://h  ', 'wss://h/client'],
    // client в края не се удвоява.
    ['https://h/client', 'wss://h/client'],
    ['https://h/sub/', 'wss://h/sub/client'],
    ...['', 'relay.example.com', 'ftp://h', 'https://', 'https://h:bad', 'https://h:99999', 'https://['].map((bad) => [bad, null]),
  ];
  for (const [base, url] of cases) assert.equal(clientUrl(base), url, base);
});

test('избраният Mac отива кодиран в host, а без избор query няма', () => {
  assert.equal(clientUrl('https://relay.example.com', '3f9a0c1d2e4b5a69'), 'wss://relay.example.com/client?host=3f9a0c1d2e4b5a69');
  assert.equal(clientUrl('https://h', 'a b'), 'wss://h/client?host=a%20b');
  assert.equal(clientUrl('https://h', null), 'wss://h/client');
  assert.equal(clientUrl('https://h', ''), 'wss://h/client');
});

test('ключът за връзка е адрес, по подразбиране https, и ключ след последната наклонена черта', () => {
  const cases = [
    ['  relay.example.com/abcde-fghij-klmno-pqrst-uvwxy-z2345\n', { baseUrl: 'https://relay.example.com', apiKey: 'abcde-fghij-klmno-pqrst-uvwxy-z2345' }],
    ['http://10.0.2.2:8787/test-key', { baseUrl: 'http://10.0.2.2:8787', apiKey: 'test-key' }],
    ['relay.example.com/sub/k', { baseUrl: 'https://relay.example.com/sub', apiKey: 'k' }],
    ...['', 'relay.example.com', 'relay.example.com/', '/abc', 'https:///abc', 'https://abc', 'ftp://h/k', ' / ',
      'https://example.com:bad/key', 'relay.example.com:70000/key'].map((bad) => [bad, null]),
  ];
  for (const [text, parsed] of cases) assert.deepEqual(parseConnectionKey(text), parsed, `'${text}'`);
  assert.equal(relayLabel('http://10.0.2.2:8787'), 'http://10.0.2.2:8787');
});

test('записани адрес и ключ стават ключ за връзка и обратно', () => {
  const old = { baseUrl: 'https://relay.example.com/', apiKey: 'abcde-fghij' };
  assert.equal(formatConnectionKey(old), 'relay.example.com/abcde-fghij');
  assert.deepEqual(parseConnectionKey(formatConnectionKey(old)), { baseUrl: 'https://relay.example.com', apiKey: 'abcde-fghij' });
  const local = { baseUrl: 'http://10.0.2.2:8787', apiKey: 'test-key' };
  assert.equal(formatConnectionKey(local), 'http://10.0.2.2:8787/test-key');
  assert.deepEqual(parseConnectionKey(formatConnectionKey(local)), local);
});

// ---- съобщения ----

test('ping, pong, счупен JSON, непознат тип и липсващо задължително поле не са съобщения', () => {
  for (const text of [
    'ping', 'pong', '{', '[]', '"x"', 'null', '{"t":"nope"}', '{"no":"t"}',
    '{"t":"out","b64":"aGk="}',
    '{"t":"attached","contentId":"c","cols":"x","rows":2}',
    '{"t":"worktree.new","id":7,"repositoryId":"r"}',
    '{"t":"worktree.delete","id":8}',
    // Съобщенията на отдалечения клиент в Supacode, които уеб app-ът не ползва.
    '{"t":"tab.close","id":1}', '{"t":"pane.split","id":1}', '{"t":"pane.close","id":1}',
  ]) assert.equal(decode(text), null, text);
});

test('relay казва дали Mac-ът е онлайн, а от нов relay — и кои Mac-ове има', () => assertDecodes([
  // Без hosts е стар relay, а празен списък е нов relay без Mac-ове.
  ['{"t":"relay","hostOnline":true}', { hostOnline: true, hosts: null, host: null }],
  ['{"t":"relay","hostOnline":false,"hosts":[]}', { hostOnline: false, hosts: [] }],
  ['{"t":"relay","hostOnline":true,"host":"h1","hosts":[{"id":"h1","name":"Office Mac","online":true},{"id":"default"}]}',
    { host: 'h1', hosts: [{ id: 'h1', name: 'Office Mac', online: true }, { id: 'default', name: null, online: false }] }],
]));

// `watch` и `attach keep` се ползват само ако са в `caps` на сокета.
test('hello пази hostId, lan, app и caps; стар host или грешен тип — без тях', () => {
  assertDecodes([
    ['{"t":"hello","v":1,"host":"Mock Mac","hostId":"h1","lan":{"addrs":["10.0.0.2"],"port":4,"fp":"aa","fpMac":"bb"}}',
      { host: 'Mock Mac', hostId: 'h1', lan: { addrs: ['10.0.0.2'], port: 4, fp: 'aa', fpMac: 'bb' } }],
    ['{"t":"hello","v":1}', { lan: null, app: null, caps: [] }],
    ['{"t":"hello","v":1,"app":"Supacode 0.11.5 (154)"}', { app: 'Supacode 0.11.5 (154)' }],
    ['{"t":"hello","v":1,"app":""}', { app: null }],
    ['{"t":"hello","v":1,"app":7}', { app: null }],
    ['{"t":"hello","v":1,"caps":["attach.keep","watch","layout"]}', { caps: ['attach.keep', 'watch', 'layout'] }],
    ['{"t":"hello","v":1,"caps":["watch",7]}', { caps: ['watch'] }],
    ['{"t":"hello","v":1,"caps":"watch"}', { caps: [] }],
  ]);
  assert.deepEqual(CAPS, { WATCH: 'watch', ATTACH_KEEP: 'attach.keep' });
});

test('error пази незадължителните `code` и `contentId`; стар host ги изпуска', () => {
  const cases = [
    ['{"t":"error","id":null,"message":"terminal did not start","code":"resize_failed","contentId":"c1"}',
      { t: 'error', id: null, message: 'terminal did not start', code: 'resize_failed', contentId: 'c1' }],
    ['{"t":"error","id":2,"code":"attach_limit","contentId":"c9","message":"too many attached terminals"}',
      { t: 'error', id: 2, message: 'too many attached terminals', code: ATTACH_LIMIT, contentId: 'c9' }],
    ['{"t":"error","id":3,"message":"not attached"}', { t: 'error', id: 3, message: 'not attached', code: null, contentId: null }],
  ];
  for (const [text, expected] of cases) assert.deepEqual(decode(text), expected);
  assert.equal(decode('{"t":"error","message":"x","code":5,"contentId":{}}').code, null);
});

test('другите отговори на Mac-а', () => {
  const cases = [
    ['{"t":"out","contentId":"c","b64":"aGk="}', { t: 'out', contentId: 'c', b64: 'aGk=' }],
    ['{"t":"worktree.new","id":7,"repositoryId":"r","worktreeId":"/w/x","name":"x","tabId":"t","contentId":"c"}',
      { t: 'worktree.new', id: 7, repositoryId: 'r', worktreeId: '/w/x', name: 'x', tabId: 't', contentId: 'c' }],
    ['{"t":"worktree.new","id":7,"repositoryId":"r","worktreeId":"/w/x","name":"x"}',
      { t: 'worktree.new', id: 7, repositoryId: 'r', worktreeId: '/w/x', name: 'x', tabId: null, contentId: null }],
    ['{"t":"image.paste","id":11,"contentId":"c"}', { t: 'image.paste', id: 11, contentId: 'c' }],
    ['{"t":"worktree.delete","id":8,"worktreeId":"/w/x","repositoryId":"r"}', { t: 'worktree.delete', id: 8, worktreeId: '/w/x', repositoryId: 'r' }],
    ['{"t":"watch","id":5,"on":true}', { t: 'watch', id: 5, on: true }],
    ['{"t":"watch","id":6,"on":false}', { t: 'watch', id: 6, on: false }],
    ['{"t":"watch"}', { t: 'watch', id: null, on: false }],
  ];
  for (const [text, expected] of cases) assert.deepEqual(decode(text), expected);
});

test('encode пише JSON', () => {
  for (const text of [
    '{"t":"list","id":1}',
    '{"t":"watch","id":5,"on":true}',
    '{"t":"attach","id":2,"contentId":"c","scrollback":500,"keep":true}',
    '{"t":"attach","id":2,"contentId":"c","scrollback":500}',
  ]) assert.equal(encode(JSON.parse(text)), text);
});

// ---- пропуснати елементи ----
//
// Лош елемент на масив се пропуска сам, не целият кадър, и се докладва с пътя си — и в `list`, и в
// `hello`, и в `relay`. Същите случаи като в `ProtocolCodecTest` на телефона.

/** Чете кадъра и проверява, че са пропуснати точно `skipped`. */
function decodeSkipping(text, ...skipped) {
  const paths = [];
  const reply = decode(text, (path) => paths.push(path));
  assert.deepEqual(paths, skipped, text);
  return reply;
}

const worktreesSkipping = (worktrees, ...skipped) =>
  decodeSkipping(`{"t":"list","repos":[{"id":"r","name":"repo","worktrees":[${worktrees}]}]}`, ...skipped).repos[0].worktrees;

const tabsSkipping = (tabs, ...skipped) => worktreesSkipping(`{"id":"w","name":"main","tabs":[${tabs}]}`, ...skipped)[0].tabs;

test('лош таб или агент се пропуска сам', () => {
  const noContentId = tabsSkipping('{"id":"t1","contentId":"c1"},{"id":"t2"},{"id":"t3","contentId":"c3"}', 'repos[0].worktrees[0].tabs[1]');
  assert.deepEqual(noContentId.map((t) => t.contentId), ['c1', 'c3']);

  const wrongType = tabsSkipping(
    '{"id":"t1","contentId":"c1","focused":"yes"},{"id":"t2","contentId":"c2","title":null}',
    'repos[0].worktrees[0].tabs[0]',
  );
  assert.deepEqual(wrongType.map((t) => t.id), ['t2']);

  // `busy` на таба минава до екрана; стар host го изпуска, а грешен тип прави таба лош.
  const busy = tabsSkipping(
    '{"id":"t1","contentId":"c1","busy":true},{"id":"t2","contentId":"c2"},{"id":"t3","contentId":"c3","busy":"yes"}',
    'repos[0].worktrees[0].tabs[2]',
  );
  assert.deepEqual(busy.map((tab) => [tab.id, tab.busy]), [['t1', true], ['t2', undefined]]);

  const badAgent = tabsSkipping(
    '{"id":"t1","contentId":"c1","agents":[{"agent":"claude"},{"agent":"codex","activity":"idle"}]}',
    'repos[0].worktrees[0].tabs[0].agents[0]',
  );
  assert.deepEqual(badAgent[0].agents, [{ agent: 'codex', activity: 'idle' }]);
});

test('worktree, repository, секция или loadFailure с лошо поле се пропуска, другите остават', () => {
  // Непознатите полета се пазят (`layout` от отдалечения клиент в Supacode).
  assert.deepEqual(worktreesSkipping('{"id":"w","name":"main","layout":{"x":1}}')[0].layout, { x: 1 });
  const notArray = worktreesSkipping('{"id":"bad","name":"bad","tabs":"x"},{"id":"w","name":"main"}', 'repos[0].worktrees[0]');
  assert.deepEqual(notArray.map((w) => w.id), ['w']);

  const { repos } = decodeSkipping(`{"t":"list","repos":[
    {"name":"no id"},
    {"id":"r","name":"repo","rowIds":["w",{}],"worktrees":[{"id":"x"},{"id":"w","name":"main"}]}]}`,
  'repos[0]', 'repos[1].rowIds[1]', 'repos[1].worktrees[0]');
  assert.deepEqual(repos.map((r) => r.id), ['r']);
  assert.deepEqual(repos[0].rowIds, ['w']);
  assert.deepEqual(repos[0].worktrees.map((w) => w.id), ['w']);

  const list = decodeSkipping(`{"t":"list","repos":[],"sections":[{"title":"no kind"},{"kind":"active","worktreeIds":["a",{},"b"]}],
    "loadFailures":[{"message":"no id"},{"repositoryId":"r2","message":"boom"}]}`,
  'sections[0]', 'sections[1].worktreeIds[1]', 'loadFailures[0]');
  assert.deepEqual(list.sections, [{ kind: 'active', worktreeIds: ['a', 'b'] }]);
  assert.deepEqual(list.loadFailures, [{ repositoryId: 'r2', message: 'boom' }]);

  assert.equal(decode('{"t":"list","repos":{"id":"r"}}'), null, 'repos не е масив');
});

test('лош елемент в caps, lan addrs или hosts се пропуска сам', () => {
  const hello = decodeSkipping(`{"t":"hello","v":1,"caps":["watch",5,"attach.keep"],
    "lan":{"addrs":["10.0.0.2",{}],"port":8788,"fp":"ab","fpMac":"cd"}}`, 'caps[1]', 'lan.addrs[1]');
  assert.deepEqual(hello.caps, ['watch', 'attach.keep']);
  assert.deepEqual(hello.lan.addrs, ['10.0.0.2']);
  const relay = decodeSkipping('{"t":"relay","hostOnline":true,"hosts":[{"id":"a"},{"name":"no id"}]}', 'hosts[1]');
  assert.deepEqual(relay.hosts.map((h) => h.id), ['a']);
});
