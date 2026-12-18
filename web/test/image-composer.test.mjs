// Картинките на страницата: в полето чакат „Enter“, а поставените в терминала тръгват веднага. Вървят
// една по една; при провал приетите ги няма, а останалите не тръгват.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { IMAGE_UNREADABLE, ImageComposer, imageRefusal } from '../public/image-composer.js';

const settled = () => new Promise((r) => setImmediate(r));

function compose({ reduce = async (file) => `b64-${file}`, up = true } = {}) {
  const sent = [];
  const shown = [];
  const composer = new ImageComposer({
    reduce,
    send: (message) => {
      if (up) sent.push(message);
      return up;
    },
    nextRef: () => `ref-${sent.length + 1}`,
    notify: (text) => shown.push(text),
    changed: () => {},
  });
  return { composer, sent, shown, ...observe(composer, sent) };
}

function observe(composer, sent) {
  return {
    statuses: () => composer.drafts.map((d) => `${d.b64} ${d.status}`),
    /** Отговорът за последната пратена картинка. */
    async reply(error) {
      composer.settle(`ref-${sent.length}`, error);
      await settled();
    },
  };
}

const REFUSED = { message: 'the image could not be saved on the Mac', code: 'image_failed' };

// ---- в полето ----

test('картинките в полето чакат sendDrafts, после тръгват една по една и излизат от полето', async () => {
  const { composer, sent, statuses, reply } = compose();
  composer.addDrafts(['a', 'b', 'x']);
  await settled();
  assert.deepEqual(statuses(), ['b64-a ready', 'b64-b ready', 'b64-x ready']);
  composer.removeDraft(composer.drafts[2].id);
  assert.deepEqual(sent, []);

  const done = composer.sendDrafts('c1');
  await settled();
  assert.deepEqual(sent, [{ t: 'image.paste', contentId: 'c1', b64: 'b64-a', ref: 'ref-1' }]);
  assert.equal(composer.progress(), 'Пращам картинка 1 от 2…');
  composer.settle('чужд ref');
  await settled();
  assert.equal(sent.length, 1);
  await reply();
  assert.deepEqual(statuses(), ['b64-b sending']);
  assert.equal(composer.progress(), 'Пращам картинка 2 от 2…');
  assert.equal(await composer.sendDrafts('c1'), false, 'второ пращане, докато първото тече');
  await reply();
  assert.equal(await done, true);
  assert.deepEqual([statuses(), composer.progress(), sent.length], [[], null, 2]);
});

test('провалена картинка и следващите остават с причината, а ново пращане не повтаря приетата', async () => {
  const { composer, sent, shown, statuses, reply } = compose();
  composer.addDrafts(['a', 'b', 'c']);
  const done = composer.sendDrafts('c1');
  await settled();
  await reply();
  await reply(REFUSED);
  assert.equal(await done, false);
  assert.deepEqual(statuses(), ['b64-b failed', 'b64-c ready']);
  assert.equal(composer.drafts[0].message, REFUSED.message);
  assert.deepEqual(shown, [REFUSED.message], 'полето може да е скрито');

  const again = composer.sendDrafts('c1');
  await settled();
  await reply();
  await reply();
  assert.equal(await again, true);
  assert.deepEqual(sent.map((m) => m.b64), ['b64-a', 'b64-b', 'b64-b', 'b64-c']);
});

test('изчезнала връзка: пратената е с неизвестен изход, а смаляваната още не тръгва', async () => {
  const waiting = compose();
  waiting.composer.addDrafts(['a', 'b']);
  const done = waiting.composer.sendDrafts('c1');
  await settled();
  waiting.composer.drop();
  assert.equal(await done, false);
  assert.deepEqual(waiting.statuses(), ['b64-a unknown', 'b64-b ready']);
  assert.match(waiting.composer.drafts[0].message, /Не знам дали картинката е стигнала/);
  assert.equal(waiting.sent.length, 1);

  let finish;
  const slow = compose({ reduce: () => new Promise((r) => { finish = r; }) });
  slow.composer.addDrafts(['a']);
  const slowDone = slow.composer.sendDrafts('c1');
  await settled();
  slow.composer.drop();
  finish('b64');
  assert.equal(await slowDone, false);
  assert.deepEqual([slow.sent, slow.statuses()], [[], ['b64 failed']]);
});

