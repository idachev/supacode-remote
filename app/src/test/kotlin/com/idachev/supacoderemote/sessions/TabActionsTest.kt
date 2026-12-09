package com.idachev.supacoderemote.sessions

import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.ClientMessage
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.TabCloseReply
import com.idachev.supacoderemote.protocol.TabCloseRequest
import com.idachev.supacoderemote.relay.HostLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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

  private class FakeLink : HostLink {
    override val messages = MutableSharedFlow<ServerMessage>(extraBufferCapacity = 64)
    override val hostSession = MutableStateFlow<Int?>(1)
    val sent = mutableListOf<ClientMessage>()
    var accepts = true
    private var id = 0

    override fun send(message: ClientMessage): Boolean {
      if (accepts) sent += message
      return accepts
    }

    override fun nextId(): Int = ++id
  }

  private val link = FakeLink()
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

  @Test
  fun `затваряне - заявката, после списъкът и затварянето на екрана`() = runTest {
    val a = actions()
    a.close(tabId = "t1", contentId = "c1", title = "zsh")
    runCurrent()
    assertEquals(TabCloseRequest(1, "t1"), link.sent.single())
    link.messages.emit(TabCloseReply(1, "t1", "w1"))
    runCurrent()
    assertEquals(listOf("Затворих таба „zsh“"), shown)
    assertEquals(1, refreshes)
    assertEquals(listOf("c1"), closed)
  }

  @Test
  fun `отказ от Mac-а - екранът остава и съобщението казва защо`() = runTest {
    val a = actions()
    a.close("t1", "c1", "zsh")
    runCurrent()
    link.messages.emit(ErrorReply(1, "the tab is still open on the Mac", code = ErrorReply.TAB_FAILED))
    runCurrent()
    assertEquals(listOf("Не затворих таба „zsh“: още е отворен на Mac-а"), shown)
    assertTrue(closed.isEmpty())
  }

  @Test
  fun `грешка без tab код - не я показва втори път, но спира чакането`() = runTest {
    val a = actions()
    a.close("t1", "c1", "zsh")
    runCurrent()
    link.messages.emit(ErrorReply(1, "host offline"))
    advanceTimeBy(TabActions.CLOSE_TIMEOUT_MS + 1)
    runCurrent()
    // Общият snackbar на AppContainer я показва; тук нито тя, нито „не потвърди“ след срока.
    assertTrue(shown.isEmpty())
    a.close("t1", "c1", "zsh")
    runCurrent()
    assertEquals(2, link.sent.size)
  }

  @Test
  fun `чужд отговор не затваря нищо`() = runTest {
    val a = actions()
    a.close("t1", "c1", "zsh")
    runCurrent()
    link.messages.emit(TabCloseReply(99, "t1", "w1"))
    link.messages.emit(ErrorReply(98, "x", code = "tab_invalid"))
    runCurrent()
    assertTrue(shown.isEmpty())
    assertTrue(closed.isEmpty())
  }

  @Test
  fun `без отговор в срок - съобщение, че не е ясно`() = runTest {
    val a = actions()
    a.close("t1", "c1", "zsh")
    runCurrent()
    advanceTimeBy(TabActions.CLOSE_TIMEOUT_MS + 1)
    runCurrent()
    assertEquals(listOf(TabActions.CLOSE_UNKNOWN), shown)
    assertEquals(1, refreshes)
    // Късен отговор след таймаута вече не прави нищо.
    link.messages.emit(TabCloseReply(1, "t1", "w1"))
    runCurrent()
    assertTrue(closed.isEmpty())
  }

  @Test
  fun `нова сесия - отговорът по стария път още се приема`() = runTest {
    val a = actions()
    a.close("t1", "c1", "zsh")
    runCurrent()
    // Смяна relay → LAN: старият сокет е отворен и отговорът идва по него.
    link.hostSession.value = 2
    runCurrent()
    link.messages.emit(TabCloseReply(1, "t1", "w1"))
    runCurrent()
    assertEquals(listOf("Затворих таба „zsh“"), shown)
    assertEquals(listOf("c1"), closed)
  }

  @Test
  fun `без връзка - нищо не тръгва`() = runTest {
    val a = actions()
    link.hostSession.value = null
    runCurrent()
    a.close("t1", "c1", "zsh")
    runCurrent()
    assertTrue(link.sent.isEmpty())
    assertEquals(listOf("Няма връзка с Mac-а"), shown)
  }

  @Test
  fun `второ натискане докато чака - една заявка`() = runTest {
    val a = actions()
    a.close("t1", "c1", "zsh")
    a.close("t1", "c1", "zsh")
    runCurrent()
    assertEquals(1, link.sent.size)
  }
}
