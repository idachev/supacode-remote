// Пуска `tools/mock-host.mjs` на свободни портове, с LAN на 127.0.0.1 и един Mac („Mock Mac“,
// MOCK_SINGLE_HOST) зад стар relay (MOCK_OLD_RELAY: без списък, всички при единствения Mac) —
// изборът на Mac се тества отделно. Иска `tools/node_modules` (`cd tools && npm install`). Редовете на лога са
// „съобщение, поле: стойност“ — виж `log()` в mock-а.
import { spawn } from 'node:child_process';
import net from 'node:net';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const MOCK = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'tools', 'mock-host.mjs');

/** Средата на mock-а със стар Mac (`default`, без `caps`) зад нов relay с няколко Mac-а. */
export const LEGACY = { lan: false, env: { MOCK_SINGLE_HOST: '0', MOCK_OLD_RELAY: '0', MOCK_LEGACY: '1' } };

export const pause = (ms) => new Promise((r) => setTimeout(r, ms));
export const b64 = (text) => Buffer.from(text).toString('base64');

/** Порт, на който никой не слуша и който паралелен тест не може да вземе: опитът е `ECONNREFUSED`. */
export const CLOSED_PORT = 1;

/** Порт, на който в момента никой не слуша. */
async function freePort() {
  const server = net.createServer();
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const { port } = server.address();
  await new Promise((r) => server.close(r));
  return port;
}

/** `env` е за тестове на няколко Mac-а: напр. `MOCK_SINGLE_HOST: '0', MOCK_OLD_RELAY: '0'`. */
export async function startMock(options = {}, attempts = 3) {
  try {
    return await launchMock(options);
  } catch (error) {
    // Портът е свободен при избора, но паралелен тест може да го вземе преди mock-а.
    if (attempts === 1 || !error.message.includes('EADDRINUSE')) throw error;
    return startMock(options, attempts - 1);
  }
}

async function launchMock({ lan = true, key = 'test-key', env = {} }) {
  const port = await freePort();
  const lanPort = await freePort();
  const proc = spawn(process.execPath, [MOCK], {
    env: {
      ...process.env, PORT: String(port), LAN_PORT: String(lanPort), LAN_ADDRS: '127.0.0.1', LAN: lan ? '1' : '0', KEY: key,
      MOCK_SINGLE_HOST: '1', MOCK_OLD_RELAY: '1', MOCK_OFFLINE_MS: '1500',
      ...env,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  // И при грешка преди `stop()`: иначе shell-овете на mock-а остават след тестовете.
  process.once('exit', () => proc.kill());
  const log = collectLog(proc);
  await untilStarted(proc, log, ['mock host listening', ...(lan ? ['lan endpoint listening'] : [])]);
  return {
    port, lanPort, key, log,
    connectionKey: `http://127.0.0.1:${port}/${key}`,
    settings: { baseUrl: `http://127.0.0.1:${port}`, apiKey: key },
    stop: () => new Promise((r) => {
      if (proc.exitCode !== null || proc.signalCode !== null) return r();
      proc.once('exit', r);
      proc.kill();
    }),
  };
}

/** Всичко, което процесът е написал досега. */
function collectLog(proc) {
  let log = '';
  const append = (d) => { log += d.toString(); };
  proc.stdout.on('data', append);
  proc.stderr.on('data', append);
  return () => log;
}

function untilStarted(proc, log, lines) {
  return new Promise((resolve, reject) => {
    const fail = (reason) => {
      clearTimeout(timer);
      proc.kill();
      reject(new Error(`mock ${reason}:\n${log()}`));
    };
    const timer = setTimeout(() => fail('не тръгна'), 15_000);
    proc.stdout.on('data', () => {
      if (!lines.every((line) => log().includes(line))) return;
      clearTimeout(timer);
      resolve();
    });
    // `close`, не `exit`: чак тогава логът е целият.
    proc.once('close', (code) => fail(`спря (${code})`));
  });
}

/** Чака, докато `predicate()` стане вярно; иначе грешка с описанието. */
export async function waitFor(predicate, what, timeoutMs = 8_000) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    // `await`: проверка в браузъра връща Promise, а той винаги е „истина“.
    const value = await predicate();
    if (value) return value;
    await pause(20);
  }
  throw new Error(`не дочаках: ${what}`);
}
