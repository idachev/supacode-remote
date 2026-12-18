// Вади картинките (kitty graphics) от изхода на един терминал, преди той да стигне до xterm.js: командите
// стават събития, а клетките им — невидим текст (`kitty-placeholders.mjs`). Команда или знак може да е срязан
// между два `out`, затова недовършеното чака следващия. Правилата са като в `KittyFilter` на Android.

import { KittyCommands, MAX_KEYS_LENGTH, MAX_PNG_BASE64 } from './kitty-commands.mjs';
import { HIDDEN_CELL, HIDDEN_MARKS, MAX_MARKS, PLACEHOLDER } from './kitty-placeholders.mjs';

const COMMAND_START = '\x1b_G';
/** Началото на команда или клетка, цяло или срязано от края на изхода. */
const START = new RegExp(`${COMMAND_START}|${PLACEHOLDER}|\\x1b_?$|\\xf4(?:\\x8e\\xbb?)?$`, 'g');
/** Всичко друго в тялото е ASCII. Знак извън него прекъсва командата, както в xterm.js. */
const BODY_STOP = /[\x18\x1a\x1b\x80-\xff]/g;
/** `ESC \` и `U+009C`. */
const STRING_ENDS = ['\x1b\\', '\xc2\x9c'];
const MAX_COMMAND_CHARS = MAX_PNG_BASE64 + MAX_KEYS_LENGTH;

function search(pattern, text, from) {
  pattern.lastIndex = from;
  return pattern.exec(text);
}

function utf8Length(lead) {
  if (lead >= 0xf0) return 4;
  if (lead >= 0xe0) return 3;
  return lead >= 0xc0 ? 2 : 1;
}

export class KittyFilter {
  #commands = new KittyCommands();
  /** Недовършеният край на предишния `out`. */
  #carry = '';
  /** Тялото на командата, докато сме в нея; иначе `null`. */
  #command = null;
  /** Командата е над тавана: поглъща се докрай, но не се пази. */
  #oversized = false;
  /** Колко знака с номера още може да има последната клетка; те може да са и в следващия `out`. */
  #marksLeft = 0;

  /** `b64` е изходът за xterm.js; `null` — няма какво да се пише. */
  accept(b64) {
    const chunk = Buffer.from(b64, 'base64').toString('latin1');
    // Почти всеки изход: минава същият низ, без ново кодиране.
    if (this.#isBetweenCommands() && !search(START, chunk, 0)) return { b64, events: [] };
    const input = this.#carry + chunk;
    this.#carry = '';
    const out = [];
    const events = [];
    for (let at = 0; at < input.length;) at = this.#read(input, at, out, events);
    const text = out.join('');
    return { b64: text ? Buffer.from(text, 'latin1').toString('base64') : null, events };
  }

  #isBetweenCommands() {
    return !this.#carry && this.#command == null && !this.#marksLeft;
  }

  /** Чете от `at`; връща откъде да се продължи. */
  #read(input, at, out, events) {
    if (this.#command != null) return this.#readCommand(input, at, events);
    if (this.#marksLeft) return this.#readMark(input, at, out);
    return this.#readText(input, at, out);
  }

  #readText(input, at, out) {
    const start = search(START, input, at);
    out.push(input.slice(at, start?.index));
    if (!start) return input.length;
    const end = start.index + start[0].length;
    if (start[0] === COMMAND_START) {
      this.#command = '';
      this.#oversized = false;
      return end;
    }
    if (start[0] !== PLACEHOLDER) return this.#keep(input, start.index);
    out.push(HIDDEN_CELL);
    this.#marksLeft = MAX_MARKS;
    return end;
  }

  #keep(input, at) {
    this.#carry = input.slice(at);
    return input.length;
  }

  /** Номерът на клетката, ако знакът от `at` е такъв. Клетката вече е написана: xterm.js го добавя към нея. */
  #readMark(input, at, out) {
    const end = at + utf8Length(input.charCodeAt(at));
    if (end > input.length) return this.#keep(input, at);
    const mark = HIDDEN_MARKS.get(input.slice(at, end));
    if (!mark) {
      this.#marksLeft = 0;
      return at;
    }
    out.push(mark);
    this.#marksLeft--;
    return end;
  }

  #readCommand(input, at, events) {
    const stop = search(BODY_STOP, input, at);
    const end = stop?.index ?? input.length;
    this.#append(input.slice(at, end));
    if (!stop) return end;
    if (stop[0] === '\x18' || stop[0] === '\x1a') {
      this.#dropCommand();
      return end + 1;
    }
    if (end + 1 === input.length) return this.#keep(input, end);
    if (!STRING_ENDS.includes(input.slice(end, end + 2))) {
      this.#dropCommand();
      return end;
    }
    const event = this.#finishCommand();
    if (event) events.push(event);
    return end + 2;
  }

  #append(part) {
    this.#oversized ||= this.#command.length + part.length > MAX_COMMAND_CHARS;
    this.#command = this.#oversized ? '' : this.#command + part;
  }

  #finishCommand() {
    if (this.#oversized) {
      this.#dropCommand();
      return null;
    }
    const body = this.#command;
    this.#command = null;
    return this.#commands.accept(body);
  }

  #dropCommand() {
    this.#command = null;
    this.#commands.abort();
  }
}