test('картинка, чакаща зад полето, не тръгва след изчезнала връзка', async () => {
  const { composer, sent, shown } = compose();
  composer.addDrafts(['a']);
  const done = composer.sendDrafts('c1');
  await settled();
  composer.sendNow(['b', 'c'], 'c1');
  composer.drop();
  assert.equal(await done, false);
  await settled();
  assert.deepEqual(sent.map((m) => m.b64), ['b64-a']);
  assert.match(shown.at(-1), /не е изпратена\. Неизпратени остават: 1/);
  assert.equal(composer.busy, false);
});

test('нечетим файл остава в полето с причината и спира реда, докато не бъде махнат', async () => {
  let fail;
  const { composer, sent, shown, statuses } = compose({ reduce: () => new Promise((_, reject) => { fail = reject; }) });
  composer.addDrafts(['a']);
  const done = composer.sendDrafts('c1');
  await settled();
  fail(new Error('decode'));
  assert.equal(await done, false);
  assert.deepEqual([sent, shown, statuses()], [[], [IMAGE_UNREADABLE], ['null failed']]);
  // Ново „Enter“ не бива да прати реда без нея.
  assert.equal(await composer.sendDrafts('c1'), false);
  assert.equal(composer.drafts[0].message, IMAGE_UNREADABLE);
  composer.removeDraft(composer.drafts[0].id);
  assert.equal(await composer.sendDrafts('c1'), true);
});

test('картинките се смаляват една по една: голяма снимка заема десетки MB', async () => {
  const running = [];
  const { composer, statuses } = compose({ reduce: (file) => new Promise((done) => running.push(() => done(file))) });
  composer.addDrafts(['a', 'b']);
  await settled();
  assert.equal(running.length, 1);
  running[0]();
  await settled();
  assert.equal(running.length, 2);
  running[1]();
  await settled();
  assert.deepEqual(statuses(), ['a ready', 'b ready']);
});

// ---- веднага ----

test('картинка в терминала тръгва веднага, след вече чакащите, а полето не се пипа', async () => {
  const { composer, sent, statuses, reply } = compose();
  composer.addDrafts(['поле']);
  composer.sendNow(['a', 'b'], 'c1');
  await settled();
  assert.equal(composer.progress(), 'Пращам картинка 1 от 2…');
  composer.sendNow(['c'], 'c1');
  await reply();
  assert.equal(composer.progress(), 'Пращам картинка 2 от 3…');
  await reply();
  await reply();
  assert.deepEqual(sent.map((m) => m.b64), ['b64-a', 'b64-b', 'b64-c']);
  assert.deepEqual([composer.busy, statuses()], [false, ['b64-поле ready']]);

  // Поставена, докато полето се праща: след него.
  const done = composer.sendDrafts('c1');
  await settled();
  composer.sendNow(['d'], 'c1');
  await reply();
  assert.equal(await done, true);
  await settled();
  assert.equal(sent.at(-1).b64, 'b64-d');
});

test('при провал на картинка, пратена веднага, следващите не тръгват и съобщението казва колко са', async () => {
  const refused = compose();
  refused.composer.sendNow(['a', 'b', 'c'], 'c1');
  await settled();
  await refused.reply(REFUSED);
  assert.equal(refused.sent.length, 1);
  assert.deepEqual(refused.shown, ['the image could not be saved on the Mac. Неизпратени остават: 2']);
  assert.equal(refused.composer.busy, false);

  const unreadable = compose({ reduce: async () => { throw new Error('decode'); } });
  unreadable.composer.sendNow(['a'], 'c1');
  await settled();
  assert.deepEqual([unreadable.sent, unreadable.shown], [[], [IMAGE_UNREADABLE]]);

  const down = compose({ up: false });
  down.composer.sendNow(['a'], 'c1');
  await settled();
  assert.match(down.shown[0], /не е изпратена/);
});

test('картинка има само при image.paste в caps и таб, в който може да се пише', () => {
  const writable = { readOnly: false };
  assert.equal(imageRefusal(['image.paste'], writable), null);
  assert.equal(imageRefusal(['image.paste'], undefined), null, 'табът още не е в списъка');
  assert.match(imageRefusal(['watch'], writable), /не приема картинки/);
  assert.match(imageRefusal(null, writable), /не е свързан/);
  assert.match(imageRefusal(['image.paste'], { readOnly: true }), /само за четене/);
});
