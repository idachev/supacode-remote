package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.AttachRequest
import com.idachev.supacoderemote.protocol.Attached
import com.idachev.supacoderemote.protocol.Caps
import com.idachev.supacoderemote.protocol.ListReply
import com.idachev.supacoderemote.protocol.Output
import com.idachev.supacoderemote.protocol.Repository
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.Tab
import com.idachev.supacoderemote.protocol.TerminalBytes
import com.idachev.supacoderemote.protocol.Worktree
import com.idachev.supacoderemote.testing.FakeHostLink
import com.idachev.supacoderemote.testing.KittyStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Картинките от изхода: какво и кога стига до страницата на таба. */
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalPoolImagesTest {

  private val dispatcher = StandardTestDispatcher()
  private val link = FakeHostLink(caps = setOf(Caps.ATTACH_KEEP))
  private val hostChanges = MutableStateFlow<Any?>("office")
  private val pool = TerminalPool(
    link, Notices(), CoroutineScope(SupervisorJob() + dispatcher), hiddenCapBytes = 1024, resets = hostChanges,
  )

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  /** Mac-ът отговаря на последния attach. */
  private fun TestScope.attached(contentId: String) {
    runCurrent()
    link.sent.filterIsInstance<AttachRequest>().lastOrNull { it.contentId == contentId }?.let { emit(Attached(it.id, contentId, 80, 24)) }
  }

  /** Екранът на таба със заредена страница; връща собственика му. */
  private fun TestScope.enter(contentId: String): Any {
    val owner = Any()
    pool.open(contentId, owner).onWebReady()
    attached(contentId)
    return owner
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

  private val png = KittyStream.png()

  private fun TestScope.output(contentId: String, text: String) = emit(Output(contentId, TerminalBytes.encodeText(text)))

  /** Командите към страницата оттук нататък. */
  private fun TestScope.commandsOf(session: TerminalSession): MutableList<TerminalCommand> {
    val out = mutableListOf<TerminalCommand>()
    backgroundScope.launch { session.commands.collect { out += it } }
    runCurrent()
    out.clear()
    return out
  }

  private fun shown(id: Long) = TerminalCommand.ShowImage(id, png, 24, 8)

  @Test
  fun `картинка за видимия таб стига до страницата, а от изхода остава само текстът`() = runTest(dispatcher) {
    enter("A")
    val commands = commandsOf(pool.sessions.single())
    output("A", "x" + KittyStream.transmit(5, png) + KittyStream.command("a=p,U=1,q=2,i=5,c=24,r=8,p=1"))
    assertEquals(listOf(shown(5), TerminalCommand.Write(TerminalBytes.encodeText("x"))), commands)
    output("A", KittyStream.command("a=d,d=I,i=5,q=2"))
    assertEquals(TerminalCommand.DropImage(5), commands.last())
  }

  @Test
  fun `картинка за скрит таб не пълни тавана му и се показва при връщане`() = runTest(dispatcher) {
    pool.leave("A", enter("A"))
    val commands = commandsOf(pool.sessions.single())
    // Таванът на скрития изход в теста е 1024 байта.
    val big = KittyStream.png(body = 3000)
    output("A", KittyStream.transmit(5, big) + "x")
    assertEquals(emptyList<TerminalCommand>(), commands)
    pool.open("A", Any())
    runCurrent()
    assertEquals(listOf(TerminalCommand.ShowImage(5, big, 24, 8), TerminalCommand.Write(TerminalBytes.encodeText("x"))), commands)
    assertEquals("без нов attach", 1, link.sent.count { it is AttachRequest })
  }

  /** Идва ли картинка 5 до новата страница при ново отваряне на таба. */
  private fun TestScope.comesBack(contentId: String): Boolean {
    val owner = Any()
    val session = pool.open(contentId, owner)
    val commands = commandsOf(session)
    session.onWebReady()
    runCurrent()
    pool.leave(contentId, owner)
    return shown(5) in commands
  }

  @Test
  fun `картинките преживяват нов attach, нова страница и пуснат от пула таб`() = runTest(dispatcher) {
    val owner = enter("A")
    output("A", KittyStream.transmit(5, png))
    link.hostSession.value = 2
    attached("A")
    val session = pool.sessions.single()
    val commands = commandsOf(session)
    session.onWebReady()
    runCurrent()
    assertEquals(shown(5), commands.first())
    pool.leave("A", owner)
    listOf("B", "C", "D", "E").forEach { pool.leave(it, enter(it)) }
    assertTrue("пуснат от LRU", session.released)
    assertTrue(comesBack("A"))
  }

  @Test
  fun `затворен таб, друг Mac и недостиг на памет махат картинките`() = runTest(dispatcher) {
    val clearings = mapOf<String, () -> Unit>(
      "затворен таб" to { pool.forget("A") },
      "друг Mac" to { hostChanges.value = "home" },
      "недостиг на памет при друг видим таб" to { pool.trimMemory() },
    )
    clearings.forEach { (name, clear) ->
      pool.leave("A", enter("A").also { output("A", KittyStream.transmit(5, png)) })
      clear()
      runCurrent()
      assertFalse(name, comesBack("A"))
    }
  }

  @Test
  fun `скрит таб с много пречертавания праща само картинките, които ги има`() = runTest(dispatcher) {
    val owner = enter("A")
    val commands = commandsOf(pool.sessions.single())
    output("A", KittyStream.transmit(1, png))
    pool.leave("A", owner)
    commands.clear()
    // Claude Code при всяко пречертаване трие старото id и праща ново.
    (1L..200L).forEach { output("A", KittyStream.command("a=d,d=I,i=$it") + KittyStream.transmit(it + 1, png)) }
    pool.open("A", Any())
    runCurrent()
    assertEquals(listOf(shown(201), TerminalCommand.DropImage(1)), commands)
  }

  @Test
  fun `изтрита при скрит таб картинка си отива от страницата и когато връщането иска нов attach`() = runTest(dispatcher) {
    val owner = enter("A")
    val commands = commandsOf(pool.sessions.single())
    output("A", KittyStream.transmit(1, png))
    pool.leave("A", owner)
    output("A", KittyStream.command("a=d,d=I,i=1") + KittyStream.transmit(2, png))
    pool.backgrounded()
    commands.clear()
    pool.open("A", Any())
    attached("A")
    assertEquals(listOf(shown(2), TerminalCommand.Init(80, 24), TerminalCommand.DropImage(1)), commands)
  }

  @Test
  fun `друго място на същата картинка не праща данните ѝ пак`() = runTest(dispatcher) {
    enter("A")
    val commands = commandsOf(pool.sessions.single())
    output("A", KittyStream.transmit(5, png))
    output("A", KittyStream.command("a=p,U=1,q=2,i=5,c=10,r=4,p=1"))
    output("A", KittyStream.transmit(5, png, "a=T,U=1,q=2,f=100,i=5,c=10,r=4"))
    output("A", KittyStream.transmit(5, KittyStream.png(width = 99), "a=T,U=1,q=2,f=100,i=5,c=10,r=4"))
    assertEquals(
      listOf(shown(5), TerminalCommand.PlaceImage(5, 10, 4), TerminalCommand.ShowImage(5, KittyStream.png(width = 99), 10, 4)),
      commands,
    )
  }

  @Test
  fun `при пречертаване новата картинка е преди клетките си, а старата си отива след тях`() = runTest(dispatcher) {
    enter("A")
    output("A", KittyStream.transmit(5, png))
    val commands = commandsOf(pool.sessions.single())
    output("A", KittyStream.command("a=d,d=I,i=5") + KittyStream.transmit(6, png) + "клетки")
    assertEquals(listOf(shown(6), TerminalCommand.Write(TerminalBytes.encodeText("клетки")), TerminalCommand.DropImage(5)), commands)
  }

  @Test
  fun `над тавана на таба страницата губи същата картинка като кеша`() = runTest(dispatcher) {
    enter("A")
    val commands = commandsOf(pool.sessions.single())
    (1L..TerminalImages.PER_TERMINAL).forEach { output("A", KittyStream.transmit(it, png)) }
    commands.clear()
    output("A", KittyStream.transmit(100, png))
    assertEquals(listOf(shown(100), TerminalCommand.DropImage(1)), commands)
  }

  @Test
  fun `при „Пауза“ картинките чакат с изхода, за да не изчезнат от маркирания екран`() = runTest(dispatcher) {
    enter("A")
    val session = pool.sessions.single()
    output("A", KittyStream.transmit(5, png))
    val commands = commandsOf(session)
    session.onSelection(TerminalSelection.of(Cell(0, 0), Cell(1, 0), 80, 24))
    output("A", KittyStream.command("a=d,d=I,i=5") + KittyStream.transmit(6, png) + "x")
    assertEquals(emptyList<TerminalCommand>(), commands)
    session.copySelection()
    runCurrent()
    assertEquals(
      listOf(TerminalCommand.CopySelection, shown(6), TerminalCommand.Write(TerminalBytes.encodeText("x")), TerminalCommand.DropImage(5)),
      commands,
    )
  }

  @Test
  fun `таб, затворен на Mac-а след като пулът го е пуснал, не оставя картинки`() = runTest(dispatcher) {
    val images = TerminalImages()
    val small = TerminalPool(link, Notices(), CoroutineScope(SupervisorJob() + dispatcher), limit = 1, images = images)
    listOf("A", "B").forEach { images.accept(it, KittyEvent.Image(1, png, 24, 8)) }
    small.open("B", Any())
    runCurrent()
    repeat(2) { emit(listWith("B")) }
    assertEquals(setOf("B"), images.contentIds())
  }

  @Test
  fun `половин команда от стария поток не поглъща екрана на новия attach`() = runTest(dispatcher) {
    enter("A")
    val commands = commandsOf(pool.sessions.single())
    output("A", "\u001b_Ga=T,U=1,f=100,i=5,m=1;iVBOR")
    link.hostSession.value = 2
    attached("A")
    // Само ASCII: друг знак и сам прекъсва командата.
    output("A", "screen")
    assertEquals(TerminalCommand.Write(TerminalBytes.encodeText("screen")), commands.last())
  }
}
