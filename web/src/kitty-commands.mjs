// Командите на kitty graphics от един поток, както в `KittyCommands` на Android. Идват от програма в
// терминала, затова са недоверени: приема се само PNG с данни в самия поток, в граници. Отговор към
// програмата няма — дава го Ghostty на Mac-а.

/** 4 MB PNG в base64. */
export const MAX_PNG_BASE64 = Math.floor((4 * 1024 * 1024) / 3) * 4;
/** Ключовете са няколко десетки знака. */
export const MAX_KEYS_LENGTH = 1024;

/** Програмите режат по 4096 знака; милиони дребни части биха заели много пъти повече памет от картинката. */
const MAX_PARTS = 20_000;
const MAX_ID = 0xffffffff;
/** Толкова номера има таблицата на kitty за ред и колона. */
const MAX_CELLS = 297;
const MAX_SIDE = 8192;
const MAX_PIXELS = 16_000_000;
const PNG_HEADER_BYTES = 24;
const PNG_START = Buffer.from('\x89PNG\r\n\x1a\n', 'latin1');

/** Цяло число от 1 до `max`; иначе 0. */
function numberIn(text, max) {
  const value = /^\d+$/.test(text ?? '') ? Number(text) : 0;
  return value <= max ? value : 0;
}

const isDirectPng = (keys) => keys.get('f') === '100' && (keys.get('t') ?? 'd') === 'd' && !keys.has('o');
const isContinuation = (keys) => [...keys.keys()].every((key) => key === 'm' || key === 'q');

/** Подписът и размерът са в първите 24 байта; самата картинка я декодира страницата. */
function isAcceptedPng(base64) {
  if (!/^[A-Za-z0-9+/=]+$/.test(base64)) return false;
  const head = Buffer.from(base64.slice(0, (PNG_HEADER_BYTES / 3) * 4), 'base64');
  if (head.length < PNG_HEADER_BYTES || !head.subarray(0, 8).equals(PNG_START) || head.toString('latin1', 12, 16) !== 'IHDR') return false;
  const width = head.readUInt32BE(16);
  const height = head.readUInt32BE(20);
  return width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE && width * height <= MAX_PIXELS;
}

/** Команда за вече пратена картинка: мястото ѝ или изтриване. */
function aboutSent(action, keys, place) {
  if (action === 'p' && keys.get('U') === '1') return { t: 'placement', ...place };
  // Само това маха данните на картинка с такива клетки по id.
  if (action === 'd' && keys.get('d') === 'I') return { t: 'delete', id: place.id };
  return null;
}

export class KittyCommands {
  /** Картинка, която идва на части; `png` е `null`, ако не е от приеманите. */
  #transfer = null;

  /** Част от картинката е загубена: останалите не бива да се слепят без нея. */
  abort() {
    this.#transfer = null;
  }

  /** `{t: 'image' | 'placement' | 'delete', id, …}` или `null`. */
  accept(command) {
    const split = command.indexOf(';');
    const control = split < 0 ? command : command.slice(0, split);
    if (control.length > MAX_KEYS_LENGTH) {
      this.abort();
      return null;
    }
    const payload = split < 0 ? '' : command.slice(split + 1);
    const keys = new Map(control.split(',').map((pair) => [pair.split('=', 1)[0], pair.slice(pair.indexOf('=') + 1)]));
    if (this.#transfer && isContinuation(keys)) return this.#append(keys, payload);
    if (keys.get('a') === 'q') return null;
    this.abort();
    return this.#start(keys, payload);
  }

  #start(keys, payload) {
    const id = numberIn(keys.get('i'), MAX_ID);
    const place = { id, cols: numberIn(keys.get('c'), MAX_CELLS), rows: numberIn(keys.get('r'), MAX_CELLS) };
    const action = keys.get('a') ?? 't';
    if (action === 't' || action === 'T') {
      this.#transfer = { ...place, png: id && isDirectPng(keys) ? '' : null, parts: 0 };
      return this.#append(keys, payload);
    }
    return id ? aboutSent(action, keys, place) : null;
  }

  #append(keys, payload) {
    const transfer = this.#transfer;
    const tooMuch = ++transfer.parts > MAX_PARTS || (transfer.png?.length ?? 0) + payload.length > MAX_PNG_BASE64;
    transfer.png = tooMuch || transfer.png == null ? null : transfer.png + payload;
    if (keys.get('m') === '1') return null;
    this.abort();
    const { id, png, cols, rows } = transfer;
    return png && isAcceptedPng(png) ? { t: 'image', id, png, cols, rows } : null;
  }
}
