// УА2: кои табове току-що започнаха да чакат вход — само те дават известие.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AwaitingTracker } from '../public/awaiting-tracker.js';

const tab = (contentId, activity, title = 'claude') => ({ contentId, title, agents: activity ? [{ activity }] : [] });
const list = (...tabs) => ({ repos: [{ name: 'supacode', worktrees: [{ name: 'main', tabs }] }] });

test('известие дава само преходът към „чака вход“, веднъж, а първият списък само запомня', () => {
  const tracker = new AwaitingTracker();
  const started = (...tabs) => tracker.update(list(...tabs)).map((t) => t.contentId);
  assert.deepEqual(started(tab('a', 'awaitingInput'), tab('b', 'busy')), []);
  const [found] = tracker.update(list(tab('a', 'awaitingInput'), tab('b', 'awaitingInput')));
  assert.equal(found.contentId, 'b');
  assert.equal(found.title, 'supacode · main · claude');
  assert.deepEqual(started(tab('a', 'awaitingInput'), tab('b', 'awaitingInput')), []);
  // След работа агентът пак чака — пак известие; нов таб, който чака, също.
  assert.deepEqual(started(tab('a', 'busy')), []);
  assert.deepEqual(started(tab('a', 'awaitingInput'), tab('n', 'awaitingInput')), ['a', 'n']);
  // Нов Mac или ключ: следващият списък пак само запомня.
  tracker.reset();
  assert.deepEqual(started(tab('a', 'awaitingInput'), tab('m', 'awaitingInput')), []);
});
