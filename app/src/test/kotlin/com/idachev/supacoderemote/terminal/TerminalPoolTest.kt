package com.idachev.supacoderemote.terminal

import android.content.ComponentCallbacks2
import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.AttachRequest
import com.idachev.supacoderemote.protocol.Attached
import com.idachev.supacoderemote.protocol.ClientMessage
import com.idachev.supacoderemote.protocol.DetachRequest
import com.idachev.supacoderemote.protocol.Detached
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ListReply
import com.idachev.supacoderemote.protocol.Output
import com.idachev.supacoderemote.protocol.Repository
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.SizeChanged
import com.idachev.supacoderemote.protocol.Tab
import com.idachev.supacoderemote.protocol.Worktree
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TerminalPoolTest {

  private class OrderedLink : FakeHostLink(caps = setOf("watch", "attach.keep")) {

    /** Редът на attach-овете и на detach-овете по другите пътища (ПБ1). */
    val order = mutableListOf<String>()

    override fun send(message: ClientMessage): Boolean {
      if (message is AttachRequest) order += "attach ${message.contentId}"
      return super.send(message)
    }

    override fun detachOtherPaths(contentId: String) {
      order += "other $contentId"
    }
  }

  private val dispatcher = StandardTestDispatcher()
  private val link = OrderedLink()
  private val hostChanges = MutableStateFlow<Any?>("office")

  /** Часовникът на пула; отделно от времето на dispatcher-а, за замразен процес във фон. */
  private var now = 0L
  private val pool = TerminalPool(
    link,
    Notices(),
    CoroutineScope(SupervisorJob() + dispatcher),
    hiddenCapBytes = 1024,
    resets = hostChanges,
    nowMs = { now },
  )

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  private fun TestScope.setSession(session: Int?) {
    link.hostSession.value = session
    runCurrent()
  }

  private fun attaches(contentId: String): List<AttachRequest> =
    link.sent.filterIsInstance<AttachRequest>().filter { it.contentId == contentId }

  private fun detaches(): List<String> = link.sent.filterIsInstance<DetachRequest>().map { it.contentId }

  /** Показва таба, без страницата му да е нова. */
  private fun TestScope.show(contentId: String, owner: Any = Any()): TerminalSession =
    pool.open(contentId, owner).also { runCurrent() }

  private fun TestScope.leave(contentId: String, owner: Any) {
    pool.leave(contentId, owner)
    runCurrent()
  }

  /** Екранът на таба: страницата е готова, Mac-ът отговаря с attached. Връща собственика. */
  private fun TestScope.enter(contentId: String): Any {
    val owner = Any()
    val session = show(contentId, owner)
    session.onWebReady()
    runCurrent()
    attaches(contentId).lastOrNull()?.let { emit(Attached(it.id, contentId, 80, 24)) }
    return owner
  }

  /** Отваряне и излизане — табът остава скрит в пула. */
  private fun TestScope.visit(contentId: String) = leave(contentId, enter(contentId))

  private fun ids(): List<String> = pool.sessions.map { it.contentId }

  @Test
  fun `последните четири таба остават закачени с keep, а петият пуска най-отдавна видяния`() = runTest(dispatcher) {
    visit("A")
    assertEquals(true, attaches("A").single().keep)
    listOf("B", "A", "B").forEach { visit(it) }
    assertEquals("бърза смяна", emptyList<String>(), detaches())

    val sentBefore = link.sent.size
    val owner = Any()
    assertEquals(AttachPhase.Attached(80, 24), show("A", owner).state.value.phase)
    assertEquals("връщането е без мрежа", sentBefore, link.sent.size)
    assertEquals(listOf("A", "B"), ids())
    leave("A", owner)

    listOf("C", "D", "E").forEach { visit(it) }
    assertEquals(listOf("B"), detaches())
    assertEquals(listOf("E", "D", "C", "A"), ids())
  }

  @Test
  fun `затворен или изчезнал таб излиза от пула без detach, а нов Mac го изчиства`() = runTest(dispatcher) {
    listOf("A", "B").forEach { visit(it) }
    enter("C")
    pool.forget("A")
    runCurrent()
    assertEquals("затворен от телефона", listOf("C", "B"), ids())
    emit(Detached("B", "session ended"))
    assertEquals("detached за скрит", listOf("C"), ids())
    // Видимият остава, а екранът показва „Свържи отново“.
    emit(Detached("C", "session ended"))
    assertEquals(listOf("C"), ids())
    assertEquals(AttachPhase.Detached("session ended"), pool.sessions.single().state.value.phase)
    assertTrue(detaches().isEmpty())
    visit("D")
    hostChanges.value = "home"
    runCurrent()
    assertEquals("смяна на Mac-а", emptyList<String>(), ids())
  }

  /** Видимият първо прави attach по новия път; неговият стар път спира gate-ът (АЦ2), не тук. */
  @Test
  fun `нова сесия прави attach на видимия и detach на скрития, а скритият — при връщане`() = runTest(dispatcher) {
    visit("A")
    enter("B")
    link.order.clear()
    setSession(2)
    assertEquals(listOf("attach B", "other A"), link.order)
    val hidden = pool.sessions.single { it.contentId == "A" }
    assertEquals(AttachPhase.Waiting, hidden.state.value.phase)
    emit(SizeChanged("A", 100, 30))
    assertEquals("size не го прави свързан", AttachPhase.Waiting, hidden.state.value.phase)
    show("A")
    assertEquals(listOf("attach B", "other A", "attach A"), link.order)
    assertEquals(true, attaches("A").last().keep)
  }

  /** ПБ1 (ДЗ8a): relay → LAN без видим таб — скритите не текат по relay-а до следващия attached. */
  @Test
  fun `нова сесия без видим таб пуска скритите по другите пътища`() = runTest(dispatcher) {
    visit("A")
    visit("B")
    link.order.clear()
    setSession(2)
    assertEquals(listOf("other B", "other A"), link.order)
    show("A")
    assertEquals(listOf("other B", "other A", "attach A"), link.order)
  }

  private fun listWith(vararg contentIds: String) = ListReply(
    id = null,
    repos = listOf(
      Repository(
        id = "r",
        name = "r",
        worktrees = listOf(Worktree(id = "w", name = "w", tabs = contentIds.map { Tab(id = "t-$it", contentId = it) })),
      ),
    ),
  )

  /** F4: list, поискан преди таба да съществува, може да дойде след отварянето му. */
  @Test
  fun `един стар list без скрития таб не го пуска, два поредни — пускат с detach`() = runTest(dispatcher) {
    visit("A")
    visit("C")
    // Видимият B никога не е в списъка — той остава.
    enter("B")
    emit(listWith("C"))
    assertEquals(listOf("B", "C", "A"), ids())
    // Табът се появява — броячът се нулира.
    emit(listWith("A", "C"))
    emit(listWith("C"))
    assertEquals(listOf("B", "C", "A"), ids())
    emit(listWith("C"))
    assertEquals(listOf("A"), detaches())
    assertEquals(listOf("B", "C"), ids())
    // Без сесия с host-а list-ът е закъснял от стария — не се гледа.
    setSession(null)
    repeat(2) { emit(listWith()) }
    assertEquals(listOf("B", "C"), ids())
  }

  @Test
  fun `attach_limit свива пула до видимия`() = runTest(dispatcher) {
    visit("A")
    visit("B")
    val c = show("C")
    c.onWebReady()
    runCurrent()
    emit(ErrorReply(attaches("C").single().id, "too many attached terminals", ErrorReply.ATTACH_LIMIT, "C"))
    assertEquals(listOf("B", "A"), detaches())
    assertEquals(listOf("C"), ids())
    assertEquals(2, attaches("C").size)
    assertEquals(AttachPhase.Attaching, c.state.value.phase)
    // Втори отказ: без нов опит, екранът показва грешката.
    emit(ErrorReply(attaches("C").last().id, "too many attached terminals", ErrorReply.ATTACH_LIMIT, "C"))
    assertEquals(2, attaches("C").size)
    assertEquals(AttachPhase.Detached("too many attached terminals"), c.state.value.phase)
  }

  // ---- без attach.keep ----

  @Test
  fun `без attach keep в caps пулът е само видимият, а късно затворен стар екран не го пуска`() = runTest(dispatcher) {
    link.hostCaps.value = emptySet()
    val oldOwner = enter("A")
    assertEquals(null, attaches("A").single().keep)
    // Новият екран на A е отворил същия таб, преди старият да се затвори.
    val newOwner = Any()
    val session = show("A", newOwner)
    leave("A", oldOwner)
    assertEquals(emptyList<String>(), detaches())
    assertEquals(listOf("A"), ids())
    assertTrue(session.visible)
    leave("A", newOwner)
    assertEquals(listOf("A"), detaches())
    enter("B")
    assertEquals(listOf("B"), ids())
  }

  @Test
  fun `без attach keep отварянето пуска другите`() = runTest(dispatcher) {
    visit("A")
    link.hostCaps.value = emptySet()
    enter("B")
    assertEquals(listOf("A"), detaches())
    assertEquals(listOf("B"), ids())
  }

  @Test
  fun `attach без keep маркира другите за attach`() = runTest(dispatcher) {
    visit("A")
    // Нов сокет без hello: caps още не са известни, затова attach-ът е без keep и Mac-ът
    // откача другите по тази връзка.
    link.hostCaps.value = null
    enter("B")
    assertEquals(null, attaches("B").single().keep)
    assertEquals(listOf("B", "A"), ids())
    show("A")
    assertEquals(2, attaches("A").size)
  }

  // ---- скрит таб ----

  @Test
  fun `изходът на скрит отива в буфера, при показване в commands, а препълнен буфер прави attach`() = runTest(dispatcher) {
    visit("A")
    val session = pool.sessions.single()
    val commands = mutableListOf<TerminalCommand>()
    backgroundScope.launch { session.commands.collect { commands += it } }
    runCurrent()
    commands.clear()
    emit(Output("A", "YQ=="))
    emit(SizeChanged("A", 100, 30))
    emit(Output("A", "Yg=="))
    assertEquals(emptyList<TerminalCommand>(), commands)
    // Размерът се знае веднага (заглавието), само страницата чака.
    assertEquals(AttachPhase.Attached(100, 30), session.state.value.phase)
    val owner = Any()
    assertSame(session, show("A", owner))
    assertEquals(
      listOf(TerminalCommand.Resize(100, 30), TerminalCommand.Write("YQ=="), TerminalCommand.Write("Yg==")),
      commands,
    )
    leave("A", owner)
    emit(Output("A", "x".repeat(2_000)))
    assertEquals(1, attaches("A").size)
    show("A")
    assertEquals(2, attaches("A").size)
  }

  /**
   * F3: страницата на скрит таб се е заредила чак след като екранът е излязъл. Attach оттук би
   * бил без keep при неизвестни caps и би спрял видимия — тръгва при показване.
   */
  @Test
  fun `страница, заредена докато табът е скрит, не прави attach`() = runTest(dispatcher) {
    val owner = Any()
    val a = pool.open("A", owner)
    leave("A", owner)
    a.onWebReady()
    runCurrent()
    assertEquals(emptyList<AttachRequest>(), attaches("A"))
    show("A")
    assertEquals(1, attaches("A").size)
  }

  // ---- фон и памет ----

  @Test
  fun `фон пуска скритите, а връщане преди 5 min ги оставя в пула за нов attach`() = runTest(dispatcher) {
    visit("A")
    enter("B")
    pool.backgrounded()
    runCurrent()
    assertEquals(listOf("A"), detaches())
    advanceTimeBy(TerminalPool.BACKGROUND_SHRINK_MS - 60_000)
    now = TerminalPool.BACKGROUND_SHRINK_MS - 60_000
    pool.foregrounded()
    advanceTimeBy(120_000)
    runCurrent()
    assertEquals(listOf("B", "A"), ids())
    show("A")
    assertEquals(2, attaches("A").size)
  }

  @Test
  fun `5 min във фон свиват пула`() = runTest(dispatcher) {
    visit("A")
    enter("B")
    pool.backgrounded()
    advanceTimeBy(TerminalPool.BACKGROUND_SHRINK_MS - 1)
    runCurrent()
    assertEquals(listOf("B", "A"), ids())
    advanceTimeBy(2)
    runCurrent()
    // Видимият остава: неговото WebView е на екрана, когато приложението се върне.
    assertEquals(listOf("B"), ids())
  }

  /** Замразен във фон процес не върти таймери: часовникът решава при връщането. */
  @Test
  fun `след 5 min във фон по часовника пулът се свива при връщане`() = runTest(dispatcher) {
    visit("A")
    enter("B")
    pool.backgrounded()
    now = TerminalPool.BACKGROUND_SHRINK_MS + 1
    pool.foregrounded()
    runCurrent()
    assertEquals(listOf("B"), ids())
  }

  @Test
  fun `недостиг на памет свива пула, скриването на UI не`() {
    listOf(
      ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
      ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
      ComponentCallbacks2.TRIM_MEMORY_MODERATE,
      ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
    ).forEach { assertTrue("$it", TerminalPool.shrinksOnTrim(it)) }
    listOf(
      ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
      ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
      ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
    ).forEach { assertFalse("$it", TerminalPool.shrinksOnTrim(it)) }
  }
}
