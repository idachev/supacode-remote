package com.idachev.supacoderemote.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSizeTest {
  @Test
  fun `размерът е от 7 до 16 px, а по подразбиране и при непознат — по ширина`() {
    assertEquals(0, TextSize.FIT)
    for (px in 7..16) assertEquals(px, TextSize.sanitize(px))
    for (px in listOf(TextSize.FIT, 6, 17, -3)) assertEquals("$px", TextSize.FIT, TextSize.sanitize(px))
    assertEquals("12 px", TextSize.label(12))
    assertEquals("По ширина", TextSize.label(TextSize.FIT))
    assertEquals("По ширина", TextSize.label(40))
  }
}
