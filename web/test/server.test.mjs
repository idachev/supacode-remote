// Локалният сървър: проверките на Host и Origin, „Настройка“ и втората страница.
import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, stat, writeFile } from 'node:fs/promises';
import http from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createServer } from '../src/http-server.mjs';
import { b64, pause, startMock, waitFor } from './helpers/mock.mjs';
import { pageSocket } from './helpers/page-socket.mjs';

const mock = await startMock();
const configDir = await mkdtemp(join(tmpdir(), 'supacode-web-'));
const build = { sha: 'abc1234', dirty: false, startedAt: '2026-11-20T05:04:23.000Z' };
const app = createServer({ port: 0, configDir, build });
const port = await app.listen();
after(async () => {
  await app.close();
  await mock.stop();
});

function status(path, host) {
  return new Promise((resolve, reject) => {
    http.get({ host: '127.0.0.1', port, path, headers: { Host: `${host}:${port}` } }, (res) => {
      res.resume();
      resolve(res.statusCode);
    }).on('error', reject);
  });
}

/** Отворена страница; затваря се в края на теста. */
async function openPage(t) {
  const p = pageSocket(port);
  t.after(() => p.ws.close());
  assert.equal(await p.opened, true);
  await waitFor(() => p.last('state'), 'state');
  return p;
}

/** Отворена страница със сесия с Mac-а. */
async function openLivePage(t) {
  const p = await openPage(t);
  await waitFor(() => p.last('state').hostSession != null, 'сесия');
  return p;
}

test('страницата и WebSocket-ът се дават само за localhost', async () => {
  assert.equal(await status('/', 'localhost'), 200);
  assert.equal(await status('/vendor/xterm.js', '127.0.0.1'), 200);
  assert.equal(await status('/', 'evil.example.com'), 403);
  assert.equal(await status('/../src/config-store.mjs', 'localhost'), 404);
  assert.equal(await status('/%2e%2e/package.json', 'localhost'), 404);
  for (const bad of [{ origin: 'https://evil.example.com' }, { host: `evil.example.com:${port}` }, { origin: 'null' }]) {
    assert.equal(await pageSocket(port, bad).opened, 403, JSON.stringify(bad));
  }
});

test('страницата може да се инсталира: manifest с името и иконите в обявените размери', async () => {
  const get = async (path) => {
    const res = await fetch(`http://localhost:${port}${path}`);
    assert.equal(res.status, 200, path);
    return { type: res.headers.get('content-type'), body: Buffer.from(await res.arrayBuffer()) };
  };
  const page = (await get('/')).body.toString('utf8');
  const { type, body } = await get(/rel="manifest" href="([^"]+)"/.exec(page)[1]);
  assert.match(type, /^application\/manifest\+json/);
  const manifest = JSON.parse(body.toString('utf8'));
  assert.deepEqual([manifest.name, manifest.display, manifest.start_url, manifest.scope], ['Supacode Remote', 'standalone', '/', '/']);
  const touch = { src: /rel="apple-touch-icon" href="([^"]+)"/.exec(page)[1], sizes: '180x180' };
  for (const { src, sizes } of [...manifest.icons, touch]) {
    const icon = await get(src);
    assert.equal(icon.type, 'image/png', src);
    assert.equal(`${icon.body.readUInt32BE(16)}x${icon.body.readUInt32BE(20)}`, sizes, src);
  }
});

function postImage(body, headers = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({
      host: '127.0.0.1', port, path: '/image/jpeg', method: 'POST',
      headers: { Host: `localhost:${port}`, Origin: `http://localhost:${port}`, ...headers },
    }, (res) => {
      res.resume();
      resolve(res.statusCode);
    });
    req.on('error', reject);
    req.end(body);
  });
}

test('картинка за преобразуване се приема само от страницата, а нечетима е отказ', async () => {
  for (const bad of [{ Origin: 'https://evil.example.com' }, { Host: `evil.example.com:${port}` }]) {
    assert.equal(await postImage('x', bad), 403, JSON.stringify(bad));
  }
  assert.equal(await postImage('не съм картинка'), 415);
  assert.equal(await status('/image/jpeg', 'localhost'), 404);
});

