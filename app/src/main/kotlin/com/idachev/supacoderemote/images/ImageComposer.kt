package com.idachev.supacoderemote.images

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Картинка в полето, която чака „Прати“. [jpeg] е `null`, докато се смалява. */
data class ImageDraft(
  val id: Int,
  val jpeg: ByteArray? = null,
  val status: Status = Status.PREPARING,
  /** Защо не е тръгнала, при [Status.FAILED] и [Status.UNKNOWN]. */
  val message: String? = null,
) {
  enum class Status { PREPARING, READY, SENDING, FAILED, UNKNOWN }
}

data class ImagesState(
  val drafts: List<ImageDraft> = emptyList(),
  /** Докъде е стигнало пращането; `null` — нищо не се праща. */
  val progress: Progress? = null,
  /** Праща се полето: текстът в него не бива да се сменя по средата. */
  val sendingField: Boolean = false,
) {
  data class Progress(val position: Int, val total: Int)

  val sending: Boolean get() = progress != null
}

/**
 * Картинките на един терминал: тези в полето, които чакат „Прати“, и тези, които тръгват веднага
 * („Живи клавиши“). Към Mac-а вървят една по една, следващата след отговора за предишната. Същите
 * правила са в `web/public/image-composer.js`. Само на главната нишка ([scope]).
 */
