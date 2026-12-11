package com.idachev.supacoderemote.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalBytesTest {

  @Test
  fun `base64 е стандартният с padding, а байтовете минават цели през него`() {
    assertEquals("0JA=", TerminalBytes.encodeText("А")) // кирилско А = D0 90
    assertEquals("DQ==", TerminalBytes.encodeText("\r"))
    assertEquals("8J+Riw==", TerminalBytes.encodeText("👋"))

    val text = "Здравей, свят! Тест с ъ, ю, я и 👋🏽 и 🇧🇬\r"
    assertEquals(text, TerminalBytes.decode(TerminalBytes.encodeText(text)).toString(Charsets.UTF_8))
    val notUtf8 = byteArrayOf(0x1b, 0x5b, 0x41, 0xff.toByte(), 0x00, 0x80.toByte())
    assertArrayEquals(notUtf8, TerminalBytes.decode(TerminalBytes.encode(notUtf8)))
  }

  @Test
  fun `control кодовете на лепкавия Ctrl и на бутоните`() {
    mapOf(
      'c' to "\u0003", 'C' to "\u0003", 'a' to "\u0001", 'z' to "\u001a",
      '[' to "\u001b", '_' to "\u001f", ' ' to "\u0000", '?' to "\u007f",
    ).forEach { (letter, code) -> assertEquals("Ctrl+$letter", code, TerminalKeys.control(letter)) }
    assertNull(TerminalKeys.control('1'))
    assertNull(TerminalKeys.control('я'))

    listOf(
      Triple('l', TerminalKeys.CTRL_L, "\u000c"),
      Triple('x', TerminalKeys.CTRL_X, "\u0018"),
      Triple('k', TerminalKeys.CTRL_K, "\u000b"),
      Triple('u', TerminalKeys.CTRL_U, "\u0015"),
      Triple('w', TerminalKeys.CTRL_W, "\u0017"),
      Triple('p', TerminalKeys.CTRL_P, "\u0010"),
      Triple('n', TerminalKeys.CTRL_N, "\u000e"),
      Triple('r', TerminalKeys.CTRL_R, "\u0012"),
    ).forEach { (letter, button, code) ->
      assertEquals("бутонът ^$letter", code, button)
      assertEquals("Ctrl+$letter", code, TerminalKeys.control(letter))
    }
  }
}
