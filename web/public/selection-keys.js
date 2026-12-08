// Shift+← / Shift+→ местят маркираното с мишката, както ◀ ▶ на телефона: краят с Shift, началото
// с Shift+Option. Без лента — на лаптопа има клавиатура. Логиката е тук, без xterm.js, за тестове.

/** След толкова задържане крачката става 10 знака, както на телефона. */
const FAST_AFTER_MS = 2000;
const FAST_STEP = 10;

/** С колко клетки мести клавиш, задържан [heldMs]. */
export function selectionStep(heldMs) {
  return heldMs >= FAST_AFTER_MS ? FAST_STEP : 1;
}

/** Кой край и накъде мести клавишът, или `null`, ако той не е за маркираното. */
export function selectionKey(e) {
  if (!e.shiftKey || e.ctrlKey || e.metaKey) return null;
  const sign = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
  if (sign === 0) return null;
  return { end: e.altKey ? 'start' : 'end', sign };
}

/**
 * Новият диапазон в клетки, броени ред по ред (ред × колони + колона), затова крачка отвъд края
 * на реда минава на съседния. Краят е изключен, както в xterm.js; остава поне една клетка.
 */
export function moveSelection({ start, end, cols, rows }, which, delta) {
  if (which === 'start') return { start: clamp(start + delta, 0, end - 1), end };
  return { start, end: clamp(end + delta, start + 1, cols * rows) };
}

function clamp(value, min, max) {
  return Math.min(Math.max(value, min), max);
}
