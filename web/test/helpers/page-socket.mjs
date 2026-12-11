// Страницата на браузъра откъм сървъра: WebSocket към `/ws` и всичко, което е получила.
import WebSocket from 'ws';

export function pageSocket(port, { origin = `http://localhost:${port}`, host = `localhost:${port}` } = {}) {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/ws`, { headers: { Origin: origin, Host: host } });
  const got = [];
  ws.on('message', (d) => got.push(JSON.parse(d.toString())));
  /** `true` или HTTP статусът на отказа. */
  const opened = new Promise((resolve, reject) => {
    ws.on('open', () => resolve(true));
    ws.on('unexpected-response', (_req, res) => resolve(res.statusCode));
    ws.on('error', reject);
  });
  return { ws, got, opened, send: (m) => ws.send(JSON.stringify(m)), last: (t) => got.filter((m) => m.t === t).at(-1) };
}