test('лош ключ за връзка — грешка и нищо не се записва, а верният е във файл 0600 и не стига до страницата', async (t) => {
  const p = await openPage(t);
  assert.equal(p.last('state').configured, false);
  // Страницата знае кой код върти сървърът.
  assert.deepEqual(p.last('state').build, build);
  const setup = async (connectionKey) => {
    const before = p.got.length;
    p.send({ t: 'setup', connectionKey });
    return (await waitFor(() => p.got.slice(before).find((m) => m.t === 'setup.result'), 'setup.result')).ok;
  };
  const file = join(configDir, 'config.json');
  assert.equal(await setup('relay.example.com'), false);
  await assert.rejects(stat(file));

  assert.equal(await setup(mock.connectionKey), true);
  assert.equal((await stat(file)).mode & 0o777, 0o600);
  assert.equal((await stat(configDir)).mode & 0o777, 0o700);
  assert.equal(JSON.parse(await readFile(file, 'utf8')).connectionKey, mock.connectionKey);
  await waitFor(() => p.last('state')?.hostSession != null, 'сесия с host-а');
  await waitFor(() => p.last('list'), 'list');
  for (const m of p.got) assert.ok(!JSON.stringify(m).includes(mock.key), `ключът изтече в ${m.t}`);
  assert.equal(p.last('state').relayLabel, `http://127.0.0.1:${mock.port}`);
});

test('втора страница взима управлението, първата може да си го върне', async (t) => {
  const a = await openLivePage(t);
  a.send({ t: 'open', contentId: 'content-shell-main' });
  await waitFor(() => a.last('attached'), 'attached на A');

  const b = await openPage(t);
  await waitFor(() => a.last('replaced'), 'replaced за A');
  // Входът от A вече не стига до Mac-а.
  const before = mock.log().length;
  a.send({ t: 'input', b64: b64('echo from-a\r'), contentId: 'content-shell-main' });
  await pause(200);
  assert.ok(!mock.log().slice(before).includes('from-a'));

  b.send({ t: 'open', contentId: 'content-idle' });
  await waitFor(() => b.last('attached')?.contentId === 'content-idle', 'attached на B');

  a.send({ t: 'takeover' });
  await waitFor(() => b.last('replaced'), 'replaced за B');
  a.send({ t: 'open', contentId: 'content-shell-main' });
  await waitFor(() => a.got.filter((m) => m.t === 'attached').length === 2, 'нов attached на A');
});

test('нов ключ за връзка чисти таба и списъка на страницата', async (t) => {
  const p = await openLivePage(t);
  p.send({ t: 'open', contentId: 'content-shell-main' });
  await waitFor(() => p.last('attached'), 'attached');
  // Същият ключ — нищо не се чисти.
  p.send({ t: 'setup', connectionKey: mock.connectionKey });
  await waitFor(() => p.got.filter((m) => m.t === 'setup.result').length === 1, 'setup.result');
  assert.equal(p.last('reset'), undefined);
  assert.equal(app.host.openContentId, 'content-shell-main');
  // Друг ключ (relay-ят го отказва) — табът и списъкът са на стария.
  p.send({ t: 'setup', connectionKey: `http://127.0.0.1:${mock.port}/other-key` });
  await waitFor(() => p.last('reset'), 'reset');
  assert.equal(app.host.openContentId, null);
  assert.equal(app.host.lastList, null);
  await waitFor(() => p.last('state')?.connection === 'unauthorized', 'unauthorized');
  p.send({ t: 'setup', connectionKey: mock.connectionKey });
  await waitFor(() => p.last('state')?.hostSession != null, 'пак сесия');
});

test('записан счупен ключ — сървърът тръгва и иска нов ключ', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'supacode-web-bad-'));
  await writeFile(join(dir, 'config.json'), JSON.stringify({ connectionKey: 'https://example.com:bad/key' }));
  const other = createServer({ port: 0, configDir: dir });
  t.after(() => other.close());
  const otherPort = await other.listen();
  const p = pageSocket(otherPort);
  const state = await waitFor(() => p.last('state'), 'state');
  assert.equal(state.configured, false);
});

test('null, масив или число от страницата не спират сървъра', async (t) => {
  const p = await openPage(t);
  for (const text of ['null', '[]', '5', '"x"', '{']) p.ws.send(text);
  await pause(200);
  // Сървърът е жив: нова страница получава state.
  await openPage(t);
});

// Ред, който Node не прати (табът още не е закачен, напр. при смяна на пътя), се връща на
// страницата с текста си: тя го слага пак в полето и казва защо.
test('отказан ред се връща на страницата с текста', async (t) => {
  const p = await openLivePage(t);
  p.send({ t: 'line', text: 'echo kl5', contentId: 'content-shell-main' });
  const refused = await waitFor(() => p.got.find((m) => m.t === 'error' && m.kind === 'line'), 'отказ за реда');
  assert.equal(refused.text, 'echo kl5');
  assert.equal(refused.contentId, 'content-shell-main');
});
