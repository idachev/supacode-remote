package com.idachev.supacoderemote.sessions

import com.idachev.supacoderemote.protocol.WatchRequest
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ListWatchTest {

  private val link = FakeHostLink(caps = setOf("watch", "attach.keep"))
  private val foreground = MutableStateFlow(true)
  private var refreshes = 0

  private fun TestScope.listWatch(): ListWatch =
    ListWatch(link, foreground, refresh = { refreshes++ }, scope = backgroundScope).also { runCurrent() }

  private fun watches(): List<Boolean> = link.sent.filterIsInstance<WatchRequest>().map { it.on }

  @Test
  fun `с watch в caps праща watch и един list, а във фон — watch off`() = runTest {
    val watch = listWatch()
    assertEquals(listOf(WatchRequest(1, true)), link.sent)
    assertEquals(1, refreshes)
    assertTrue(watch.watching.value)
    // Нов caps със същото (напр. повторен hello) не праща втори watch.
    link.hostCaps.value = setOf("watch")
    runCurrent()
    assertEquals(listOf(true), watches())
    assertEquals(1, refreshes)

    foreground.value = false
    runCurrent()
    assertEquals(listOf(true, false), watches())
    assertFalse(watch.watching.value)
    // Обратно пред очите: watch наново и един list.
    foreground.value = true
    runCurrent()
    assertEquals(listOf(true, false, true), watches())
    assertEquals(2, refreshes)
    assertTrue(watch.watching.value)
  }

  @Test
  fun `watch тръгва чак когато е в caps`() = runTest {
    link.hostCaps.value = setOf("attach.keep")
    val watch = listWatch()
    // И стар Mac без caps, и още неизвестни caps.
    for (caps in listOf(setOf("attach.keep"), null)) {
      link.hostCaps.value = caps
      runCurrent()
      assertTrue("$caps", link.sent.isEmpty())
      assertEquals(0, refreshes)
      assertFalse(watch.watching.value)
    }
    link.hostCaps.value = setOf("watch")
    runCurrent()
    assertEquals(listOf(true), watches())
    assertEquals(1, refreshes)
    assertTrue(watch.watching.value)
  }

  @Test
  fun `нова сесия праща watch наново`() = runTest {
    val watch = listWatch()
    link.hostSession.value = null
    runCurrent()
    // Без сесия Mac-ът е забравил watch-а: нищо не тръгва, а watching пада.
    assertEquals(listOf(true), watches())
    assertFalse(watch.watching.value)
    link.hostSession.value = 2
    runCurrent()
    assertEquals(listOf(true, true), watches())
    assertEquals(2, refreshes)
    assertTrue(watch.watching.value)
    // Смяна на пътя е нова сесия без null между тях — пак watch.
    link.hostSession.value = 3
    runCurrent()
    assertEquals(listOf(true, true, true), watches())
  }

  /**
   * RelayClient сменя caps преди сесията: при смяна на пътя за миг се вижда старата сесия с
   * още неизвестни caps на новия сокет. Watch-ът на стария сокет го спира RelayClient; тук
   * `on:false` би отишъл по новия сокет, където watch няма.
   */
  @Test
  fun `неизвестни caps не пращат watch off`() = runTest {
    val watch = listWatch()
    link.hostCaps.value = null
    runCurrent()
    assertEquals(listOf(true), watches())
    assertFalse(watch.watching.value)
    link.hostSession.value = 2
    link.hostCaps.value = setOf("watch")
    runCurrent()
    assertEquals(listOf(true, true), watches())
    assertTrue(watch.watching.value)
  }
}
