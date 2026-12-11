package com.idachev.supacoderemote.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalLinksTest {

  @Test
  fun `http и https адрес в реда се намира с точните краища`() {
    val text = "виж https://relay.example.com/a?b=1#c и http://10.0.2.2:8787/x"
    assertEquals(
      listOf(
        TerminalLink(4, 37, "https://relay.example.com/a?b=1#c"),
        TerminalLink(40, 62, "http://10.0.2.2:8787/x"),
      ),
      TerminalLinks.find(text),
    )
  }

  @Test
  fun `пунктуация, скоби, кавички и рамка около адреса не влизат в него, а друга схема не е линк`() = listOf(
    "Отвори https://relay.example.com/docs." to "https://relay.example.com/docs",
    "адрес: https://relay.example.com/a, после" to "https://relay.example.com/a",
    "готово?! https://relay.example.com/x?!" to "https://relay.example.com/x",
    "(виж https://relay.example.com/a)" to "https://relay.example.com/a",
    "\"https://relay.example.com/a\"" to "https://relay.example.com/a",
    "<https://relay.example.com/a>" to "https://relay.example.com/a",
    "[https://relay.example.com/a]" to "https://relay.example.com/a",
    "https://relay.example.com/wiki/A_(b)" to "https://relay.example.com/wiki/A_(b)",
    "│ https://relay.example.com/a │" to "https://relay.example.com/a",
    "адрес:https://relay.example.com/път" to "https://relay.example.com/път",
    // Неразделящ интервал.
    "https://relay.example.com/a\u00a0след" to "https://relay.example.com/a",
    "HTTPS://Relay.Example.com/A" to "HTTPS://Relay.Example.com/A",
    "https:// и http:///x" to null,
    "ftp://relay.example.com file:///etc/hosts javascript:alert(1)" to null,
    "" to null,
  ).forEach { (text, url) -> assertEquals(text, listOfNotNull(url), TerminalLinks.find(text).map { it.url }) }

  @Test
  fun `urlAt дава адреса само за знак в него`() {
    val text = "виж https://relay.example.com/a. край"
    assertNull(TerminalLinks.urlAt(text, 3))
    assertEquals("https://relay.example.com/a", TerminalLinks.urlAt(text, 4))
    assertEquals("https://relay.example.com/a", TerminalLinks.urlAt(text, 30))
    // Точката след адреса вече не е от него.
    assertNull(TerminalLinks.urlAt(text, 31))
    assertNull(TerminalLinks.urlAt(text, -1))
    assertNull(TerminalLinks.urlAt(text, 100))
  }

  @Test
  fun `isWebUrl пуска само http и https с host`() {
    assertTrue(TerminalLinks.isWebUrl("https://relay.example.com"))
    assertTrue(TerminalLinks.isWebUrl("http://10.0.2.2:8787/test"))
    assertFalse(TerminalLinks.isWebUrl("javascript:alert(1)"))
    assertFalse(TerminalLinks.isWebUrl("file:///etc/hosts"))
    assertFalse(TerminalLinks.isWebUrl("https://"))
    assertFalse(TerminalLinks.isWebUrl(" https://relay.example.com"))
    // Само userinfo или само порт не е host (F5).
    assertFalse(TerminalLinks.isWebUrl("http://user@/path"))
    assertFalse(TerminalLinks.isWebUrl("http://a@b@/x"))
    assertFalse(TerminalLinks.isWebUrl("http://:8080/x"))
    assertTrue(TerminalLinks.isWebUrl("https://user@relay.example.com:8443/x"))
  }
}
