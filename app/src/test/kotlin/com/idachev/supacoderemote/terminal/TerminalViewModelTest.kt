package com.idachev.supacoderemote.terminal

import androidx.lifecycle.ViewModelStore
import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.images.ImageComposer
import com.idachev.supacoderemote.images.ImageDraft
import com.idachev.supacoderemote.images.ImageOutcome
import com.idachev.supacoderemote.images.ImageSource
import com.idachev.supacoderemote.images.ReducedImage
import com.idachev.supacoderemote.protocol.AttachRequest
import com.idachev.supacoderemote.protocol.Attached
import com.idachev.supacoderemote.protocol.DetachRequest
import com.idachev.supacoderemote.protocol.Caps
import com.idachev.supacoderemote.protocol.Detached
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ImagePasteReply
import com.idachev.supacoderemote.protocol.ImagePasteRequest
import com.idachev.supacoderemote.protocol.InputRequest
import com.idachev.supacoderemote.protocol.Output
import com.idachev.supacoderemote.protocol.ResizeRequest
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.SizeChanged
import com.idachev.supacoderemote.protocol.SuggestRequest
import com.idachev.supacoderemote.protocol.Suggestions
import com.idachev.supacoderemote.protocol.TerminalBytes
import com.idachev.supacoderemote.protocol.TerminalKeys
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TerminalViewModelTest {

  private val dispatcher = StandardTestDispatcher().also { Dispatchers.setMain(it) }
  private val link = FakeHostLink(session = null)
  private val store = ViewModelStore()
  private var overscrollToProgram = true
  private var readOnly = false
  private val notices = Notices()

  /** Терминалът живее в пула; scope-ът му е на същия тестов dispatcher, както main. */
  private val pool = newPool()
  private val vm = newViewModel()

  private fun newPool(pauseCapBytes: Long = OutputPause.CAP_BYTES) =
    TerminalPool(link, Notices(), CoroutineScope(SupervisorJob() + dispatcher), pauseCapBytes = pauseCapBytes)

  private fun newViewModel(contentId: String = "c1", pool: TerminalPool = this.pool) = TerminalViewModel(
    link,
    notices,
    contentId,
    pool,
    imageReducer = { ReducedImage(byteArrayOf(1, 2, 3)) },
    tabReadOnly = { readOnly },
    suggestTimeoutMs = 5_000,
    overscrollToProgram = { overscrollToProgram },
    nowMs = { dispatcher.scheduler.currentTime },
  ).also { store.put("vm ${store.keys().size}", it) }

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  private fun TestScope.setSession(session: Int?) {
    link.hostSession.value = session
    runCurrent()
  }

  private fun TestScope.collectCommands(screen: TerminalViewModel = vm): MutableList<TerminalCommand> {
    val out = mutableListOf<TerminalCommand>()
    backgroundScope.launch { screen.commands.collect { out += it } }
    runCurrent()
    return out
  }

  /** Отворен екран на закачен терминал. [commands] съдържа само командите оттук нататък. */
  private fun TestScope.attached(
    screen: TerminalViewModel = vm,
    commands: MutableList<TerminalCommand> = collectCommands(screen),
  ): MutableList<TerminalCommand> {
    setSession(1)
    screen.onWebReady()
    emit(Attached(1, "c1", 120, 40))
    commands.clear()
    return commands
  }

  private fun attaches(): Int = link.sent.count { it is AttachRequest }

  private fun inputs(): List<String> =
    link.sent.filterIsInstance<InputRequest>().map { TerminalBytes.decode(it.b64).decodeToString() }

  /** Входът от последното питане насам. */
  private fun takeInputs(): List<String> = inputs().also { link.sent.clear() }

  // ---- attach ----

  @Test
  fun `attach тръгва, щом има и страница, и онлайн host, а attached, out и size стигат в ред`() = runTest(dispatcher) {
    runCurrent()
    vm.onWebReady()
    val commands = collectCommands()
    assertTrue("без host", link.sent.isEmpty())
    setSession(1)
    assertEquals(listOf(AttachRequest(1, "c1", scrollback = 500)), link.sent)
    assertEquals(AttachPhase.Attaching, vm.state.value.phase)
    emit(Attached(1, "c1", 120, 40))
    emit(Output("c1", "aGk="))
    emit(Output("other", "eA=="))
    emit(SizeChanged("c1", 120, 40))
    emit(SizeChanged("c1", 120, 40))
    emit(SizeChanged("c1", 100, 30))
    assertEquals(
      "и `size` със същия размер преоразмерява страницата",
      listOf(
        TerminalCommand.Init(120, 40),
        TerminalCommand.Write("aGk="),
        TerminalCommand.Resize(120, 40),
        TerminalCommand.Resize(120, 40),
        TerminalCommand.Resize(100, 30),
      ),
      commands,
    )
    assertEquals(AttachPhase.Attached(100, 30), vm.state.value.phase)
  }

  /** Вход тръгва чак след собствения `attached`, не след чужд `size`. */
  @Test
  fun `нова сесия прави нов attach, а вход тръгва чак след неговия attached`() = runTest(dispatcher) {
    attached()
    setSession(null)
    assertEquals(AttachPhase.Waiting, vm.state.value.phase)
    setSession(2)
    assertEquals("host-ът падна и се върна", 2, attaches())
    emit(Attached(2, "c1", 120, 40))
    // RelayClient вдига сесията направо с едно, когато LAN падне, а relay-ът е горе.
    setSession(3)
    assertEquals("смяна на пътя без прекъсване", 3, attaches())
    emit(SizeChanged("c1", 100, 30))
    assertEquals(AttachPhase.Attaching, vm.state.value.phase)
    vm.sendKey("y")
    assertEquals(emptyList<String>(), inputs())
    emit(Attached(3, "c1", 100, 30))
    vm.sendKey("y")
    assertEquals(listOf("y"), inputs())
  }

  @Test
  fun `detached показва причината и след size, а „Свържи отново“ прави нов attach`() = runTest(dispatcher) {
    attached()
    emit(Detached("c1", "session ended"))
    assertEquals(AttachPhase.Detached("session ended"), vm.state.value.phase)
    emit(SizeChanged("c1", 100, 30))
    assertEquals(AttachPhase.Detached("session ended"), vm.state.value.phase)
    vm.reattach()
    assertEquals(2, attaches())
  }

  @Test
  fun `при затваряне на екрана се праща detach`() = runTest(dispatcher) {
    runCurrent()
    store.clear()
    assertEquals(DetachRequest("c1"), link.sent.last())
  }

  /** Скрит екран (друг отгоре, завъртане) не рисува. Връщането към таб е без мрежа. */
  @Test
  fun `с attach keep изходът на скрит екран чака, а затвореният остава жив в пула`() = runTest(dispatcher) {
    link.hostCaps.value = setOf("attach.keep")
    val commands = attached()
    vm.onHidden()
    emit(Output("c1", "aGk="))
    assertTrue(commands.isEmpty())
    vm.onShown()
    runCurrent()
    assertEquals(listOf<TerminalCommand>(TerminalCommand.Write("aGk=")), commands)
    store.clear()
    runCurrent()
    assertEquals(listOf("c1"), pool.sessions.map { it.contentId })
    val again = newViewModel()
    runCurrent()
    assertEquals(AttachPhase.Attached(120, 40), again.state.value.phase)
    assertEquals(1, attaches())
    assertTrue(link.sent.none { it is DetachRequest })
  }

  // ---- вход ----

  @Test
  fun `редът тръгва с отделен по-късен Enter, който нищо не изпреварва`() = runTest(dispatcher) {
    setSession(1)
    assertFalse("без attach", vm.sendLine("ls"))
    assertTrue(inputs().isEmpty())
    attached()
    assertTrue(vm.sendLine("echo здравей 👋"))
    runCurrent()
    assertEquals(listOf("echo здравей 👋"), takeInputs())
    advanceTimeBy(TerminalViewModel.ENTER_DELAY_MS + 1)
    assertEquals(listOf("\r"), takeInputs())

    vm.sendLine("hi")
    vm.sendKey("\u0003")
    advanceUntilIdle()
    assertEquals("клавиш преди чакащия Enter", listOf("hi", "\r", "\u0003"), takeInputs())

    assertTrue(vm.sendLine(""))
    assertEquals("празно поле — само Enter, веднага", listOf("\r"), takeInputs())

    vm.sendLine("hi")
    store.clear()
    assertEquals("затворен екран", listOf("hi", "\r"), inputs())
    assertEquals(DetachRequest("c1"), link.sent.last())
  }

  @Test
  fun `лепкавият Ctrl превръща следващата буква в control код веднъж, и при живите клавиши`() = runTest(dispatcher) {
    attached()
    vm.toggleCtrl()
    assertTrue(vm.consumeCtrl('c'))
    assertFalse(vm.state.value.ctrlSticky)
    assertFalse(vm.consumeCtrl('c'))
    vm.toggleCtrl()
    assertTrue(vm.consumeCtrl('d'))
    vm.toggleCtrl()
    assertFalse(vm.consumeCtrl('1'))
    assertTrue(vm.state.value.ctrlSticky)
    vm.sendKey("\t")
    assertFalse(vm.state.value.ctrlSticky)
    assertEquals(listOf("\u0003", "\u0004", "\t"), takeInputs())

    vm.setLiveKeys(true)
    assertTrue(vm.state.value.liveKeys)
    vm.sendLive("y")
    vm.toggleCtrl()
    vm.sendLive("c")
    vm.sendLive("ж\u007f\r")
    assertEquals(listOf("y", "\u0003", "ж\u007f\r"), takeInputs())
  }

  @Test
  fun `Изчисти трие историята на телефона и праща Ctrl+L към програмата`() = runTest(dispatcher) {
    val commands = attached()
    vm.clearTerminal()
    runCurrent()
    assertTrue(TerminalCommand.ClearHistory in commands)
    assertEquals(listOf("\u000c"), inputs())
  }

  @Test
  fun `предложенията само се показват, а грешка или изтекло време спират чакането`() = runTest(dispatcher) {
    fun suggest(): Int {
      vm.suggest()
      assertTrue(vm.state.value.suggesting)
      return link.sent.filterIsInstance<SuggestRequest>().last().id
    }
    setSession(1)
    emit(ErrorReply(suggest(), "claude failed"))
    assertFalse("грешка", vm.state.value.suggesting)
    suggest()
    advanceTimeBy(5_001)
    runCurrent()
    assertFalse("изтекло време", vm.state.value.suggesting)

    attached()
    emit(Suggestions(suggest(), "c1", listOf("git status", "/btw")))
    assertFalse(vm.state.value.suggesting)
    assertEquals(listOf("git status", "/btw"), vm.state.value.suggestions)
    advanceUntilIdle()
    assertTrue("никога не се пращат", inputs().isEmpty())
    assertEquals(3, link.sent.count { it is SuggestRequest })
  }

  // ---- размер и ленти ----

  @Test
  fun `„Размер по този екран“ праща resize с мярката на страницата, а отказът я освобождава`() = runTest(dispatcher) {
    vm.onGrid(64, 38)
    assertTrue("без attach", link.sent.none { it is ResizeRequest })
    val commands = attached()
    vm.fitToScreen()
    runCurrent()
    assertTrue(TerminalCommand.MeasureGrid in commands)
    vm.onGrid(64, 38)
    assertEquals(ResizeRequest("c1", 64, 38), link.sent.last())

    commands.clear()
    emit(ErrorReply(null, "gone", code = ErrorReply.RESIZE_FAILED, contentId = "other"))
    emit(ErrorReply(null, "boom", code = "brand_new", contentId = "c1"))
    assertTrue("друг таб или друга грешка: $commands", commands.isEmpty())
    emit(ErrorReply(null, "terminal not ready", code = ErrorReply.RESIZE_FAILED, contentId = "c1"))
    assertEquals(listOf<TerminalCommand>(TerminalCommand.ResizeFailed), commands)
    // Терминалът остава закачен със стария размер: грешката е само за размера.
    assertEquals(AttachPhase.Attached(120, 40), vm.state.value.phase)
  }

  @Test
  fun `лентите са скрити по подразбиране, показват се с бутоните и не минават към другия таб`() = runTest(dispatcher) {
    val hidden = TerminalBars(topBar = false, input = false)
    assertEquals(hidden, vm.state.value.bars)
    vm.toggleTopBar()
    assertEquals(hidden.copy(topBar = true), vm.state.value.bars)
    vm.setInputShown(true)
    assertEquals(TerminalBars(topBar = true, input = true), vm.state.value.bars)
    assertEquals("следващият таб", hidden, newViewModel("c2").state.value.bars)
    assertEquals(TerminalBars(topBar = true, input = true), vm.state.value.bars)
    vm.toggleTopBar()
    vm.setInputShown(false)
    assertEquals(hidden, vm.state.value.bars)
    runCurrent()
    assertTrue("нищо към PTY-то", link.sent.isEmpty())
  }

  // ---- скрол и „Най-долу“ ----

  @Test
  fun `скролът отвъд историята и бутоните минават през страницата, а байтовете ѝ — към PTY-то`() = runTest(dispatcher) {
    val commands = collectCommands()
    setSession(1)
    vm.onWebReady()
    vm.onOverscroll(up = true)
    vm.scrollWheel(up = true)
    vm.onWheelInput("")
    runCurrent()
    assertTrue("без attach — нищо", commands.wheels().isEmpty())
    attached(commands = commands)
    vm.onOverscroll(up = true)
    vm.onOverscroll(up = false)
    vm.scrollWheel(up = true)
    vm.scrollWheel(up = false)
    overscrollToProgram = false
    vm.onOverscroll(up = true)
    runCurrent()
    val upThenDown = listOf(TerminalCommand.Wheel(true), TerminalCommand.Wheel(false))
    assertEquals(upThenDown + upThenDown, commands.wheels())
    assertTrue("PgUp / PgDn вече не се пращат", inputs().isEmpty())
    vm.onWheelInput("\u001b[<64;61;21M")
    vm.onWheelInput("")
    assertEquals(listOf("\u001b[<64;61;21M"), inputs())
  }

  private val sgrDown = "\u001b[<65;61;21M"

  private fun List<TerminalCommand>.wheels() = filterIsInstance<TerminalCommand.Wheel>()

  /**
   * Страницата отговаря на всеки пакет с mouse report-и (програмата следи мишката), а
   * екранът се мени за първите [changingRounds] пакета — после е на дъното. Програмата може
   * да праща `out` и на дъното: важи само екранът.
   */
  private fun TestScope.respondToWheels(commands: List<TerminalCommand>, changingRounds: Int = Int.MAX_VALUE) {
    backgroundScope.launch {
      var seen = 0
      var reported = 0
      while (true) {
        val wheels = commands.wheels().size
        if (wheels > seen) {
          seen = wheels
          vm.onWheelInput(sgrDown)
          vm.onWheelInput(sgrDown)
          link.messages.tryEmit(Output("c1", "eA=="))
        }
        val reports = commands.count { it is TerminalCommand.ReportScreen }
        if (reports > reported) {
          reported = reports
          vm.onScreenSignature(minOf(reports, changingRounds))
        }
        delay(1)
      }
    }
  }

  private fun TestScope.waitOutJump() {
    advanceTimeBy(TerminalViewModel.JUMP_MAX_MS + 1_000)
    runCurrent()
  }

  @Test
  fun `„Най-долу“ скролира, докато идват нови редове, и спира, щом екранът спре да се мени`() = runTest(dispatcher) {
    val commands = attached()
    respondToWheels(commands, changingRounds = 7)
    vm.jumpToBottom()
    runCurrent()
    assertTrue(vm.state.value.jumping)
    waitOutJump()
    assertEquals(TerminalCommand.ScrollToBottom, commands.first())
    val wheels = commands.wheels()
    // 7 пакета с промяна и още няколко, докато изтече времето без нови редове.
    assertTrue("пакети: ${wheels.size}", wheels.size in 9..13)
    assertTrue(wheels.all { !it.up && it.lines == TerminalViewModel.JUMP_LINES && it.programOnly })
    assertEquals(List(wheels.size * 2) { sgrDown }, inputs())
    assertFalse(vm.state.value.jumping)
  }

  @Test
  fun `„Най-долу“ при агент, който пише нови редове, спира на тавана`() = runTest(dispatcher) {
    val commands = attached()
    respondToWheels(commands)
    vm.jumpToBottom()
    waitOutJump()
    val atCap = commands.wheels().size
    assertTrue("пакетите текат до тавана: $atCap", atCap > 50)
    waitOutJump()
    assertEquals(atCap, commands.wheels().size)
    assertFalse(vm.state.value.jumping)
  }

  @Test
  fun `„Най-долу“ спира след първия пакет, ако програмата не следи мишката`() = runTest(dispatcher) {
    val commands = attached()
    vm.jumpToBottom()
    waitOutJump()
    assertEquals(listOf(TerminalCommand.ScrollToBottom), commands.filter { it !is TerminalCommand.Wheel })
    assertEquals(1, commands.wheels().size)
    assertTrue(inputs().isEmpty())
  }

  @Test
  fun `„Най-долу“ спира при второ докосване, вход, detached, паднала връзка и скрит екран`() = runTest(dispatcher) {
    link.hostCaps.value = setOf("attach.keep")
    val commands = attached()
    respondToWheels(commands)

    fun assertStops(reason: String, stop: () -> Unit) {
      val start = commands.wheels().size
      vm.jumpToBottom()
      advanceTimeBy(TerminalViewModel.JUMP_EVERY_MS * 3)
      runCurrent()
      val before = commands.wheels().size
      assertTrue("$reason: тръгнал е", vm.state.value.jumping && before >= start + 2)
      stop()
      runCurrent()
      // Веднага, не чак когато страницата спре да отговаря.
      assertFalse(reason, vm.state.value.jumping)
      waitOutJump()
      assertEquals(reason, before, commands.wheels().size)
    }

    assertStops("второ докосване") { vm.jumpToBottom() }
    assertStops("вход") {
      vm.sendKey("q")
      // Закъснял отговор на страницата не го пуска пак.
      vm.onWheelInput(sgrDown)
    }
    assertTrue("редът пак тръгва", "q" in inputs())
    assertStops("detached") { emit(Detached("c1", "край")) }
    emit(Attached(2, "c1", 120, 40))
    assertStops("паднала връзка") { link.hostSession.value = null }
    setSession(2)
    emit(Attached(3, "c1", 120, 40))
    // Под „Настройка“ или при завъртане табът е скрит.
    assertStops("скрит екран") { vm.onHidden() }
  }

  // ---- маркиране и „Пауза“ ----

  private val marked = TerminalSelection(Cell(1, 0), Cell(4, 0), cols = 10, rows = 3)

  @Test
  fun `маркираното се нагласява с ◀ ▶, страницата показва точно него, а Копирай и Отказ го махат`() = runTest(dispatcher) {
    vm.onWebReady()
    val commands = collectCommands()
    vm.moveSelectionEnd(1)
    vm.copySelection()
    runCurrent()
    assertTrue("без маркирано", commands.isEmpty())

    vm.onSelection(TerminalSelection(Cell(9, 1), Cell(2, 2), cols = 10, rows = 3))
    vm.moveSelectionStart(1)
    vm.moveSelectionEnd(1)
    runCurrent()
    assertEquals(TerminalSelection(Cell(0, 2), Cell(3, 2), cols = 10, rows = 3), vm.state.value.selection)
    assertEquals(
      listOf<TerminalCommand>(
        TerminalCommand.Select(Cell(0, 2), Cell(2, 2)),
        TerminalCommand.Select(Cell(0, 2), Cell(3, 2)),
      ),
      commands,
    )

    commands.clear()
    vm.onSelection(TerminalSelection(Cell(0, 0), Cell(0, 0), cols = 10, rows = 3))
    vm.moveSelectionStart(-1)
    vm.moveSelectionStart(1)
    vm.moveSelectionEnd(-1)
    runCurrent()
    assertTrue("крачка в стената", commands.isEmpty())

    vm.onSelection(marked)
    vm.copySelection()
    runCurrent()
    assertNull(vm.state.value.selection)
    vm.onSelection(marked)
    vm.clearSelection()
    runCurrent()
    assertNull(vm.state.value.selection)
    vm.requestText()
    runCurrent()
    assertEquals(
      listOf(TerminalCommand.CopySelection, TerminalCommand.ClearSelection, TerminalCommand.RequestText),
      commands,
    )
    assertTrue("нищо към PTY-то", link.sent.none { it is InputRequest })
  }

  @Test
  fun `нов изход докладва диапазона наново и ◀ ▶ тръгват от него`() = runTest(dispatcher) {
    vm.onWebReady()
    val commands = collectCommands()
    // Краят е на последния ред: без нов доклад ▶ спира тук.
    vm.onSelection(TerminalSelection(Cell(2, 4), Cell(9, 4), cols = 10, rows = 5))
    // Историята е изрязана с 2 реда, а буферът е пораснал: страницата казва новото място.
    vm.onSelection(TerminalSelection.of(Cell(2, 2), Cell(9, 2), cols = 10, rows = 8))
    vm.moveSelectionEnd(1)
    vm.moveSelectionStart(-1)
    runCurrent()
    assertEquals(TerminalSelection(Cell(1, 2), Cell(0, 3), cols = 10, rows = 8), vm.state.value.selection)
    assertEquals(
      listOf<TerminalCommand>(
        TerminalCommand.Select(Cell(2, 2), Cell(0, 3)),
        TerminalCommand.Select(Cell(1, 2), Cell(0, 3)),
      ),
      commands,
    )
    // Изрязано изцяло: лентата изчезва.
    vm.onSelection(null)
    assertNull(vm.state.value.selection)
  }

  @Test
  fun `при маркирано изходът чака и се пише по ред след Копирай, вход, size или изчезнало маркирано`() = runTest(dispatcher) {
    val commands = attached()

    fun assertFlushed(reason: String, vararg expected: TerminalCommand) {
      assertEquals(reason, expected.toList(), commands)
      assertNull(reason, vm.state.value.selection)
      assertNull(reason, vm.state.value.pausedBytes)
      commands.clear()
    }

    vm.onSelection(marked)
    assertEquals(0L, vm.state.value.pausedBytes)
    emit(Output("c1", "aGk="))
    emit(Output("c1", "eA=="))
    assertTrue(commands.isEmpty())
    advanceTimeBy(TerminalViewModel.PAUSE_TICK_MS + 1)
    runCurrent()
    assertEquals(3L, vm.state.value.pausedBytes)
    vm.copySelection()
    runCurrent()
    assertFlushed("Копирай", TerminalCommand.CopySelection, TerminalCommand.Write("aGk="), TerminalCommand.Write("eA=="))
    emit(Output("c1", "YWJj"))
    assertFlushed("без пауза", TerminalCommand.Write("YWJj"))

    vm.onSelection(marked)
    emit(Output("c1", "aGk="))
    vm.sendKey(TerminalKeys.PAGE_UP)
    runCurrent()
    assertFlushed("вход", TerminalCommand.ClearSelection, TerminalCommand.Write("aGk="))
    assertEquals(listOf(TerminalKeys.PAGE_UP), inputs())

    vm.onSelection(marked)
    emit(Output("c1", "aGk="))
    emit(SizeChanged("c1", 12, 4))
    assertFlushed("size", TerminalCommand.ClearSelection, TerminalCommand.Write("aGk="), TerminalCommand.Resize(12, 4))

    vm.onSelection(marked)
    emit(Output("c1", "aGk="))
    vm.onSelection(null)
    runCurrent()
    assertFlushed("изчезнало в страницата", TerminalCommand.Write("aGk="))
  }

  @Test
  fun `над тавана паузата спира сама и маркираното се отменя`() = runTest(dispatcher) {
    store.clear()
    val small = newViewModel(pool = newPool(pauseCapBytes = 3))
    val commands = attached(small)
    small.onSelection(marked)
    emit(Output("c1", "YWJj"))
    assertTrue(commands.isEmpty())
    emit(Output("c1", "eA=="))
    assertEquals(
      listOf(TerminalCommand.ClearSelection, TerminalCommand.Write("YWJj"), TerminalCommand.Write("eA==")),
      commands,
    )
    assertNull(small.state.value.selection)
    assertNull(small.state.value.pausedBytes)
  }

  // ---- картинки ----

  private object Photo : ImageSource

  /** Какво е тръгнало към Mac-а по ред: „картинка“ или текстът на входа. */
  private fun arrived(): List<String> = link.sent.mapNotNull {
    when (it) {
      is ImagePasteRequest -> "картинка"
      is InputRequest -> TerminalBytes.decode(it.b64).decodeToString()
      else -> null
    }
  }

  private fun TestScope.accept() = emit(ImagePasteReply(link.sent.filterIsInstance<ImagePasteRequest>().last().id, "c1"))

  private fun TestScope.collectNotices(): List<String> {
    val shown = mutableListOf<String>()
    backgroundScope.launch { notices.messages.collect { shown += it } }
    runCurrent()
    return shown
  }

  @Test
  fun `картинките в полето чакат „Прати“, после по ред те, текстът и Enter, и чак тогава полето се чисти`() = runTest(dispatcher) {
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    attached()
    vm.addImages(listOf(Photo, Photo))
    runCurrent()
    assertEquals(emptyList<String>(), arrived())
    assertFalse("текстът още стои", vm.sendLine("виж ги"))
    runCurrent()
    // Relay → LAN, докато първата чака: отговорът ѝ идва по стария път, а втората чака новия attached.
    setSession(2)
    accept()
    assertEquals(listOf("картинка"), arrived())
    emit(Attached(link.sent.filterIsInstance<AttachRequest>().last().id, "c1", 120, 40))
    assertEquals(listOf("картинка", "картинка"), arrived())
    assertFalse(vm.state.value.lineSent)
    accept()
    assertTrue(vm.state.value.lineSent)
    assertEquals(listOf("картинка", "картинка", "виж ги"), arrived())
    advanceTimeBy(TerminalViewModel.ENTER_DELAY_MS + 1)
    assertEquals(listOf("картинка", "картинка", "виж ги", "\r"), arrived())
    assertEquals("помни се за докосване на миниатюрата ѝ, същата — веднъж", 1, pool.sentTo("c1").size)
  }

  @Test
  fun `отказана картинка не се помни, а с неизвестен изход — да`() = runTest(dispatcher) {
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    attached()
    vm.setLiveKeys(true)
    vm.addImages(listOf(Photo))
    runCurrent()
    emit(ErrorReply(link.sent.filterIsInstance<ImagePasteRequest>().last().id, "отказ", code = "image_failed", contentId = "c1"))
    assertEquals(0, pool.sentTo("c1").size)
    vm.addImages(listOf(Photo))
    runCurrent()
    store.clear()
    runCurrent()
    assertEquals("екранът е затворен преди отговора", 1, pool.sentTo("c1").size)
  }

  @Test
  fun `само картинка, без текст - Enter идва след същата пауза`() = runTest(dispatcher) {
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    attached()
    vm.addImages(listOf(Photo))
    vm.sendLine("")
    runCurrent()
    accept()
    assertEquals(listOf("картинка"), arrived())
    advanceTimeBy(TerminalViewModel.ENTER_DELAY_MS + 1)
    assertEquals(listOf("картинка", "\r"), arrived())
  }

  @Test
  fun `провалена картинка спира текста и Enter, а те остават в полето`() = runTest(dispatcher) {
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    attached()
    vm.addImages(listOf(Photo))
    vm.sendLine("виж я")
    runCurrent()
    assertFalse("„Предложи“ не сменя текста по средата", vm.canEditLine())
    link.connection.complete()
    setSession(null)
    advanceUntilIdle()
    assertEquals(listOf("картинка"), arrived())
    assertFalse(vm.state.value.lineSent)
    assertEquals(ImageDraft.Status.UNKNOWN, vm.images.value.drafts.single().status)
  }

  @Test
  fun `при „Живи клавиши“ картинката тръгва веднага, но след Enter-а на пратения ред`() = runTest(dispatcher) {
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    val shown = collectNotices()
    attached()
    assertTrue(vm.sendLine("ls"))
    vm.setLiveKeys(true)
    vm.addImages(listOf(Photo))
    runCurrent()
    assertEquals(listOf("ls"), arrived())
    advanceTimeBy(TerminalViewModel.ENTER_DELAY_MS + 1)
    assertEquals(listOf("ls", "\r", "картинка"), arrived())
    // Ред по същото време би изпреварил картинката.
    assertFalse(vm.sendLine("опиши я"))
    runCurrent()
    assertEquals(listOf(ImageComposer.PENDING), shown)
    accept()
    assertTrue(vm.sendLine("опиши я"))
  }

  @Test
  fun `картинка, избрана докато връзката я няма, тръгва веднъж след новия attached`() = runTest(dispatcher) {
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    attached()
    vm.setLiveKeys(true)
    // Галерията е друг екран: приложението е във фон и връзката е затворена.
    link.hostCaps.value = null
    setSession(null)
    vm.addImages(listOf(Photo))
    runCurrent()
    setSession(2)
    assertEquals(emptyList<String>(), arrived())
    emit(Attached(link.sent.filterIsInstance<AttachRequest>().last().id, "c1", 120, 40))
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    runCurrent()
    assertEquals(listOf("картинка"), arrived())
  }

  @Test
  fun `стар Mac или таб само за четене не взимат картинка, а излизане казва колко са останали`() = runTest(dispatcher) {
    val shown = collectNotices()
    link.hostCaps.value = setOf(Caps.ATTACH_KEEP)
    attached()
    vm.addImages(listOf(Photo))
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    readOnly = true
    vm.addImages(listOf(Photo))
    runCurrent()
    assertEquals(listOf(ImagePaster.UNSUPPORTED, "Табът е само за четене — картинката не е изпратена"), shown)
    assertEquals(0, vm.images.value.drafts.size)

    readOnly = false
    vm.addImages(listOf(Photo, Photo))
    runCurrent()
    store.clear()
    runCurrent()
    assertEquals("Излезе от терминала: неизпратени картинки — 2", shown.last())
  }

  @Test
  fun `излизане, докато картинка пътува, казва, че изходът е неизвестен, и брои останалите`() = runTest(dispatcher) {
    val shown = collectNotices()
    link.hostCaps.value = setOf(Caps.IMAGE_PASTE)
    attached()
    vm.setLiveKeys(true)
    vm.addImages(listOf(Photo, Photo))
    runCurrent()
    assertEquals(listOf("картинка"), arrived())
    store.clear()
    runCurrent()
    assertEquals(listOf(ImageOutcome.Unknown.MESSAGE, "Излезе от терминала: неизпратени картинки — 1"), shown)
  }

  @Test
  fun `картинка, която още чака връзката при излизане, се брои за неизпратена`() = runTest(dispatcher) {
    val shown = collectNotices()
    vm.setLiveKeys(true)
    vm.addImages(listOf(Photo))
    runCurrent()
    store.clear()
    runCurrent()
    assertEquals(listOf("Излезе от терминала: неизпратени картинки — 1"), shown)
  }

  @Test
  fun `Enter не тръгва в друга сесия от тази на текста си`() = runTest(dispatcher) {
    val shown = collectNotices()
    attached()
    assertTrue(vm.sendLine("rm стар"))
    setSession(2)
    emit(Attached(link.sent.filterIsInstance<AttachRequest>().last().id, "c1", 120, 40))
    advanceTimeBy(TerminalViewModel.ENTER_DELAY_MS + 1)
    assertEquals(listOf("rm стар"), inputs())
    assertEquals(listOf("Връзката се смени — Enter не е изпратен"), shown)

    // Сесията се сменя, докато самият текст тръгва.
    link.onSend = { link.hostSession.value = 3 }
    link.sent.clear()
    vm.sendLine("rm пак")
    link.onSend = {}
    runCurrent()
    emit(Attached(link.sent.filterIsInstance<AttachRequest>().last().id, "c1", 120, 40))
    advanceTimeBy(TerminalViewModel.ENTER_DELAY_MS + 1)
    assertEquals(listOf("rm пак"), inputs())
  }
}
