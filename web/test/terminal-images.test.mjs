// Картинките в изхода (kitty graphics) на път към страницата. Същите случаи като `KittyFilterTest`,
// `TerminalImagesTest` и `TerminalPoolImagesTest` в Android.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { setFlagsFromString } from 'node:v8';
import { runInNewContext } from 'node:vm';
import { KittyFilter } from '../src/kitty-filter.mjs';
import { TerminalImages } from '../src/terminal-images.mjs';
import { cell, command, hiddenCell, png, pngBytes, transmit } from './helpers/kitty.mjs';

setFlagsFromString('--expose-gc');
const gc = runInNewContext('gc');

const b64 = (value) => Buffer.from(value).toString('base64');

/** Изходът за xterm.js и събитията от парчетата, подадени едно след друго на `filter`. */
function run(filter, ...chunks) {
  const got = chunks.map((chunk) => filter.accept(b64(chunk)));
  return {
    text: Buffer.concat(got.map((g) => Buffer.from(g.b64 ?? '', 'base64'))).toString('utf8'),
    events: got.flatMap((g) => g.events),
  };
}

const runNew = (...chunks) => run(new KittyFilter(), ...chunks);

test('обикновен изход минава същият, без ново кодиране', () => {
  const filter = new KittyFilter();
  for (const text of ['ls\r\n\x1b[31mчервено\x1b[0m', 'a\u0305 \x1b]0;заглавие\x07', 'емоджи 🙂 \x1b(B']) {
    assert.deepEqual(filter.accept(b64(text)), { b64: b64(text), events: [] }, text);
  }
});

test('картинка на части и клетките ѝ: данните излизат от изхода, а клетките стават невидими', () => {
  const stream = `преди${transmit(9397550, png())}${command('a=p,U=1,q=2,i=9397550,c=16,r=8,p=1')}\x1b[38;2;143;101;46m` +
    `${cell(0x305, 0x305)}${cell(0x30e, 0x1d244, 0x310)}${cell()}след`;
  assert.deepEqual(runNew(stream), {
    text: `преди\x1b[38;2;143;101;46m${hiddenCell(0, 0)}${hiddenCell(2, 296, 3)}${hiddenCell()}след`,
    events: [{ t: 'image', id: 9397550, png: png(), cols: 24, rows: 8 }, { t: 'placement', id: 9397550, cols: 16, rows: 8 }],
  });
});

test('поток, срязан на което и да е място, дава същото', () => {
  const stream = Buffer.from(`a${transmit(7, png())}${cell(0x305, 0x30d)}${cell(0x30d, 0x1d244, 0x30e)}${cell()}\x1b[0mя\x1b_Xдруга\x1b\\${command('a=d,d=I,i=7').replace('\x1b\\', '\u009c')}край`);
  const whole = runNew(stream);
  assert.equal(whole.events.length, 2);
  for (let at = 1; at < stream.length; at++) {
    assert.deepEqual(runNew(stream.subarray(0, at), stream.subarray(at)), whole, `срез на ${at}`);
  }
  assert.deepEqual(runNew(...Array.from(stream, (byte) => Buffer.from([byte]))), whole, 'по байт');
});

test('приема се само PNG с данни в потока и в граници', () => {
  const rejected = {
    'суров RGBA': transmit(1, png(), 'a=T,U=1,i=1,f=32,s=4,v=4'),
    'файл': transmit(1, png(), 'a=T,U=1,i=1,f=100,t=f'),
    'компресия': transmit(1, png(), 'a=T,U=1,i=1,f=100,o=z'),
    'без id': transmit(1, png(), 'a=T,U=1,f=100'),
    'не е PNG': transmit(1, b64(Buffer.alloc(80))),
    'не е base64 след размера': transmit(1, `${png()}${'\0'.repeat(8)}`),
    'срязан размер': transmit(1, b64(pngBytes().subarray(0, 22))),
    'огромна страна': transmit(1, png({ width: 9000 })),
    'много пиксели': transmit(1, png({ width: 8000, height: 8000 })),
    'нулев размер': transmit(1, png({ width: 0 })),
    'много ключове': transmit(1, png(), `a=T,U=1,f=100,i=1${',p=1'.repeat(1000)}`),
    'над 4 MB': transmit(1, png({ body: 4 * 1024 * 1024 }), undefined, 4096),
    'над 4 MB в една команда': transmit(1, png({ body: 5 * 1024 * 1024 }), undefined, Infinity),
  };
  const filter = new KittyFilter();
  for (const [name, stream] of Object.entries(rejected)) {
    assert.deepEqual(run(filter, `а${stream}б`), { text: 'аб', events: [] }, name);
  }
  assert.equal(run(filter, transmit(2, png())).events.length, 1, 'следващата минава');
});

test('прекъсната команда не поглъща изхода след нея и разваля картинката', () => {
  for (const [stop, text] of [['\x18', 'ok'], ['\x1b[1m', '\x1b[1mok'], ['\u0085', '\u0085ok'], ['т', 'тok']]) {
    assert.equal(runNew(`\x1b_Ga=T,i=1;iVB${stop}ok`).text, text);
    const [first, ...rest] = transmit(5, png()).split(/(?<=\x1b\\)/);
    assert.deepEqual(runNew(`${first}\x1b_Gm=1;AAAA${stop}${rest.join('')}`).events, [], JSON.stringify(stop));
  }
  const [first, ...rest] = transmit(5, png()).split(/(?<=\x1b\\)/);
  assert.equal(runNew(first + command('i=31,s=1,v=1,a=q,t=d,f=24;AAAA') + rest.join('')).events.length, 1, 'въпрос не прекъсва');
  for (const other of ['a=d', 'a=d,d=A', 'a=d,d=i,i=5', 'a=p,i=5,c=3,r=2']) assert.deepEqual(runNew(command(other)).events, [], other);
});

