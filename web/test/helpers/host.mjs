// Клиентът на сървъра (`RelayClient` + `HostController`) срещу mock-а: страницата е тестът.
import { HostController } from '../../src/host-controller.mjs';
import { RelayClient } from '../../src/relay-client.mjs';
import { b64, waitFor } from './mock.mjs';

/**
 * Свързва се с `target`; спира се в края на теста и при падане — иначе висящата връзка спира
 * `npm test`. `options` са на `HostController`.
 */
export function connectHost(t, target, { hostId = null, settings = target.settings, ...options } = {}) {
  const relay = new RelayClient({ timing: { lanRetryFirstMs: 300, lanRetryMaxMs: 600 } });
  const sent = recordSent(relay);
  const host = new HostController(relay, { listIntervalMs: 60_000, ...options });
  const messages = [];
  host.on('message', (m) => messages.push(m));
  t.after(() => {
    host.setActive(false);
    relay.stop();
  });
  relay.configure(settings, hostId);
  const c = { relay, host, sent, messages, ...received(messages), ...macLog(target) };
  return { ...c, ...pageActions(c) };
}

function recordSent(relay) {
  const sent = [];
  const send = relay.sendTracked.bind(relay);
  relay.sendTracked = (message) => {
    sent.push(message);
    return send(message);
  };
  return sent;
}

/** Какво е стигнало до страницата. */
function received(messages) {
  const about = (type, contentId) => messages.filter((m) => m.t === type && m.contentId === contentId);
  return {
    attachedFor: (contentId) => about('attached', contentId).length,
    released: () => messages.filter((m) => m.t === 'released').map((m) => m.contentId),
    /** Изходът на терминала досега. */
    text: (contentId) => about('out', contentId).map((m) => Buffer.from(m.b64, 'base64').toString('utf8')).join(''),
    /** Първото съобщение, което отговаря на полетата. */
    message: (fields, timeoutMs) => waitFor(
      () => messages.find((m) => Object.entries(fields).every(([name, value]) => m[name] === value)),
      JSON.stringify(fields),
      timeoutMs,
    ),
  };
}

/** Какво е стигнало до Mac-а: кадрите от даден тип в лога на mock-а след `from`, по желание за един терминал. */
function macLog(target) {
  const framesOn = (endpoint) => (from, type, contentId) => target.log().slice(from).split('\n')
    .filter((l) => l.includes(`message received, endpoint: ${endpoint}, type: ${type},`) &&
      (contentId === undefined || l.includes(`"contentId":"${contentId}"`)));
  return { mark: () => target.log().length, frames: framesOn('client'), lanFrames: framesOn('lan') };
}

function pageActions({ relay, host, attachedFor }) {
  return {
    /** Чака пътя („relay“ или „lan“) с `caps` по него: дотогава сесията може да се смени. */
    async onPath(path) {
      host.setActive(true);
      await waitFor(() => relay.state.hostSession != null && relay.state.path === path && relay.state.caps, `${path} с caps`, 10_000);
    },
    /** Отваря таба и чака неговия `attached` (`times` — кой подред). */
    async open(contentId, times = 1) {
      host.open(contentId);
      await waitFor(() => attachedFor(contentId) === times, `attached ${contentId}`);
    },
    /** Пише ред във видимия таб. */
    type: (line) => host.input(b64(`${line}\r`), host.openContentId),
  };
}
