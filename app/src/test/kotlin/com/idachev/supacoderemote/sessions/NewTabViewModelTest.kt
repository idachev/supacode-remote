package com.idachev.supacoderemote.sessions

import androidx.lifecycle.ViewModelStore
import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.ClientMessage
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.TabNewReply
import com.idachev.supacoderemote.protocol.TabNewRequest
import com.idachev.supacoderemote.terminal.GridSize
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NewTabViewModelTest {

  private val dispatcher = StandardTestDispatcher().also { Dispatchers.setMain(it) }
  private val link = FakeHostLink()
  private val notices = Notices()
  private val shown = mutableListOf<String>()
  private var refreshes = 0
  private val store = ViewModelStore()
  private val appScope = CoroutineScope(dispatcher)

  /** Мярката на терминала, с която тръгва новият таб. */
  private var grid: GridSize? = null
  private val vm = NewTabViewModel(
    link, notices, refresh = { refreshes++ }, appScope = appScope, timeoutMs = 12_000, startGrid = { grid },
  ).also {
    store.put("vm", it)
    it.setVisible(true)
  }

  private val reply = TabNewReply(id = 1, worktreeId = "w1", tabId = "t9", contentId = "c9")

  @After
  fun tearDown() {
    store.clear()
    appScope.cancel()
    Dispatchers.resetMain()
  }

  /** Събира отворените табове и съобщенията към потребителя до края на теста. */
  private fun TestScope.collect(): List<TabNewReply> {
    val opened = mutableListOf<TabNewReply>()
    backgroundScope.launch {
      vm.opened.collect { reply ->
        if (reply != null) {
          opened += reply
          vm.consumeOpened()
        }
      }
    }
    backgroundScope.launch { notices.messages.collect { shown += it } }
    runCurrent()
    return opened
  }

  private fun TestScope.create() {
    vm.create("w1")
    runCurrent()
  }

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  private fun TestScope.wait(ms: Long) {
    advanceTimeBy(ms)
    runCurrent()
  }

  @Test
  fun `една заявка, а отговорът ѝ отваря таба с contentId и опреснява списъка`() = runTest(dispatcher) {
    val opened = collect()
    // Натискане, докато чака, не праща втора; без мярка заявката е без размер.
    listOf("w1", "w1", "w2").forEach(vm::create)
    runCurrent()
    assertEquals(listOf<ClientMessage>(TabNewRequest(1, "w1", cols = null, rows = null)), link.sent)
    assertEquals("w1", vm.pendingWorktreeId.value)

    // Чужд отговор (друго id) не приключва чакането.
    emit(reply.copy(id = 99, contentId = "x"))
    assertEquals("w1", vm.pendingWorktreeId.value)

    emit(reply)
    assertEquals(listOf("c9"), opened.map { it.contentId })
    assertNull(vm.pendingWorktreeId.value)
    assertEquals(1, refreshes)
    assertTrue(shown.isEmpty())
  }

  @Test
  fun `с мярка от терминала tab new носи cols и rows`() = runTest(dispatcher) {
    grid = GridSize(120, 113)
    create()
    assertEquals(listOf<ClientMessage>(TabNewRequest(1, "w1", cols = 120, rows = 113)), link.sent)
  }

  @Test
  fun `грешка от Mac-а спира чакането и не отваря нищо`() = runTest(dispatcher) {
    val opened = collect()
    create()
    emit(ErrorReply(1, "unknown worktree"))
    assertNull(vm.pendingWorktreeId.value)
    assertTrue(opened.isEmpty())
    assertEquals(0, refreshes)
    // Съобщението на Mac-а показва AppContainer за всеки `error`; тук не се удвоява.
    assertTrue(shown.isEmpty())
    // Таймаутът е отменен: след 12 s не идва второ съобщение.
    wait(13_000)
    assertTrue(shown.isEmpty())
  }

  @Test
  fun `без отговор за 12 s чакането спира със съобщение`() = runTest(dispatcher) {
    val opened = collect()
    create()
    wait(11_999)
    assertEquals("w1", vm.pendingWorktreeId.value)
    wait(2)
    assertNull(vm.pendingWorktreeId.value)
    assertEquals(listOf("Mac-ът не отвори таб навреме"), shown)

    // Закъснял отговор след таймаута не отваря терминал.
    emit(reply)
    assertTrue(opened.isEmpty())
  }

  @Test
  fun `без онлайн Mac не се праща нищо`() = runTest(dispatcher) {
    collect()
    link.hostSession.value = null
    create()
    assertTrue(link.sent.isEmpty())
    assertNull(vm.pendingWorktreeId.value)
    assertEquals(listOf("Няма връзка с Mac-а"), shown)
  }

  @Test
  fun `отговор след напуснат екран само опреснява списъка`() = runTest(dispatcher) {
    val opened = collect()
    create()
    // Потребителят отваря друг таб, докато чака: екранът вече не се вижда.
    vm.setVisible(false)
    assertNull(vm.pendingWorktreeId.value)
    emit(reply)
    // Връща се на екрана: нищо не се отваря само, а новият таб е в списъка.
    vm.setVisible(true)
    runCurrent()
    assertTrue(opened.isEmpty())
    assertEquals(1, refreshes)
    // Тихата заявка няма таймаут към потребителя.
    wait(13_000)
    assertTrue(shown.isEmpty())
  }

  @Test
  fun `след Назад закъснелият отговор пак опреснява списъка`() = runTest(dispatcher) {
    val opened = collect()
    create()
    vm.setVisible(false)
    store.clear()
    runCurrent()
    emit(reply)
    assertTrue(opened.isEmpty())
    assertEquals(1, refreshes)
  }

  @Test
  fun `след Назад слушането спира с таймаута`() = runTest(dispatcher) {
    create()
    vm.setVisible(false)
    store.clear()
    wait(12_001)
    emit(reply)
    assertEquals(0, refreshes)
  }
}
