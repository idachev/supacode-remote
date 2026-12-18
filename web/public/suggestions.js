// „Предложи“ и полето за ред. Предложението само пълни полето; никога не се праща само.
// Редът от полето праща Node (текстът, после Enter след 150 ms, ОП33).

import { $, el, toast } from './dom.js';
import { nextRef, ui } from './ui-state.js';
import { IMAGE_PENDING } from './image-composer.js';
import { LINE_NOT_SENT } from './line-not-sent.js';

let link = null;
let terminal = null;
/** `{busy, hasDrafts, refusal, sendDrafts}` — картинките в полето. */
let images = null;

export function initSuggestions(deps) {
  ({ link, terminal, images } = deps);
  $('line-form').addEventListener('submit', (e) => {
    e.preventDefault();
    submitLine();
  });
  $('line-input').addEventListener('keydown', (e) => {
    if (e.key === 'Escape') toggleLine(false);
  });
}

export function toggleLine(show = $('line-form').hidden) {
  $('line-form').hidden = !show;
  if (show) $('line-input').focus();
  else terminal.focus();
}

/** Полето: картинките една по една, после текстът и Enter. Неизпратеното остава в него. */
async function submitLine() {
  const input = $('line-input');
  if (images.busy()) return toast(IMAGE_PENDING);
  if (ui.phase !== 'live') return toast(LINE_NOT_SENT);
  const contentId = ui.openContentId;
  const withImages = images.hasDrafts();
  if (withImages) {
    const refusal = images.refusal();
    if (refusal) return toast(refusal);
    // Текст, променен по средата, би тръгнал наполовина видян.
    input.readOnly = true;
    const accepted = await images.sendDrafts(contentId);
    input.readOnly = false;
    if (!accepted) return undefined;
  }
  // Докато картинките са пътували, табът може да е сменен или откачен.
  if (ui.phase !== 'live' || ui.openContentId !== contentId) return toast(LINE_NOT_SENT);
  const sent = link.send({ t: 'line', text: input.value, contentId, ...(withImages ? { afterImage: true } : {}) });
  if (!sent) return toast(LINE_NOT_SENT);
  input.value = '';
  return undefined;
}

/**
 * Node не прати реда (КЛ5): табът се е откачил, докато редът е пътувал (смяна на пътя). Текстът се
 * връща в полето, ако там още няма нов и табът е същият.
 */
export function restoreLine(m) {
  if (m.contentId === ui.openContentId && !$('line-input').value) $('line-input').value = m.text;
  toast(m.message || LINE_NOT_SENT);
}

export function requestSuggestions() {
  if (ui.phase !== 'live' || ui.suggestRef) return;
  ui.suggestRef = nextRef();
  link.send({ t: 'suggest', ref: ui.suggestRef });
  showSuggestions(null);
}

/** `null` — още питаме Mac-а. */
export function showSuggestions(items) {
  const box = $('suggestions');
  box.hidden = false;
  if (items === null) return box.replaceChildren(el('div', 'item muted', 'Питам Mac-а…'));
  if (!items.length) return box.replaceChildren(el('div', 'item muted', 'Няма предложения.'));
  return box.replaceChildren(...items.map(suggestionItem));
}

function suggestionItem(text) {
  const item = el('div', 'item', text);
  item.addEventListener('click', () => {
    // Полето още се праща: смененият текст би тръгнал без потвърждение.
    if ($('line-input').readOnly) return toast(IMAGE_PENDING);
    closeSuggestions();
    toggleLine(true);
    $('line-input').value = text;
    $('line-input').focus();
    return undefined;
  });
  return item;
}

/** Затваря кутията и отменя чакащото „Предложи“: закъснял отговор не я отваря пак. */
export function closeSuggestions() {
  ui.suggestRef = null;
  $('suggestions').hidden = true;
}

export function suggestionsOpen() {
  return !$('suggestions').hidden;
}