class ImageComposer(
  private val scope: CoroutineScope,
  private val reducer: ImageReducer,
  /** Праща една картинка и чака отговора ѝ. */
  private val paste: suspend (ReducedImage) -> ImageOutcome,
  private val notify: (String) -> Unit,
) {

  private val _state = MutableStateFlow(ImagesState())
  val state: StateFlow<ImagesState> = _state.asStateFlow()

  private val queue = ArrayDeque<ImageSource>()
  private val prepared = mutableMapOf<Int, Deferred<ReducedImage?>>()
  private var ids = 0

  /** Снимка от телефон заема десетки MB, докато се декодира: една по една. */
  private val reducing = Mutex()

  /** Картинката от [queue], която се праща в момента. */
  private var current: ImageSource? = null

  /**
   * Картинките, които още не са приети, с тази, която се праща в момента. Без тези с неизвестен изход:
   * те може и да са стигнали и за тях вече е казано.
   */
  val remaining: Int
    get() = queue.size + _state.value.drafts.count { it.status != ImageDraft.Status.UNKNOWN } + if (current != null) 1 else 0

  /** Картинките влизат в полето. Четат се веднага: правото за четене от clipboard-а изтича. */
  fun addDrafts(sources: List<ImageSource>) = sources.forEach { source ->
    val id = ++ids
    _state.update { it.copy(drafts = it.drafts + ImageDraft(id)) }
    val reduced = scope.async(start = CoroutineStart.LAZY) { prepare(id, source) }
    prepared[id] = reduced
    reduced.start()
  }

  private suspend fun prepare(id: Int, source: ImageSource): ReducedImage? {
    val image = reduce(source)
    if (image != null) {
      // Вече изчакваната от „Прати“ остава SENDING.
      updateDraft(id) { it.copy(jpeg = image.jpeg, status = if (it.status == ImageDraft.Status.PREPARING) ImageDraft.Status.READY else it.status) }
    } else if (_state.value.drafts.any { it.id == id }) {
      // Остава, докато не бъде махната: иначе редът би тръгнал без нея.
      updateDraft(id) { it.copy(status = ImageDraft.Status.FAILED, message = UNREADABLE) }
      notify(UNREADABLE)
    }
    return image
  }

  private suspend fun reduce(source: ImageSource): ReducedImage? = reducing.withLock { reducer.reduce(source) }

  fun removeDraft(id: Int) {
    prepared.remove(id)
    _state.update { state -> state.copy(drafts = state.drafts.filter { it.id != id }) }
  }

  private fun updateDraft(id: Int, change: (ImageDraft) -> ImageDraft) =
    _state.update { state -> state.copy(drafts = state.drafts.map { if (it.id == id) change(it) else it }) }

  /**
   * Праща картинките от полето и после [line] — реда след тях. При провал [line] не тръгва: приетите
   * картинки вече ги няма в полето, а провалената и следващите остават.
   */
  fun sendDrafts(line: suspend () -> Unit) {
    if (_state.value.sending) return
    val ids = _state.value.drafts.map { it.id }
    _state.update { it.copy(progress = ImagesState.Progress(0, ids.size), sendingField = true) }
    scope.launch {
      if (ids.all { sendDraft(it) }) line()
      _state.update { it.copy(progress = null, sendingField = false) }
      // Поставени през „Живи клавиши“, докато полето се е пращало.
      if (queue.isNotEmpty()) drain()
    }
  }

  private suspend fun sendDraft(id: Int): Boolean {
    step()
    // Нечетима: причината вече е при миниатюрата.
    val image = prepared[id]?.await() ?: return false
    updateDraft(id) { it.copy(status = ImageDraft.Status.SENDING, message = null) }
    val outcome = paste(image)
    when (outcome) {
      ImageOutcome.Accepted -> {
        removeDraft(id)
        return true
      }
      is ImageOutcome.Refused -> updateDraft(id) { it.copy(status = ImageDraft.Status.FAILED, message = outcome.message) }
      ImageOutcome.Unknown -> updateDraft(id) { it.copy(status = ImageDraft.Status.UNKNOWN, message = ImageOutcome.Unknown.MESSAGE) }
    }
    // И като съобщение: полето може да е прибрано, докато картинката пътува.
    unshownReason(outcome)?.let(notify)
    return false
  }

  /** Картинките тръгват веднага, след вече чакащите. */
  fun sendNow(sources: List<ImageSource>) {
    if (sources.isEmpty()) return
    queue += sources
    if (_state.value.sending) {
      _state.update { it.copy(progress = it.progress?.run { copy(total = total + sources.size) }) }
    } else {
      // Преди coroutine-а: докато той тръгне, второ пращане вече не бива да мине.
      _state.update { it.copy(progress = ImagesState.Progress(0, queue.size)) }
      scope.launch { drain() }
    }
  }

  private suspend fun drain() {
    _state.update { it.copy(progress = ImagesState.Progress(0, queue.size)) }
    while (queue.isNotEmpty()) {
      step()
      val source = queue.removeFirst()
      current = source
      val image = reduce(source)
      val outcome = if (image == null) ImageOutcome.Refused(UNREADABLE) else paste(image)
      current = null
      if (outcome != ImageOutcome.Accepted) stopQueue(outcome)
    }
    _state.update { it.copy(progress = null) }
  }

  /** След провал останалите не тръгват: те може да са за същия prompt. */
  private fun stopQueue(outcome: ImageOutcome) {
    val left = queue.size
    queue.clear()
    val rest = if (left > 0) "Неизпратени остават: $left" else null
    listOfNotNull(unshownReason(outcome), rest).joinToString(". ").takeIf { it.isNotEmpty() }?.let(notify)
  }

  /** Причината за провала, ако потребителят още не я е видял. */
  private fun unshownReason(outcome: ImageOutcome): String? = when (outcome) {
    ImageOutcome.Accepted -> null
    is ImageOutcome.Refused -> outcome.message.takeUnless { outcome.shown }
    ImageOutcome.Unknown -> ImageOutcome.Unknown.MESSAGE
  }

  private fun step() = _state.update { it.copy(progress = it.progress?.run { copy(position = position + 1) }) }

  companion object {
    const val UNREADABLE = "Картинката не се чете и не е изпратена"

    /** Ред, пратен сега, би изпреварил картинката и prompt-ът щеше да е без нея. */
    const val PENDING = "Картинката още се праща — прати реда след нея"
  }
}
