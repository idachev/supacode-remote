// Картинките на страницата: тези в полето за ред, които чакат „Enter“, и тези, които тръгват веднага.
// Към Mac-а вървят една по една, следващата след отговора за предишната. Без DOM, за да се тества в
// Node; смаляването и изпращането идват отвън.

import { IMAGE_LOST, IMAGE_NOT_SENT, IMAGE_UNKNOWN } from './image-texts.js';

export const IMAGE_UNREADABLE = 'Картинката не се чете и не е изпратена';
/** Ред, пратен сега, би изпреварил картинката и prompt-ът щеше да е без нея. */
export const IMAGE_PENDING = 'Картинката още се праща — прати реда след нея';

/** Защо таб не приема картинки; `null` — приема. `caps` `null`: няма път към Mac-а. */
export function imageRefusal(caps, tab) {
  if (!Array.isArray(caps)) return IMAGE_NOT_SENT;
  if (!caps.includes('image.paste')) return 'Supacode на Mac-а не приема картинки — обнови го';
  return tab?.readOnly ? 'Табът е само за четене — картинката не е изпратена' : null;
}

export class ImageComposer {
  /**
   * Картинките в полето: `{id, status, b64, message, prepared}`. `status` е `preparing`, `ready`,
   * `sending`, `failed` или `unknown` (Mac-ът не потвърди); `message` е причината при последните две.
   */
  drafts = [];
  /** Картинките, които тръгват веднага: `{file, contentId, link}`; `link` е `#link` при поставянето. */
  #queue = [];
  #busy = false;
  #position = 0;
  #total = 0;
  /** Картинката, която чака отговор: `{ref, done}`; `done` получава грешката или `null`. */
  #waiting = null;
  /** Расте при `drop()`: картинка, смалявана дотогава, вече не тръгва. */
  #link = 0;
  #ids = 0;
  /** Краят на последното смаляване: голяма снимка заема десетки MB, затова вървят една по една. */
  #reduced = Promise.resolve();

  constructor({ reduce, send, nextRef, notify, changed }) {
    this.reduce = reduce;
    this.send = send;
    this.nextRef = nextRef;
    this.notify = notify;
    this.changed = changed;
  }

  /** Праща се картинка — от полето или веднага. */
  get busy() {
    return this.#busy;
  }

  /** „Пращам картинка 1 от 3…“ или `null`, когато нищо не се праща. */
  progress() {
    return this.#busy ? `Пращам картинка ${this.#position} от ${this.#total}…` : null;
  }

  /** Картинките влизат в полето и чакат [sendDrafts]. */
  addDrafts(files) {
    for (const file of files) {
      const draft = { id: ++this.#ids, status: 'preparing', b64: null, message: null };
      draft.prepared = this.#prepare(draft, file);
      this.drafts.push(draft);
    }
    this.changed();
  }

  #reduceNext(file) {
    const result = this.#reduced.then(() => this.reduce(file));
    this.#reduced = result.catch(() => {});
    return result;
  }

  async #prepare(draft, file) {
    try {
      draft.b64 = await this.#reduceNext(file);
      if (draft.status === 'preparing') draft.status = 'ready';
      this.changed();
    } catch {
      if (!this.drafts.includes(draft)) return;
      // Остава, докато не бъде махната: иначе редът би тръгнал без нея.
      Object.assign(draft, { status: 'failed', message: IMAGE_UNREADABLE });
      this.changed();
      this.notify(IMAGE_UNREADABLE);
    }
  }

  removeDraft(id) {
    this.drafts = this.drafts.filter((draft) => draft.id !== id);
    this.changed();
  }

  /**
   * Праща картинките от полето към `contentId`. `true` — всички са приети и редът може да тръгне след
   * тях. При провал приетите вече ги няма, а провалената и следващите остават.
   */
  async sendDrafts(contentId) {
    if (this.#busy) return false;
    const drafts = [...this.drafts];
    this.#start(drafts.length);
    let accepted = true;
    for (const draft of drafts) {
      accepted = await this.#sendDraft(draft, contentId);
      if (!accepted) break;
    }
    this.#finish();
    return accepted;
  }

  async #sendDraft(draft, contentId) {
    this.#step();
    const link = this.#link;
    await draft.prepared;
    // Нечетима: причината вече е при миниатюрата.
    if (draft.b64 == null) return false;
    Object.assign(draft, { status: 'sending', message: null });
    this.changed();
    const error = await this.#deliver(draft.b64, contentId, link);
    if (!error) {
      this.removeDraft(draft.id);
      return true;
    }
    Object.assign(draft, { status: error.code === IMAGE_LOST ? 'unknown' : 'failed', message: error.message });
    this.changed();
    // И като съобщение: полето може да е скрито, докато картинката пътува.
    this.notify(error.message);
    return false;
  }

  /** Картинките тръгват веднага, след вече чакащите. */
  sendNow(files, contentId) {
    if (!files.length) return;
    this.#queue.push(...files.map((file) => ({ file, contentId, link: this.#link })));
    if (this.#busy) {
      this.#total += files.length;
      this.changed();
    } else {
      this.#drain();
    }
  }

  async #drain() {
    this.#start(this.#queue.length);
    while (this.#queue.length) {
      const { file, contentId, link } = this.#queue.shift();
      this.#step();
      const b64 = await this.#reduceNext(file).catch(() => null);
      const error = b64 == null ? { message: IMAGE_UNREADABLE } : await this.#deliver(b64, contentId, link);
      if (!error) continue;
      const left = this.#queue.length;
      this.#queue = [];
      this.notify(left ? `${error.message}. Неизпратени остават: ${left}` : error.message);
    }
    this.#finish();
  }

  /** Една картинка и отговорът ѝ: `null` или `{message, code}`. */
  async #deliver(b64, contentId, link) {
    if (link !== this.#link) return { message: IMAGE_NOT_SENT };
    const ref = this.nextRef();
    const reply = new Promise((done) => { this.#waiting = { ref, done }; });
    if (!this.send({ t: 'image.paste', contentId, b64, ref })) {
      this.#waiting = null;
      return { message: IMAGE_NOT_SENT };
    }
    const error = await reply;
    this.#waiting = null;
    return error;
  }

  /** Отговорът за `ref`; `error` е `{message, code}`. Чужд `ref` не значи нищо. */
  settle(ref, error = null) {
    if (this.#waiting?.ref === ref) this.#waiting.done(error);
  }

  /** Отговори няма да дойдат: сървърът спря, друга страница взе управлението или Mac-ът е друг. */
  drop() {
    this.#link += 1;
    this.#waiting?.done({ message: IMAGE_UNKNOWN, code: IMAGE_LOST });
  }

  #start(total) {
    this.#busy = true;
    this.#position = 0;
    this.#total = total;
  }

  #step() {
    this.#position += 1;
    this.changed();
  }

  #finish() {
    this.#busy = false;
    this.changed();
    // Поставени в терминала, докато полето се е пращало.
    if (this.#queue.length) this.#drain();
  }
}
