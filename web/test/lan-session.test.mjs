import { test, after } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import https from 'node:https';
import net from 'node:net';
import selfsigned from 'selfsigned';
import { WebSocketServer } from 'ws';
import { connectLan } from '../src/lan-session.mjs';
import { fingerprint } from '../src/lan-trust.mjs';
import { CLOSED_PORT, pause, waitFor } from './helpers/mock.mjs';

const KEY = 'test-key';

function identity(cn) {
  const pems = selfsigned.generate([{ name: 'commonName', value: cn }], { keySize: 2048, days: 30, algorithm: 'sha256' });
  const fp = fingerprint(new crypto.X509Certificate(pems.cert).raw);
  const fpMac = crypto.createHmac('sha256', Buffer.from(KEY, 'utf8')).update('supacode-lan-fp-v1:' + fp).digest('hex');
  return { ...pems, fp, fpMac };
}

const mac = identity('mac');
const stranger = identity('stranger');
const servers = [];

/** LAN endpoint като този на Mac-а. Пази всеки HTTP байт, който стигне до него след TLS. */
async function lanServer(id, { tlsVersion = 'TLSv1.3', rejectStatus = 0 } = {}) {
  const seen = { bytes: 0, auth: null, upgrades: 0 };
  const server = https.createServer({ key: id.private, cert: id.cert, minVersion: tlsVersion, maxVersion: tlsVersion });
  server.on('secureConnection', (socket) => socket.on('data', (d) => { seen.bytes += d.length; }));
  const wss = new WebSocketServer({ noServer: true });
  server.on('upgrade', (req, socket, head) => {
    seen.upgrades += 1;
    seen.auth = req.headers.authorization ?? null;
    if (rejectStatus) {
      socket.end(`HTTP/1.1 ${rejectStatus} Rejected\r\nContent-Length: 0\r\n\r\n`);
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => {
      ws.on('message', (d) => ws.send(`echo:${d}`));
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  servers.push(server);
  return { port: server.address().port, seen };
}

after(() => servers.forEach((s) => s.close()));

const info = (id, port) => ({ addrs: ['127.0.0.1'], port, fp: id.fp, fpMac: id.fpMac });

/** Опит за връзка: сесията (`null` — няма) и кодовете на неуспешните адреси. */
async function attempt(target, options) {
  const failed = [];
  const session = await connectLan(target, KEY, { ...options, onFailed: (reason) => failed.push(reason) });
  return { session, failed };
}

test('заковани сертификат — upgrade с ключа, текст в двете посоки и без неуспешен опит', async () => {
  const { port, seen } = await lanServer(mac);
  const got = [];
  const { session, failed } = await attempt(info(mac, port), { onText: (_s, t) => got.push(t) });
  assert.ok(session);
  assert.equal(seen.auth, `Bearer ${KEY}`);
  session.send('ping');
  await waitFor(() => got.length > 0, 'ехо');
  await pause(100);
  assert.deepEqual(got, ['echo:ping']);
  session.close();
  assert.deepEqual(failed, []);
});

test('чужд сертификат, TLS 1.2, отказ или затворен порт — няма връзка, а причината е с код, без адреса', async () => {
  const cases = [
    // fp и fpMac са на Mac-а, а на адреса седи друг сертификат: до сървъра не стига нито байт от
    // заявката с ключа.
    [await lanServer(stranger), /^LAN_PIN_MISMATCH$/, { bytes: 0, upgrades: 0 }],
    [await lanServer(mac, { tlsVersion: 'TLSv1.2' }), /^ERR_SSL_/, { upgrades: 0 }],
    [await lanServer(mac, { rejectStatus: 401 }), /^HTTP_401$/, {}],
    [{ port: CLOSED_PORT }, /^ECONNREFUSED$/, {}],
  ];
  for (const [{ port }, code] of cases) {
    const { session, failed } = await attempt(info(mac, port));
    assert.equal(session, null, `${code}`);
    assert.equal(failed.length, 1, `${code}`);
    assert.match(failed[0], code);
  }
  await pause(100);
  for (const [{ seen }, code, expected] of cases) {
    for (const [name, value] of Object.entries(expected)) assert.equal(seen[name], value, `${name} при ${code}`);
  }
});

test('грешен fpMac — никакъв опит за връзка', async () => {
  let connections = 0;
  const server = net.createServer((s) => { connections += 1; s.destroy(); });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  servers.push(server);
  const bad = { ...info(mac, server.address().port), fpMac: stranger.fpMac };
  assert.equal(await connectLan(bad, KEY), null);
  await pause(50);
  assert.equal(connections, 0);
});

test('пробва следващия адрес, ако първият не отговаря', async () => {
  const { port } = await lanServer(mac);
  // 192.0.2.1 е TEST-NET-1: не се стига до никого и опитът свършва с таймаута.
  const started = Date.now();
  const { session, failed } = await attempt({ ...info(mac, port), addrs: ['192.0.2.1', '127.0.0.1'] }, { timeoutMs: 300 });
  assert.ok(session);
  assert.equal(session.address, '127.0.0.1');
  assert.ok(Date.now() - started >= 250);
  session.close();
  // Таймаутът ни или отказ от мрежата, според машината — но точно един код.
  assert.equal(failed.length, 1);
  assert.match(failed[0], /^[A-Z0-9_]+$/);
});

test('невалиден адрес или порт от relay-а — без опит и без грешка, следващият адрес работи', async () => {
  const { port } = await lanServer(mac);
  const noTarget = await attempt({ ...info(mac, port), port: 70000 });
  assert.deepEqual(noTarget, { session: null, failed: ['LAN_NO_VALID_TARGET'] });
  assert.equal((await attempt({ ...info(mac, port), port: 'x' })).session, null);
  const { session } = await attempt({ ...info(mac, port), addrs: ['[', 'not an ip', '127.0.0.1'] });
  assert.ok(session);
  assert.equal(session.address, '127.0.0.1');
  session.close();
});
