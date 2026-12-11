package com.idachev.supacoderemote.sessions

import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.TabCloseReply
import com.idachev.supacoderemote.protocol.TabCloseRequest
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TabActionsTest {

  private val link = FakeHostLink()
  private val notices = Notices()
  private val shown = mutableListOf<String>()
  private val closed = mutableListOf<String>()
  private var refreshes = 0

  private fun TestScope.actions(): TabActions {
    val actions = TabActions(link, notices, refreshList = { refreshes++ }, scope = backgroundScope)
    backgroundScope.launch { notices.messages.collect { shown += it } }
    backgroundScope.launch { actions.closed.collect { closed += it } }
    runCurrent()
    return actions
  }

  private fun TestScope.close(actions: TabActions) {
    actions.close(tabId = "t1", contentId = "c1", title = "zsh")
    runCurrent()
  }

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  @Test
  fun `затваряне - една заявка, после списъкът и затварянето на екрана`() = runTest {
    val a = actions()
    a.close(tabId = "t1", contentId = "c1", title = "zsh")
    close(a)
    assertEquals("второ натискане докато чака", TabCloseRequest(1, "t1"), link.sent.single())
    emit(TabCloseReply(99, "t1", "w1"))
    emit(ErrorReply(98, "x", code = "tab_invalid"))
    assertTrue("чужд отговор", shown.isEmpty() && closed.isEmpty())
    emit(TabCloseReply(1, "t1", "w1"))
    assertEquals(listOf("Затворих таба „zsh“"), shown)
    assertEquals(1, refreshes)
    assertEquals(listOf("c1"), closed)
  }

  @Test
  fun `отказ от Mac-а - екранът остава, съобщението казва защо, а грешка без tab код само спира чакането`() = runTest {
    val a = actions()
    close(a)
    emit(ErrorReply(1, "the tab is still open on the Mac", code = ErrorReply.TAB_FAILED))
    assertEquals(listOf("Не затворих таба „zsh“: още е отворен на Mac-а"), shown)

    close(a)
    emit(ErrorReply(2, "host offline"))
    advanceTimeBy(TabActions.CLOSE_TIMEOUT_MS + 1)
    runCurrent()
    // Общият snackbar на AppContainer я показва; тук нито тя, нито „не потвърди“ след срока.
    assertEquals(1, shown.size)
    assertTrue(closed.isEmpty())
    close(a)
    assertEquals(3, link.sent.size)
  }

  @Test
  fun `без отговор в срок - съобщение, че не е ясно`() = runTest {
    val a = actions()
    close(a)
    advanceTimeBy(TabActions.CLOSE_TIMEOUT_MS + 1)
    runCurrent()
    assertEquals(listOf(TabActions.CLOSE_UNKNOWN), shown)
    assertEquals(1, refreshes)
    // Късен отговор след таймаута вече не прави нищо.
    emit(TabCloseReply(1, "t1", "w1"))
    assertTrue(closed.isEmpty())
  }

  @Test
  fun `нова сесия - отговорът по стария път още се приема, а без връзка нищо не тръгва`() = runTest {
    val a = actions()
    close(a)
    // Смяна relay → LAN: старият сокет е отворен и отговорът идва по него.
    link.hostSession.value = 2
    runCurrent()
    emit(TabCloseReply(1, "t1", "w1"))
    assertEquals(listOf("Затворих таба „zsh“"), shown)
    assertEquals(listOf("c1"), closed)

    link.hostSession.value = null
    runCurrent()
    close(a)
    assertEquals(1, link.sent.size)
    assertEquals("Няма връзка с Mac-а", shown.last())
  }
}
