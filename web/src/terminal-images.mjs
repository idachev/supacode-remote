// Картинките от изхода на терминалите (миниатюрите на Claude Code) на път към страницата. Mac-ът ги праща
// само веднъж: нов attach носи клетките им без данните. Затова се пазят тук, а не в страницата — тя може да е
// презаредена. Страницата получава само разликата с това, което вече държи.

import { KittyFilter } from './kitty-filter.mjs';

/** 16 MB base64; миниатюра на Claude Code е 50–100 KB. */
const CAP_CHARS = 16 * 1024 * 1024;
/** Толкова декодирани картинки държи и страницата на таба. */
const PER_TERMINAL = 24;

/** В толкова поредни `list` трябва да липсва таб, за да си отидат картинките му: един може да е стар. */
const LIST_MISSES_TO_FORGET = 2;

const samePlace = (a, b) => a.cols === b.cols && a.rows === b.rows;

export class TerminalImages {
  /**
   * `{contentId, id, version, png, cols, rows}` по ред на идване: над тавана излизат най-старите. `version` се
   * сменя само с данните.
   */
  #stored = [];
  #lastVersion = 0;
  /** Терминал в страницата → id → `{version, cols, rows}`, каквото държи тя; без PNG-то, за да важи таванът. */
  #page = new Map();
  /** Таб с картинки, който не е в страницата → в колко поредни `list` го няма. */
  #misses = new Map();
  #filters = new Map();

  constructor({ capChars = CAP_CHARS, perTerminal = PER_TERMINAL } = {}) {
    this.capChars = capChars;
    this.perTerminal = perTerminal;
  }

  /** Съобщенията към страницата вместо `message` от host-а. */
  frames(message) {
    const { contentId } = message;
    if (message.t === 'out') return this.#output(message);
    if (message.t === 'released') this.#forgetPage(contentId);
    if (message.t === 'detached') this.#filters.delete(contentId);
    if (message.t === 'list') this.#dropClosed(message);
    if (message.t !== 'attached') return [message];
    // Половин команда от стария поток не важи за новия.
    this.#filters.set(contentId, new KittyFilter());
    return [...this.#showNew(contentId), message, ...this.#dropOld(contentId)];
  }

  /** Друг Mac или нов ключ. */
  clear() {
    this.#stored = [];
    this.#page.clear();
    this.#misses.clear();
    this.#filters.clear();
  }

  #output(message) {
    const { contentId } = message;
    const { b64, events } = this.#filterOf(contentId).accept(message.b64);
    const out = b64 == null ? [] : [{ ...message, b64 }];
    if (!events.length) return out;
    for (const event of events) this.#accept(contentId, event);
    // Новите са преди клетките си, а старите — след изхода, който ги сменя: иначе би мигнала рамка.
    return [...this.#showNew(contentId), ...out, ...this.#dropOld(contentId)];
  }

  #filterOf(contentId) {
    if (!this.#filters.has(contentId)) this.#filters.set(contentId, new KittyFilter());
    return this.#filters.get(contentId);
  }

  #accept(contentId, { t, id, png, cols, rows }) {
    const index = this.#stored.findIndex((image) => image.contentId === contentId && image.id === id);
    if (t === 'placement') {
      if (index >= 0) this.#stored[index] = { ...this.#stored[index], cols, rows };
      return;
    }
    const [before] = index >= 0 ? this.#stored.splice(index, 1) : [];
    if (t === 'delete') return;
    const version = before?.png === png ? before.version : ++this.#lastVersion;
    this.#stored.push({ contentId, id, version, png, cols, rows });
    this.#evict(contentId);
  }

  #evict(contentId) {
    const own = this.#of(contentId);
    if (own.length > this.perTerminal) this.#stored.splice(this.#stored.indexOf(own[0]), 1);
    while (this.#stored.length > 1 && this.#stored.reduce((sum, { png }) => sum + png.length, 0) > this.capChars) this.#stored.shift();
  }

  #of(contentId) {
    return this.#stored.filter((image) => image.contentId === contentId);
  }

  #pageOf(contentId) {
    if (!this.#page.has(contentId)) this.#page.set(contentId, new Map());
    return this.#page.get(contentId);
  }

  #showNew(contentId) {
    const page = this.#pageOf(contentId);
    return this.#of(contentId).flatMap(({ id, version, png, cols, rows }) => {
      const held = page.get(id);
      const image = { version, cols, rows };
      page.set(id, image);
      if (held?.version !== version) return [{ t: 'image.show', contentId, id, b64: png, cols, rows }];
      return samePlace(held, image) ? [] : [{ t: 'image.place', contentId, id, cols, rows }];
    });
  }

  #dropOld(contentId) {
    const page = this.#pageOf(contentId);
    const wanted = new Set(this.#of(contentId).map(({ id }) => id));
    const old = [...page.keys()].filter((id) => !wanted.has(id));
    for (const id of old) page.delete(id);
    return old.map((id) => ({ t: 'image.drop', contentId, id }));
  }

  /** Страницата вече няма този терминал; картинките му остават за следващото отваряне. */
  #forgetPage(contentId) {
    this.#page.delete(contentId);
    this.#filters.delete(contentId);
  }

  /** Картинките на табове, които ги няма нито в страницата, нито в списъка. */
  #dropClosed(list) {
    const tabs = list.repos.flatMap((repo) => (repo.worktrees ?? []).flatMap((worktree) => worktree.tabs ?? []));
    const alive = new Set([...tabs.map((tab) => tab.contentId), ...this.#page.keys()]);
    const missing = new Set(this.#stored.map(({ contentId }) => contentId).filter((contentId) => !alive.has(contentId)));
    this.#misses = new Map([...missing].map((contentId) => [contentId, (this.#misses.get(contentId) ?? 0) + 1]));
    this.#stored = this.#stored.filter(({ contentId }) => (this.#misses.get(contentId) ?? 0) < LIST_MISSES_TO_FORGET);
  }
}
