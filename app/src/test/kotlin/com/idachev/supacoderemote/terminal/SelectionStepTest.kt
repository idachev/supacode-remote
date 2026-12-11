package com.idachev.supacoderemote.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionStepTest {

  @Test
  fun `крачката е един знак, а при по-дълго задържане — десет`() {
    (0 until SelectionStep.FAST_AFTER).forEach { assertEquals(1, SelectionStep.of(it)) }
    assertEquals(10, SelectionStep.of(SelectionStep.FAST_AFTER))
    assertEquals(10, SelectionStep.of(SelectionStep.FAST_AFTER + 20))
  }
}