// ---- какво и кога стига до страницата ----

const shown = (id, image = png()) => ({ t: 'image.show', contentId: 'A', id, b64: image, cols: 24, rows: 8 });
const attached = (contentId = 'A') => ({ t: 'attached', id: 1, contentId, cols: 80, rows: 24 });
const out = (text, contentId = 'A') => ({ t: 'out', contentId, b64: b64(text) });
const dropped = (id) => ({ t: 'image.drop', contentId: 'A', id });
const list = (...contentIds) => ({ t: 'list', repos: [{ worktrees: [{ tabs: contentIds.map((contentId) => ({ contentId })) }] }] });

/** Картинките на закачен таб „A“, в чийто изход вече е дошла картинка 5. */
function withImage() {
  const images = new TerminalImages();
  images.frames(attached());
  images.frames(out(transmit(5, png())));
  return images;
}

test('новата картинка е преди изхода си, старата си отива след него, а друго място не праща данните пак', () => {
  const images = withImage();
  assert.deepEqual(images.frames(out(`${command('a=d,d=I,i=5')}${transmit(6, png())}клетки`)), [shown(6), out('клетки'), dropped(5)]);
  assert.deepEqual(images.frames(out(command('a=p,U=1,i=6,c=10,r=4'))), [{ t: 'image.place', contentId: 'A', id: 6, cols: 10, rows: 4 }]);
  assert.deepEqual(images.frames(out('само текст')), [out('само текст')]);
  const state = { t: 'state' };
  assert.deepEqual(images.frames(state), [state], 'другите съобщения минават същите');
});

test('нова страница получава картинките отново, а затворен таб и друг Mac ги махат', () => {
  const images = withImage();
  assert.deepEqual(images.frames(attached()), [attached()], 'нов attach на същата страница');
  images.frames({ t: 'released', contentId: 'A' });
  assert.deepEqual(images.frames(list('A', 'B')), [list('A', 'B')]);
  assert.deepEqual(images.frames(attached()), [shown(5), attached()]);

  // Един списък без таба може да е стар.
  images.frames({ t: 'released', contentId: 'A' });
  images.frames(list('B'));
  images.frames(list('A', 'B'));
  images.frames(list('B'));
  assert.deepEqual(images.frames(attached()), [shown(5), attached()], 'само един поред');
  images.frames({ t: 'released', contentId: 'A' });
  images.frames(list('B'));
  images.frames(list('B'));
  assert.deepEqual(images.frames(attached()), [attached()], 'затворен таб');
  const other = withImage();
  other.clear();
  assert.deepEqual(other.frames(attached()), [attached()], 'друг Mac');
});

test('половин команда от стария поток не поглъща екрана на новия attach', () => {
  const images = withImage();
  images.frames(out('\x1b_Ga=T,U=1,f=100,i=9,m=1;iVBOR'));
  images.frames(attached());
  assert.deepEqual(images.frames(out('screen')), [out('screen')]);
});

test('над тавана излизат най-старите, а по таб са до определен брой', () => {
  const images = new TerminalImages({ capChars: png().length * 3, perTerminal: 2 });
  images.frames(attached());
  images.frames(attached('B'));
  for (const id of [1, 2]) images.frames(out(transmit(id, png())));
  assert.deepEqual(images.frames(out(transmit(3, png()))), [shown(3), dropped(1)]);
  for (const id of [1, 2]) images.frames(out(transmit(id, png()), 'B'));
  images.frames({ t: 'released', contentId: 'A' });
  assert.deepEqual(images.frames(attached()), [shown(3), attached()]);
});

test('паметта не расте с изхода: празни части и картинки, извадени заради друг таб', () => {
  const heapMb = () => {
    gc();
    return process.memoryUsage().heapUsed / 1024 / 1024;
  };
  for (const part of ['', 'A']) {
    const filter = new KittyFilter();
    filter.accept(b64('\x1b_Ga=T,i=1,f=100,m=1;iVBOR\x1b\\'));
    const tiny = b64(`\x1b_Gm=1;${part}\x1b\\`.repeat(10_000));
    const before = heapMb();
    for (let i = 0; i < 100; i++) filter.accept(tiny);
    const grown = heapMb() - before;
    assert.deepEqual(run(filter, 'край').text, 'край');
    assert.ok(grown < 5, `части „${part}“: ${grown} MB`);
  }

  const images = new TerminalImages({ capChars: 4 * 1024 * 1024 });
  const start = heapMb();
  for (let tab = 0; tab < 8; tab++) {
    images.frames(attached(`tab-${tab}`));
    images.frames(out(transmit(1, png({ width: tab + 1, body: 2 * 1024 * 1024 }), undefined, 4096), `tab-${tab}`));
  }
  assert.ok(heapMb() - start < 10, `осем таба: ${heapMb() - start} MB`);
});
