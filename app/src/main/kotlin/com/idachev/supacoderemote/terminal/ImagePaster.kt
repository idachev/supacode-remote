package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.images.ImageOutcome
import com.idachev.supacoderemote.images.ReducedImage
import com.idachev.supacoderemote.protocol.Caps
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ImagePasteReply
import com.idachev.supacoderemote.protocol.ImagePasteRequest
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.relay.HostLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Една картинка към терминала [contentId] и отговорът ѝ (`image.paste`). Само на главната нишка. */
class ImagePaster(
  private val link: HostLink,
  private val contentId: String,
  private val phase: Flow<AttachPhase>,
  private val attachTimeoutMs: Long = ATTACH_TIMEOUT_MS,
  private val replyTimeoutMs: Long = REPLY_TIMEOUT_MS,
) {

  private class Waiting(val id: Int, val reply: CompletableDeferred<ImageOutcome>)

  private var waiting: Waiting? = null

  /** Картинка е тръгнала, а отговорът ѝ още го няма; остава и след прекъснато чакане (затворен екран). */
  var unanswered = false
    private set

  /**
   * Чака терминалът да може да приеме картинка; `null` — може. Галерията е друг екран и връзката пада,
   * докато е отворена: след нея `attached` и `caps` идват наново.
   */
  suspend fun awaitReady(): ImageOutcome.Refused? {
    val readiness = combine(phase, link.hostCaps) { phase, caps ->
      when {
        phase is AttachPhase.Detached -> Readiness.No(NOT_CONNECTED)
        phase !is AttachPhase.Attached || caps == null -> null
        Caps.IMAGE_PASTE !in caps -> Readiness.No(UNSUPPORTED)
        else -> Readiness.Yes
      }
    }
    return when (val ready = withTimeoutOrNull(attachTimeoutMs) { readiness.mapNotNull { it }.first() }) {
      Readiness.Yes -> null
      is Readiness.No -> ImageOutcome.Refused(ready.reason)
      null -> ImageOutcome.Refused(NOT_CONNECTED)
    }
  }

  private sealed interface Readiness {
    data object Yes : Readiness

    data class No(val reason: String) : Readiness
  }

  /** Праща веднъж и чака отговора; терминалът трябва да е готов ([awaitReady]). */
  suspend fun paste(image: ReducedImage): ImageOutcome {
    val id = link.nextId()
    val reply = CompletableDeferred<ImageOutcome>()
    waiting = Waiting(id, reply)
    val connection = link.sendTracked(ImagePasteRequest(id = id, contentId = contentId, b64 = image.toB64()))
    if (connection == null) {
      waiting = null
      return ImageOutcome.Refused(NOT_CONNECTED)
    }
    unanswered = true
    val outcome = awaitReply(reply, connection)
    unanswered = false
    return outcome
  }

  private suspend fun awaitReply(reply: CompletableDeferred<ImageOutcome>, connection: Job): ImageOutcome = coroutineScope {
    val lost = launch {
      connection.join()
      reply.complete(ImageOutcome.Unknown)
    }
    try {
      withTimeoutOrNull(replyTimeoutMs) { reply.await() } ?: ImageOutcome.Unknown
    } finally {
      lost.cancel()
      waiting = null
    }
  }

  fun onMessage(message: ServerMessage) {
    val current = waiting ?: return
    when (message) {
      is ImagePasteReply -> if (message.id == current.id) current.reply.complete(ImageOutcome.Accepted)
      is ErrorReply -> if (message.id == current.id) {
        current.reply.complete(ImageOutcome.Refused(message.message.ifBlank { "Mac-ът отказа картинката" }, shown = true))
      }
      else -> Unit
    }
  }

  companion object {
    /** Връщане от галерията: нова връзка, `hello` и `attach`, и по бавна мрежа. */
    const val ATTACH_TIMEOUT_MS = 30_000L

    /** От протокола: без отговор толкова време изходът е неизвестен. */
    const val REPLY_TIMEOUT_MS = 60_000L

    const val NOT_CONNECTED = "Терминалът не е свързан — картинката не е изпратена"
    const val UNSUPPORTED = "Supacode на Mac-а не приема картинки — обнови го"
  }
}
