package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.images.ImageOutcome
import com.idachev.supacoderemote.images.ReducedImage
import com.idachev.supacoderemote.protocol.Caps
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ImagePasteReply
import com.idachev.supacoderemote.protocol.ImagePasteRequest
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ImagePasterTest {

  private val link = FakeHostLink(caps = setOf(Caps.IMAGE_PASTE))
  private val phase = MutableStateFlow<AttachPhase>(AttachPhase.Attached(80, 24))
  private val paster = ImagePaster(link, "c1", phase)
  private val image = ReducedImage(byteArrayOf(1, 2, 3))

  private fun <T> TestScope.start(block: suspend () -> T): Deferred<T> = backgroundScope.async { block() }.also { runCurrent() }

  private fun TestScope.emit(message: ServerMessage) {
    paster.onMessage(message)
    runCurrent()
  }

  @Test
  fun `картинката тръгва веднъж, а чужд отговор не значи нищо`() = runTest {
    val outcome = start { paster.paste(image) }
    assertEquals(listOf(ImagePasteRequest(1, "c1", "AQID")), link.sent)
    emit(ImagePasteReply(99, "c1"))
    emit(ErrorReply(98, "x"))
    assertFalse(outcome.isCompleted)
    emit(ImagePasteReply(1, "c1"))
    assertEquals(ImageOutcome.Accepted, outcome.getCompleted())

    val refused = start { paster.paste(image) }
    emit(ErrorReply(2, "this terminal is read-only", code = "image_unavailable", contentId = "c1"))
    assertEquals(ImageOutcome.Refused("this terminal is read-only", shown = true), refused.getCompleted())

    link.up = false
    assertEquals(ImageOutcome.Refused(ImagePaster.NOT_CONNECTED), paster.paste(image))
  }

  @Test
  fun `нова сесия не прекъсва чакането, а паднала връзка или срокът са неизвестен изход`() = runTest {
    // Relay → LAN: старият сокет е отворен и отговорът идва по него.
    val moved = start { paster.paste(image) }
    link.hostSession.value = 2
    runCurrent()
    emit(ImagePasteReply(1, "c1"))
    assertEquals(ImageOutcome.Accepted, moved.getCompleted())

    // LAN падна, а relay-ят е горе: сесия има, но отговорът вече няма откъде да дойде.
    val lost = start { paster.paste(image) }
    link.connection.complete()
    runCurrent()
    assertEquals(ImageOutcome.Unknown, lost.getCompleted())

    link.connection = Job()
    val silent = start { paster.paste(image) }
    advanceTimeBy(ImagePaster.REPLY_TIMEOUT_MS + 1)
    assertEquals(ImageOutcome.Unknown, silent.getCompleted())
    assertEquals("нищо не се праща пак", 3, link.sent.size)
  }

  @Test
  fun `след галерията картинката чака attached и caps, но не безкрайно`() = runTest {
    phase.value = AttachPhase.Waiting
    link.hostCaps.value = null
    val ready = start { paster.awaitReady() }
    phase.value = AttachPhase.Attached(80, 24)
    runCurrent()
    assertFalse("caps още ги няма", ready.isCompleted)
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    runCurrent()
    assertNull(ready.getCompleted())

    link.hostCaps.value = setOf(Caps.WATCH)
    assertEquals(ImagePaster.UNSUPPORTED, paster.awaitReady()?.message)
    phase.value = AttachPhase.Detached("session ended")
    assertEquals(ImagePaster.NOT_CONNECTED, paster.awaitReady()?.message)
    phase.value = AttachPhase.Waiting
    val late = start { paster.awaitReady() }
    advanceTimeBy(ImagePaster.ATTACH_TIMEOUT_MS + 1)
    assertEquals(ImagePaster.NOT_CONNECTED, late.getCompleted()?.message)
  }
}
