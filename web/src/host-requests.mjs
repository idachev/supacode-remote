// Заявките със `id`, които страницата чака (`tab.new`, `worktree.*`, `suggest`, `image.paste`): отговорът,
// грешката, таймаутът или падналата връзка стигат до нея с нейния `ref`.

import { IMAGE_LOST, IMAGE_UNKNOWN } from '../public/image-texts.js';

export const TAB_NEW_TIMEOUT_MS = 12_000;
/**
 * Mac-ът отговаря на `worktree.new` до 310 s (300 s създаване + 10 s за първия таб);
 * клиентът чака малко повече, за да дойде първо неговият отговор.
 */
export const WORKTREE_NEW_TIMEOUT_MS = 320_000;
/** Mac-ът изтрива до 300 s и опреснява до 60 s; клиентът чака малко повече. */
export const WORKTREE_DELETE_TIMEOUT_MS = 310_000;
export const WORKTREES_REFRESH_TIMEOUT_MS = 70_000;
/** Без отговор толкова време не се знае дали картинката е стигнала (протоколът, „image.paste“). */
export const IMAGE_PASTE_TIMEOUT_MS = 60_000;
/** Кодът на грешката, когато отговорът на `worktree.*` не може да дойде (таймаут, паднала връзка). */
export const WORKTREE_LOST = 'worktree_lost';

/** Заявките, чийто отговор идва само в сесията, в която са тръгнали, и чакат дълго. */
const SESSION_BOUND = ['worktree.new', 'worktree.delete', 'worktrees.refresh'];

/** Какво вижда потребителят, когато отговорът не е дошъл навреме: `[текст, code]`. */
function timeoutError(kind) {
  if (kind === 'image.paste') return [IMAGE_UNKNOWN, IMAGE_LOST];
  if (kind === 'tab.new') return ['Mac-ът не отвори таб навреме'];
  return ['Mac-ът не отговори навреме', SESSION_BOUND.includes(kind) ? WORKTREE_LOST : undefined];
}

export class HostRequests {
  /** id на заявка → {kind, ref, timer, session, via} */
  pending = new Map();

  /** `emit` праща съобщение към страницата. */
  constructor(relay, emit, {
    tabNewTimeoutMs = TAB_NEW_TIMEOUT_MS, worktreeNewTimeoutMs = WORKTREE_NEW_TIMEOUT_MS,
    worktreeDeleteTimeoutMs = WORKTREE_DELETE_TIMEOUT_MS, worktreesRefreshTimeoutMs = WORKTREES_REFRESH_TIMEOUT_MS,
    imagePasteTimeoutMs = IMAGE_PASTE_TIMEOUT_MS,
  } = {}) {
    this.relay = relay;
    this.emit = emit;
    this.defaultTimeoutMs = tabNewTimeoutMs;
    this.timeouts = {
      'worktree.new': worktreeNewTimeoutMs,
      'worktree.delete': worktreeDeleteTimeoutMs,
      'worktrees.refresh': worktreesRefreshTimeoutMs,
      'image.paste': imagePasteTimeoutMs,
    };
  }

  /** Праща `message` с ново `id`; `request` е `{kind, ref}`. `false` — не е тръгнала и грешката е казана. */
  send(message, request) {
    const session = this.relay.state.hostSession;
    if (session == null) return this.fail(request, 'Няма връзка с Mac-а');
    const id = this.relay.nextId();
    const via = this.relay.sendTracked({ ...message, id });
    if (!via) return this.fail(request, 'Няма връзка — не е изпратено');
    const timer = setTimeout(() => {
      if (this.pending.delete(id)) this.fail(request, ...timeoutError(request.kind));
    }, this.timeouts[request.kind] ?? this.defaultTimeoutMs);
    this.pending.set(id, { ...request, timer, session, via });
    return true;
  }

  /** Грешка към страницата за нейната заявка `{kind, ref}`. */
  fail({ kind, ref }, message, code) {
    this.emit({ t: 'error', kind, ref, message, ...(code ? { code } : {}) });
    return false;
  }

  /** Заявката, която чака `id` (по желание само от вид `kind`); тя вече не чака. */
  take(id, kind = null) {
    const request = id != null ? this.pending.get(id) : null;
    if (!request || (kind && request.kind !== kind)) return null;
    clearTimeout(request.timer);
    this.pending.delete(id);
    return request;
  }

  /**
   * Отговорът на `worktree.*` идва само по връзката, по която е тръгнала заявката. Нова
   * сесия с host-а (reconnect, LAN ↔ Relay) значи, че той няма да дойде, а Mac-ът продължава
   * да създава. Страницата казва това веднага, вместо да чака 320 s.
   */
  sessionChanged(session) {
    this.#drop((r) => SESSION_BOUND.includes(r.kind) && r.session !== session, 'Връзката с Mac-а падна', WORKTREE_LOST);
  }

  /**
   * Връзката, по която са тръгнали картинки, падна: отговорът няма да дойде и не се знае дали са
   * стигнали. Нова сесия сама не значи това: при relay → LAN старият сокет още носи отговора.
   */
  connectionLost(via) {
    this.#drop((r) => r.kind === 'image.paste' && r.via === via, IMAGE_UNKNOWN, IMAGE_LOST);
  }

  #drop(matches, message, code) {
    for (const [id, request] of this.pending) {
      if (!matches(request)) continue;
      this.take(id);
      this.fail(request, message, code);
    }
  }
}
