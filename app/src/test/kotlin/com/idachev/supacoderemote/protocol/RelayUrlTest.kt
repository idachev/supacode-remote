package com.idachev.supacoderemote.protocol

import com.idachev.supacoderemote.settings.RelaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RelayUrlTest {

  @Test
  fun `адресът на relay-а става wss или ws към client, а без схема или host е грешка`() = listOf(
    "https://relay.example.com" to "wss://relay.example.com/client",
    "http://10.0.2.2:8787" to "ws://10.0.2.2:8787/client",
    "ws://10.0.2.2:8787/" to "ws://10.0.2.2:8787/client",
    "  WSS://h  " to "wss://h/client",
    // client в края не се удвоява.
    "https://h/client" to "wss://h/client",
    "https://h/sub/" to "wss://h/sub/client",
    "" to null,
    "relay.example.com" to null,
    "ftp://h" to null,
    "https://" to null,
  ).forEach { (base, url) -> assertEquals("'$base'", url, RelayUrl.clientUrl(base)) }

  @Test
  fun `избраният Mac отива кодиран в host, а без избор query няма`() {
    assertEquals("wss://relay.example.com/client?host=3f9a0c1d2e4b5a69", RelayUrl.clientUrl("https://relay.example.com", "3f9a0c1d2e4b5a69"))
    assertEquals("ws://10.0.2.2:8787/client?host=default", RelayUrl.clientUrl("http://10.0.2.2:8787/client", "default"))
    assertEquals("wss://h/client?host=a%26b%3Dc%20%D0%B4", RelayUrl.clientUrl("https://h", "a&b=c д"))
    assertEquals("wss://h/client", RelayUrl.clientUrl("https://h", null))
  }

  @Test
  fun `ключът за връзка е адрес, по подразбиране https, и ключ след последната наклонена черта`() {
    listOf(
      "  relay.example.com/abcde-fghij-klmno-pqrst-uvwxy-z2345\n" to
        RelaySettings("https://relay.example.com", "abcde-fghij-klmno-pqrst-uvwxy-z2345"),
      "http://10.0.2.2:8787/test-key" to RelaySettings("http://10.0.2.2:8787", "test-key"),
      "relay.example.com/sub/k" to RelaySettings("https://relay.example.com/sub", "k"),
    ).forEach { (text, settings) -> assertEquals(text, settings, ConnectionKey.parse(text)) }
    listOf("", "relay.example.com", "relay.example.com/", "/abc", "https:///abc", "https://abc", "ftp://h/k", " / ")
      .forEach { assertNull("трябва да е грешка: '$it'", ConnectionKey.parse(it)) }
    assertEquals("http://10.0.2.2:8787", ConnectionKey.relayLabel("http://10.0.2.2:8787"))
  }

  @Test
  fun `записани адрес и ключ стават ключ за връзка и обратно`() {
    val old = RelaySettings("https://relay.example.com/", "abcde-fghij")
    assertEquals("relay.example.com/abcde-fghij", ConnectionKey.format(old))
    assertEquals(RelaySettings("https://relay.example.com", "abcde-fghij"), ConnectionKey.parse(ConnectionKey.format(old)))
    val local = RelaySettings("http://10.0.2.2:8787", "test-key")
    assertEquals("http://10.0.2.2:8787/test-key", ConnectionKey.format(local))
    assertEquals(local, ConnectionKey.parse(ConnectionKey.format(local)))
  }
}
