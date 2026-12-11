package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.settings.TextSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalGridMemoryTest {

  @Test
  fun `последната добра мярка важи само за размера на текста, при който е мерена`() {
    val memory = TerminalGridMemory()
    assertNull("без мярка", memory.gridFor(TextSize.FIT))
    memory.remember(TextSize.FIT, 120, 60)
    memory.remember(TextSize.FIT, 120, 113)
    // Празна мярка не трие добрата.
    memory.remember(TextSize.FIT, 0, 113)
    memory.remember(TextSize.FIT, 120, 0)
    assertEquals(GridSize(120, 113), memory.gridFor(TextSize.FIT))

    assertNull("друг размер на текста", memory.gridFor(12))
    memory.remember(12, 48, 40)
    assertEquals(GridSize(48, 40), memory.gridFor(12))
    assertNull(memory.gridFor(TextSize.FIT))
  }
}
