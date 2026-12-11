package com.idachev.supacoderemote.ui.hosts

import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.HostInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostLabelsTest {

  @Test
  fun `името на Mac-а е от списъка, а при стар relay — от hello`() {
    assertEquals("Mac без име", HostLabels.displayName(null))
    assertEquals("Mac без име", HostLabels.displayName("  "))
    assertEquals("Office Mac", HostLabels.displayName("Office Mac"))

    val hosts = listOf(HostInfo("office", "Office Mac (нов)", true), HostInfo("default"))
    assertEquals("Office Mac (нов)", HostLabels.boundName(hosts, "office", "Office Mac"))
    assertEquals("Mac без име", HostLabels.boundName(hosts, "default", null))
    assertEquals("Mac mini", HostLabels.boundName(emptyList(), "office", "Mac mini"))
    assertNull(HostLabels.boundName(emptyList(), null, null))
  }

  @Test
  fun `статусът е с версията на Supacode, ако я знаем, а банерът казва кой Mac е извън линия`() {
    assertEquals("на линия · Supacode 0.11.5 (154)", HostLabels.status(true, "Supacode 0.11.5 (154)"))
    assertEquals("на линия", HostLabels.status(true, null))
    assertEquals("извън линия", HostLabels.status(false, " "))
    assertEquals("извън линия", HostLabels.status(false))
    assertEquals("на линия", HostLabels.status(true))
    assertEquals("Office Mac е извън линия", HostLabels.offlineBanner("Office Mac"))
  }

  @Test
  fun `resize_failed казва, че размерът не се смени, а друга грешка е със съобщението на host-а`() {
    val error = ErrorReply(null, "terminal not ready", code = ErrorReply.RESIZE_FAILED, contentId = "c1")
    assertEquals("Размерът не се смени: terminal not ready (Supacode 0.11.5 (154))", HostLabels.error(error, "Supacode 0.11.5 (154)"))
    assertEquals("Размерът не се смени: terminal not ready", HostLabels.error(error, null))
    assertEquals("Размерът не се смени: Mac-ът не каза защо", HostLabels.error(error.copy(message = ""), null))
    assertEquals("nope", HostLabels.error(ErrorReply(7, "nope", code = "brand_new"), "Supacode 1"))
    assertEquals("boom", HostLabels.error(ErrorReply(4, "boom"), null))
    assertEquals("Грешка от host-а", HostLabels.error(ErrorReply(4, " "), null))
  }
}
