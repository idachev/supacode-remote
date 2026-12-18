// Картинките на страницата: бутонът с избора на файл, ⌘V с картинка и миниатюрите в полето за ред.
// Отворено поле събира картинките до „Enter“; при скрито поле и в терминала те тръгват веднага.

import { $, el, toast } from './dom.js';
import { ImageComposer, imageRefusal } from './image-composer.js';
import { reduceImage } from './image-reduce.js';
import { IMAGE_NOT_SENT } from './image-texts.js';
import { currentTab, nextRef, ui } from './ui-state.js';

const IMAGE_TOAST_MS = 8_000;

let composer = null;

export function initImagesView({ link }) {
  composer = new ImageComposer({
    reduce: reduceImage,
    send: (message) => link.send(message),
    nextRef,
    notify: (text) => toast(text, IMAGE_TOAST_MS),
    changed: renderImages,
  });
  $('image-button').addEventListener('click', () => $('image-file').click());
  $('image-file').addEventListener('change', (e) => {
    const files = [...e.target.files];
    // Същият файл втори път не дава `change`, докато изборът не се изчисти.
    e.target.value = '';
    addImages(files, { toField: !$('line-form').hidden });
  });
  // Capture: преди xterm.js, който иначе би пратил празен paste към програмата.
  $('terminal-pane').addEventListener('paste', onPaste, true);
}

/** Картинките в полето, за пращането на реда. */
export const fieldImages = {
  busy: () => composer.busy,
  hasDrafts: () => composer.drafts.length > 0,
  /** Защо отвореният таб не приема картинки; `null` — приема. Полето е общо и табът или Mac-ът може да е друг. */
  refusal: () => refusal(),
  sendDrafts: (contentId) => composer.sendDrafts(contentId),
};

export const dropImages = () => composer.drop();
/** Отговорът или грешката за картинка с този `ref`. */
export const settleImage = (m) => composer.settle(m.ref, m.t === 'error' ? { message: m.message, code: m.code } : null);

export function renderImageButton() {
  const progress = composer.progress();
  const button = $('image-button');
  button.hidden = ui.phase === 'none' || refusal() != null;
  button.disabled = ui.phase !== 'live' || progress != null;
  button.textContent = progress ?? 'Картинка';
}

function renderImages() {
  renderImageButton();
  const { drafts } = composer;
  $('line-images').hidden = !drafts.length;
  $('line-images').replaceChildren(...drafts.map(thumbnail));
  const message = drafts.find((draft) => draft.message)?.message ?? null;
  $('line-images-error').hidden = message == null;
  $('line-images-error').textContent = message ?? '';
}

function thumbnail(draft) {
  const box = el('div', `line-image ${draft.status}`);
  if (draft.b64) {
    const image = el('img');
    image.alt = 'Картинка в полето';
    image.src = `data:image/jpeg;base64,${draft.b64}`;
    box.append(image);
  }
  const remove = el('button', null, '×');
  remove.type = 'button';
  remove.title = 'Махни картинката';
  remove.disabled = composer.busy;
  remove.addEventListener('click', () => {
    composer.removeDraft(draft.id);
    $('line-input').focus();
  });
  box.append(remove);
  return box;
}

const refusal = () => imageRefusal(ui.state?.caps, currentTab()?.tab);

/** Текстът в clip-а е само имената на файловете: така Finder копира файл. */
function isFileNames(text, files) {
  return text.split(/[\r\n]+/).every((line) => !line || files.some((file) => file.name === line));
}

/** Clip с друг текст (напр. клетки от таблица носят и картинка) остава текст. */
function onPaste(e) {
  const images = [...e.clipboardData.files].filter((file) => file.type.startsWith('image/'));
  if (!images.length || !isFileNames(e.clipboardData.getData('text/plain'), images)) return;
  e.preventDefault();
  e.stopPropagation();
  // Фокусът може да е и на бутон: при отворено поле веднага тръгва само поставеното в терминала.
  addImages(images, { toField: !$('line-form').hidden && !$('term-area').contains(e.target) });
}

function addImages(files, { toField }) {
  if (!files.length) return;
  // Към таб, който не е на живо, Node не отговаря; в полето картинката може да го изчака.
  const reason = refusal() ?? (toField || ui.phase === 'live' ? null : IMAGE_NOT_SENT);
  if (reason) toast(reason);
  else if (toField) composer.addDrafts(files);
  else composer.sendNow(files, ui.openContentId);
}
