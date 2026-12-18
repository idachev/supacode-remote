package com.idachev.supacoderemote.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalImagesTest {

  private fun image(id: Long, size: Int = 10) = KittyEvent.Image(id, "x".repeat(size), cols = 24, rows = 8)

  private fun TerminalImages.ids(contentId: String) = of(contentId).keys.toList()

  private fun TerminalImages.shown(contentId: String) = of(contentId).mapValues { it.value.image }

  @Test
  fun `над тавана излизат най-старите, а по таб са до определен брой`() {
    val images = TerminalImages(capBytes = 35, perTerminal = 2)
    listOf(1L, 2L, 3L).forEach { images.accept("A", image(it)) }
    assertEquals(listOf(2L, 3L), images.ids("A"))
    images.accept("B", image(1))
    images.accept("B", image(2))
    assertEquals("общият таван", listOf(3L), images.ids("A"))
    // Пратена наново е най-новата.
    images.accept("B", image(1))
    images.accept("B", image(9))
    assertEquals(listOf(1L, 9L), images.ids("B"))
    images.accept("C", image(1, size = 100))
    assertEquals("по-голяма от тавана остава сама", listOf(1L), images.ids("C"))
    assertEquals(emptyList<Long>(), images.ids("B"))
  }

  @Test
  fun `пратените от телефона са по таб, в общ таван, и си отиват с таба`() {
    val images = TerminalImages(sentCapBytes = 25)
    val (first, second, third) = List(3) { i -> ByteArray(10) { i.toByte() } }
    images.addSent("A", first)
    images.addSent("B", second)
    images.addSent("A", first.copyOf())
    assertEquals("същата е веднъж", 1, images.sentTo("A").size)
    images.addSent("A", third)
    assertEquals("най-старата излиза", emptyList<ByteArray>(), images.sentTo("B"))
    assertEquals(setOf("A"), images.contentIds())
    images.retainOnly(setOf("A"))
    assertEquals(2, images.sentTo("A").size)
    images.forget("A")
    assertEquals(emptyList<ByteArray>(), images.sentTo("A"))
    images.addSent("A", ByteArray(100))
    assertEquals("по-голяма от тавана остава сама", 1, images.sentTo("A").size)
    images.clear()
    assertEquals(emptySet<String>(), images.contentIds())
  }

  @Test
  fun `място и изтриване важат за своята картинка и своя таб`() {
    val images = TerminalImages()
    images.accept("A", image(1))
    images.accept("B", image(1))
    images.accept("A", KittyEvent.Placement(1, 10, 4))
    images.accept("A", KittyEvent.Placement(7, 10, 4))
    assertEquals("без данни място няма", mapOf(1L to image(1).copy(cols = 10, rows = 4)), images.shown("A"))
    images.accept("A", KittyEvent.Delete(1))
    assertEquals(emptyMap<Long, KittyEvent.Image>(), images.shown("A"))
    assertEquals(mapOf(1L to image(1)), images.shown("B"))
  }
}
