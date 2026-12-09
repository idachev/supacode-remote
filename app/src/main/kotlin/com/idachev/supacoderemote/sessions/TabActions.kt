package com.idachev.supacoderemote.sessions

import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.TabCloseReply
import com.idachev.supacoderemote.protocol.TabCloseRequest
import com.idachev.supacoderemote.relay.HostLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Затваряне на таб от телефона (`tab.close`, като ⌘W на Mac-а). `exit` в shell-а не стига: Mac-ът
 * може да остави таба и пак да пусне терминал в него. Живее с приложението, както
 * [WorktreeActions]: отговорът идва и след като екранът на терминала е затворен.
 */
class TabActions(
  private val link: HostLink,
  private val notices: Notices,
  /** Затвореният таб изчезва от следващия `list`, затова се пита веднага. */
  private val refreshList: () -> Unit,
  private val scope: CoroutineScope,
  private val closeTimeoutMs: Long = CLOSE_TIMEOUT_MS,
) {

  private class Wait(val tabId: String, val contentId: String, val title: String, val timer: Job)

  /** С replay: отговорът може да дойде, докато навигацията не слуша (приложението е във фон). */
  private val _closed = MutableSharedFlow<String>(replay = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** `contentId` на затворените табове: навигацията затваря екраните им. */
  val closed: SharedFlow<String> = _closed.asSharedFlow()

  /** Отговорите идват от [scope], а натисканията — от главния поток. */
  private val lock = Any()

  /** id на заявка → какво чака. Само под [lock]. */
  private val closes = mutableMapOf<Int, Wait>()

  init {
    // Нова сесия не спира чакането (ревю F1): при смяна relay → LAN старият сокет остава отворен и
    // отговорът още може да дойде по него. id-тата растат през всички сесии, затова чужд отговор не
    // съвпада; ако отговор няма, срокът казва на потребителя.
    scope.launch { link.messages.collect { synchronized(lock) { onMessage(it) } } }
  }

  fun close(tabId: String, contentId: String, title: String): Unit = synchronized(lock) {
    if (closes.values.any { it.tabId == tabId }) return
    if (link.hostSession.value == null) {
      notices.show("Няма връзка с Mac-а")
      return
    }
    val id = link.nextId()
    if (!link.send(TabCloseRequest(id, tabId))) {
      notices.show("Няма връзка — не е изпратено")
      return
    }
    val timer = scope.launch {
      delay(closeTimeoutMs)
      synchronized(lock) { closes.remove(id)?.let { lost(it) } }
    }
    closes[id] = Wait(tabId, contentId, title, timer)
  }

  private fun onMessage(message: ServerMessage) {
    when (message) {
      is TabCloseReply -> closes.remove(message.id ?: return)?.let { closedTab(it) }
      is ErrorReply -> onError(message)
      else -> Unit
    }
  }

  /**
   * Отказите `tab_*` показва само този клас, на български; друга грешка със същото id (напр. от
   * relay-а) показва [com.idachev.supacoderemote.AppContainer] — тук само спира чакането (ревю F2).
   */
  private fun onError(error: ErrorReply) {
    val wait = closes.remove(error.id ?: return) ?: return
    wait.timer.cancel()
    if (error.code?.startsWith(ErrorReply.TAB_PREFIX) != true) return
    notices.show("Не затворих таба „${wait.title}“: ${reason(error)}")
  }

  /** Познатите кодове на български (ревю F3); непознат код — текстът на Mac-а. */
  private fun reason(error: ErrorReply): String = when (error.code) {
    ErrorReply.TAB_INVALID -> "Mac-ът не го намира"
    ErrorReply.TAB_FAILED -> "още е отворен на Mac-а"
    else -> error.message.ifBlank { "грешка от Mac-а" }
  }

  private fun closedTab(wait: Wait) {
    wait.timer.cancel()
    notices.show("Затворих таба „${wait.title}“")
    refreshList()
    _closed.tryEmit(wait.contentId)
  }

  /** Таймаут или паднала връзка: списъкът казва дали табът е затворен. */
  private fun lost(wait: Wait) {
    wait.timer.cancel()
    notices.show(CLOSE_UNKNOWN)
    refreshList()
  }

  companion object {
    /** Mac-ът затваря таба веднага; протоколът не дава срок, затова чакаме разумно. */
    const val CLOSE_TIMEOUT_MS = 15_000L

    const val CLOSE_UNKNOWN = "Mac-ът не потвърди затварянето. Табът може още да е отворен — виж списъка."
  }
}
