package com.idachev.supacoderemote.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionStepTest {

  @Test
  fun `натискането и първите повторения местят с един знак`() {
    (0 until SelectionStep.FAST_AFTER).forEach { assertEquals(1, SelectionStep.of(it)) }
  }

  @Test
  fun `при по-дълго задържане крачката е десет знака`() {
    assertEquals(10, SelectionStep.of(SelectionStep.FAST_AFTER))
    assertEquals(10, SelectionStep.of(SelectionStep.FAST_AFTER + 20))
  }
}
