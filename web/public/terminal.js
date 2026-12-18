// xterm.js за един таб на Mac-а. Страницата държи по един за всеки жив терминал (ДЗ23): скритите
// са в същия контейнер с `hidden` и пак получават изхода, за да е връщането без мрежа.
//
// Размерът е винаги на Mac-а (`attached` и `size`): страницата никога не сменя колоните и
// редовете, а избира шрифта така, че те да влязат в мястото. Само новият таб тръгва с размер от
// браузъра (`gridAt`), защото `tab.new` го приема (ОП27).
//
// Клавиатурата отива направо в xterm.js и от `onData` към PTY-то. xterm.js обаче сам отговаря
// на въпросите на програмата (DA, позиция на курсора и др.), а на Mac-а отговаря и Ghostty —
// втори отговор би влязъл в PTY-то като текст. Затова тези въпроси се спират в parser-а на
// xterm.js, преди той да напише отговор.

import { clipboardText } from './osc52.js';
import { findUrls, isWebUrl, wrappedLine } from './terminal-links.js';
import { moveSelection, selectionKey, selectionStep } from './selection-keys.js';

/** От `/vendor/terminal-images.js`: картинките в изхода и текстът без клетките им. */
const { TerminalImages } = window;

const MIN_FONT = 6;
const MAX_FONT = 22;
const BASE_FONT = 14;

/** Отчетите за фокус (`CSI I` / `CSI O`): Ghostty на Mac-а ги праща за своя прозорец. */
const FOCUS_REPORTS = new Set(['\x1b[I', '\x1b[O']);

