import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { LanPath } from '../src/lan-path.mjs';
import { CLOSED_PORT, waitFor } from './helpers/mock.mjs';

const KEY = 'test-key';
const FP = 'ab'.repeat(32);
const FP_MAC = crypto.createHmac('sha256', Buffer.from(KEY, 'utf8')).update('supacode-lan-fp-v1:' + FP).digest('hex');

test('lan.failed носи кода на грешката, за да се види защо LAN не мина', async () => {
  const lines = [];
  const log = { debug() {}, warn() {}, error() {}, info: (event, fields) => lines.push({ event, fields }) };
  const timing = { lanRetryFirstMs: 60_000, lanRetryMaxMs: 60_000, lanConnectTimeoutMs: 500, pingIntervalMs: 60_000, silenceLimitMs: 60_000 };
  const events = { opened() {}, text() {}, closed() {}, askHello() {} };
  const path = new LanPath({ timing, events, log });

  path.offer({ lan: { addrs: ['127.0.0.1'], port: CLOSED_PORT, fp: FP, fpMac: FP_MAC } }, { apiKey: KEY });
  const failed = await waitFor(() => lines.find((l) => l.event === 'lan.failed'), 'lan.failed');
  path.reset();

  assert.equal(failed.fields.reasons, 'ECONNREFUSED');
  assert.equal(failed.fields.addresses, 1);
});