function decode(b64) {
  const bin = atob(b64);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

export function toB64(bytes) {
  let bin = '';
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(bin);
}

export const encodeText = (text) => toB64(new TextEncoder().encode(text));

/**
 * Клавишите, които Ghostty на Mac-а на собственика праща по свой начин (`~/.config/ghostty/config`):
 * - Ctrl+буква по мястото на клавиша (US позиция), за да работи и на кирилица (БДС фонетична:
 *   Ctrl+Ц е ^C). I/J/M/O са изпуснати: техните C0 кодове са Tab/LF/CR/SI.
 * - Shift+Enter и Option+Enter пращат ESC+CR (нов ред в Claude Code и Grok).
 */
export function ghosttyKey(e) {
  return newlineKey(e) ?? ctrlLetter(e);
}

function newlineKey(e) {
  const plainEnter = e.key === 'Enter' && !e.ctrlKey && !e.metaKey;
  return plainEnter && (e.shiftKey || e.altKey) ? '\x1b\r' : null;
}

function ctrlLetter(e) {
  if (!e.ctrlKey || e.altKey || e.metaKey || e.shiftKey) return null;
  const m = /^Key([A-Z])$/.exec(e.code ?? '');
  if (!m || 'IJMO'.includes(m[1])) return null;
  return String.fromCharCode(m[1].charCodeAt(0) - 64);
}

const XTERM_OPTIONS = {
  cols: 80,
  rows: 24,
  scrollback: 5000,
  fontFamily: 'Menlo, "SF Mono", Monaco, monospace',
  fontSize: BASE_FONT,
  lineHeight: 1.0,
  cursorBlink: false,
  convertEol: false,
  // Option пише специалните знаци, както в Supacode (Ghostty без `macos-option-as-alt`);
  // маркиране при програма с мишка — с Option.
  macOptionIsMeta: false,
  macOptionClickForcesSelection: true,
  minimumContrastRatio: 1,
  theme: { background: '#1e1e1e', foreground: '#d4d4d4', cursor: '#d4d4d4', selectionBackground: '#264f78' },
};

/** Mouse report в старото X10 кодиране: байтове, не UTF-8. */
function binaryToB64(data) {
  const bytes = new Uint8Array(data.length);
  for (let i = 0; i < data.length; i++) bytes[i] = data.charCodeAt(i) & 0xff;
  return toB64(bytes);
}

export class TerminalView {
  /** Кога е натиснат задържаният Shift+стрелка: от него зависи крачката. */
  #holdStart = null;

  constructor(container, area, { onInput, onClipboard }) {
    this.container = container;
    this.area = area;
    this.onInput = onInput;
    this.onClipboard = onClipboard;
    this.term = new window.Terminal(XTERM_OPTIONS);
    this.term.open(container);
    this.images = new TerminalImages(this.term, () => this.term.element.querySelector('.xterm-screen'));
    this.#blockReplies();
    this.#wireClipboard();
    this.#wireInput();
    this.#wireLinks();
    // Скрит терминал няма размер и `fit()` го прескача; вписва се при `show(true)`.
    this.observer = new ResizeObserver(() => this.fit());
    this.observer.observe(area);
  }

  /**
   * Показва или скрива терминала. Показаният се вписва наново (мястото може да се е сменило) и се
   * рисува в следващия кадър: докато е скрит, xterm.js не рисува изхода му.
   */
  show(visible) {
    this.container.hidden = !visible;
    if (!visible) return;
    this.fit();
    this.term.refresh(0, this.term.rows - 1);
  }

  /** Терминалът е пуснат (LRU, затворен таб, нов ключ): xterm.js и елементът му се махат. */
  dispose() {
    this.observer.disconnect();
    this.term.dispose();
    this.container.remove();
  }

  #wireInput() {
    this.term.onData((data) => {
      if (!FOCUS_REPORTS.has(data)) this.onInput(encodeText(data));
    });
    this.term.onBinary((data) => this.onInput(binaryToB64(data)));
    this.term.attachCustomKeyEventHandler((e) => this.#onKey(e));
  }

  /**
   * OSC 52: копираното в програмата отива в clipboard-а на лаптопа; `true` — без отговор към PTY-то.
   * ⌘C върху маркираното минава без празното в началото и края: хваща се преди xterm.js (capture),
   * който иначе слага маркираното както е, с празните клетки и редове около него.
   */
  #wireClipboard() {
    this.term.parser.registerOscHandler(52, (data) => {
      const text = clipboardText(data);
      if (text) this.onClipboard(text);
      return true;
    });
    this.container.addEventListener('copy', (e) => {
      if (!this.term.hasSelection()) return;
      e.clipboardData.setData('text/plain', TerminalImages.plainText(this.term.getSelection()).trim());
      e.preventDefault();
      e.stopPropagation();
    }, true);
  }

  /**
   * http/https адресите в терминала се отварят с клик в нов таб на браузъра. Маркирането с
   * мишката, което свършва върху адреса, не го отваря. OSC 8 линковете (`linkHandler`) минават
   * през същата проверка, без питането `confirm()` по подразбиране на xterm.js.
   *
   * xterm.js пази отговора на provider-а за реда под мишката, докато тя не мине на друг ред, и
   * след нов изход на същия ред. Затова при клик адресът се търси наново: стар адрес, който вече
   * не е на екрана, не се отваря.
   */
  #wireLinks() {
    this.term.options.linkHandler = { activate: (e, url) => this.#openLink(url, e) };
    this.term.registerLinkProvider({
      provideLinks: (lineNumber, callback) => {
        const row = lineNumber - 1;
        const links = this.#linksAround(row)
          .filter(({ first, last }) => first.y <= row && row <= last.y)
          .map((link) => this.#xtermLink(link));
        callback(links.length ? links : undefined);
      },
    });
  }

  /**
   * Програма, която следи мишката, получава и клика: тогава линкът е с ⌘+клик, както в Ghostty
   * (ЛК1), иначе всеки клик в нея би отварял и таб.
   */
  #openLink(url, e) {
    if (this.term.modes.mouseTrackingMode !== 'none' && !e?.metaKey) return;
    if (isWebUrl(url) && !this.term.hasSelection()) window.open(url, '_blank', 'noopener,noreferrer');
  }

  /** Линкът за xterm.js; при клик адресът трябва още да е на същото място. */
  #xtermLink({ first, last, lastWidth, url }) {
    return {
      // Диапазонът на xterm.js е 1-базиран и включва последната клетка (и на широк знак).
      range: { start: { x: first.x + 1, y: first.y + 1 }, end: { x: last.x + lastWidth, y: last.y + 1 } },
      text: url,
      activate: (e) => {
        const now = this.#linksAround(first.y);
        if (now.some((l) => l.url === url && l.first.x === first.x && l.first.y === first.y)) this.#openLink(url, e);
      },
    };
  }

  /** Адресите в реда `row` и в пренесените му части, с първата и последната им клетка. */
  #linksAround(row) {
    const buffer = this.term.buffer.active;
    const line = wrappedLine(buffer, row, TerminalImages.cellText);
    return findUrls(line.text).map(({ start, end, url }) => {
      const first = line.cells[start];
      const last = line.cells[end - 1];
      const lastWidth = buffer.getLine(last.y)?.getCell(last.x)?.getWidth() || 1;
      return { first, last, lastWidth, url };
    });
  }

  /** `false` — xterm.js да не обработва клавиша. ⌘ е на браузъра; Ctrl+⌘ хваща app.js по-рано. */
  #onKey(e) {
    if (e.metaKey) return false;
    if (e.type !== 'keydown') return true;
    if (this.#moveSelection(e)) return false;
    const bytes = ghosttyKey(e);
    if (bytes == null) return true;
    e.preventDefault();
    this.onInput(encodeText(bytes));
    return false;
  }

  /**
   * Shift+← / Shift+→ (с Option — началото) местят маркираното вместо да стигнат до PTY-то; без
   * маркирано клавишът си отива към програмата. Задържан над 2 s, мести по 10 знака.
   */
  #moveSelection(e) {
    const key = this.term.hasSelection() ? selectionKey(e) : null;
    if (!key) return false;
    e.preventDefault();
    if (!e.repeat || this.#holdStart == null) this.#holdStart = e.timeStamp;
    const step = key.sign * selectionStep(e.timeStamp - this.#holdStart);
    const next = moveSelection(this.#selectionRange(), key.end, step);
    const cols = this.term.cols;
    this.term.select(next.start % cols, Math.floor(next.start / cols), next.end - next.start);
    return true;
  }

  /** Маркираното в клетки, броени ред по ред; краят е изключен, както го дава xterm.js. */
  #selectionRange() {
    const { start, end } = this.term.getSelectionPosition();
    const cols = this.term.cols;
    return { start: start.y * cols + start.x, end: end.y * cols + end.x, cols, rows: this.term.buffer.active.length };
  }

  /**
   * Въпросите, на които xterm.js би отговорил през `onData`. Handler, който връща `true`, казва
   * „обработено“ и xterm.js не пише нищо. Задаване на цвят (OSC без `?`) минава нататък.
   */
  #blockReplies() {
    const p = this.term.parser;
    const swallow = () => true;
    p.registerCsiHandler({ final: 'c' }, swallow); // DA1
    p.registerCsiHandler({ prefix: '>', final: 'c' }, swallow); // DA2
    p.registerCsiHandler({ prefix: '=', final: 'c' }, swallow); // DA3
    p.registerCsiHandler({ final: 'n' }, swallow); // DSR: статус и позиция на курсора
    p.registerCsiHandler({ prefix: '?', final: 'n' }, swallow); // DECDSR
    p.registerCsiHandler({ intermediates: '$', final: 'p' }, swallow); // DECRQM
    p.registerCsiHandler({ prefix: '?', intermediates: '$', final: 'p' }, swallow); // DECRQM частен
    p.registerCsiHandler({ prefix: '>', final: 'q' }, swallow); // XTVERSION
    p.registerCsiHandler({ final: 't' }, swallow); // отчети за прозореца
    p.registerDcsHandler({ intermediates: '$', final: 'q' }, swallow); // DECRQSS
    p.registerEscHandler({ final: 'Z' }, swallow); // DECID; четенето с OSC 52 спира #wireClipboard
    for (const osc of [4, 10, 11, 12]) p.registerOscHandler(osc, (data) => data.includes('?'));
  }

  #cellRatio() {
    // Ширината и височината на клетка на 1 px шрифт, от текущия рендер.
    const screen = this.term.element?.querySelector('.xterm-screen');
    const font = this.term.options.fontSize;
    if (!screen || !font) return null;
    const rect = screen.getBoundingClientRect();
    if (!rect.width || !rect.height) return null;
    return { w: rect.width / this.term.cols / font, h: rect.height / this.term.rows / font };
  }

  #avail() {
    const style = getComputedStyle(this.area);
    return {
      w: this.area.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight),
      h: this.area.clientHeight - parseFloat(style.paddingTop) - parseFloat(style.paddingBottom),
    };
  }

  /** Шрифтът, при който колоните и редовете на Mac-а влизат в мястото. */
  fit() {
    const avail = this.#avail();
    if (avail.w <= 0 || avail.h <= 0) return;
    for (let i = 0; i < 4; i++) {
      const cell = this.#cellRatio();
      if (!cell) return;
      const want = Math.min(avail.w / (this.term.cols * cell.w), avail.h / (this.term.rows * cell.h));
      const next = Math.max(MIN_FONT, Math.min(MAX_FONT, Math.floor(want * 10) / 10));
      if (Math.abs(next - this.term.options.fontSize) < 0.05) break;
      this.term.options.fontSize = next;
    }
    // Клетките се закръглят: малко по-малко, докато влезе.
    const screen = this.term.element.querySelector('.xterm-screen');
    while (this.term.options.fontSize > MIN_FONT &&
      (screen.getBoundingClientRect().width > avail.w || screen.getBoundingClientRect().height > avail.h)) {
      this.term.options.fontSize = Math.round((this.term.options.fontSize - 0.1) * 10) / 10;
    }
  }

  /** Колко колони и редове влизат в мястото при шрифт `fontPx` — за нов таб и за бутона. */
  gridAt(fontPx) {
    const avail = this.#avail();
    const cell = this.#cellAt(fontPx);
    if (!cell || avail.w <= 0 || avail.h <= 0) return null;
    return {
      cols: Math.max(20, Math.min(500, Math.floor(avail.w / cell.w))),
      rows: Math.max(5, Math.min(200, Math.floor(avail.h / cell.h))),
    };
  }

  /**
   * Клетката, измерена при `fontPx`: рендерът закръгля размера ѝ за всеки шрифт, затова мащаб от
   * друг шрифт може да даде колона или ред повече, отколкото влиза. Шрифтът се връща веднага.
   */
  #cellAt(fontPx) {
    const before = this.term.options.fontSize;
    this.term.options.fontSize = fontPx;
    const ratio = this.#cellRatio();
    this.term.options.fontSize = before;
    return ratio ? { w: ratio.w * fontPx, h: ratio.h * fontPx } : null;
  }

  // `term.write` е асинхронен, а reset и resize — не. Затова те чакат в същата опашка (празен
  // запис с callback): изходът преди тях се изписва с размера, за който е.

  /** Нов attach: празен терминал с точния размер на Mac-а. */
  init(cols, rows) {
    this.term.write('', () => {
      this.term.reset();
      this.term.resize(cols, rows);
      this.fit();
    });
  }

  resize(cols, rows) {
    this.term.write('', () => {
      this.term.resize(cols, rows);
      this.fit();
    });
  }

  write(b64) {
    this.term.write(decode(b64));
  }

  showImage({ id, b64, cols, rows }) {
    this.images.show(id, { b64, cols, rows });
  }

  placeImage({ id, cols, rows }) {
    this.images.place(id, cols, rows);
  }

  /** В опашката след вече подадения изход: той може да е сменил клетките ѝ. */
  dropImage({ id }) {
    const image = this.images.get(id);
    this.term.write('', () => this.images.retire(id, image));
  }

  clear() {
    this.term.reset();
  }

  focus() {
    this.term.focus();
  }

  /** Целият текст: историята и екранът. */
  /** Колоните и редовете, които Mac-ът е дал последно. */
  size() {
    return { cols: this.term.cols, rows: this.term.rows };
  }

  allText() {
    const buffer = this.term.buffer.active;
    const lines = [];
    for (let i = 0; i < buffer.length; i++) lines.push(TerminalImages.plainText(buffer.getLine(i)?.translateToString(true) ?? ''));
    while (lines.length && lines.at(-1) === '') lines.pop();
    return lines.join('\n');
  }
}
