package com.idachev.supacoderemote.relay

import com.idachev.supacoderemote.protocol.HostInfo
import com.idachev.supacoderemote.protocol.RelayStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class HostChoiceTest {

  private val office = HostInfo("office", "Office Mac", online = true)
  private val home = HostInfo("home", "Home Mac", online = true)
  private val mini = HostInfo("mini", "Mac mini", online = false)

  private fun status(vararg hosts: HostInfo, host: String? = null) =
    RelayStatus(hostOnline = hosts.any { it.id == host && it.online }, host = host, hosts = hosts.toList())

  private fun assertChoice(decision: HostChoice.Decision, selected: String?, vararg statuses: RelayStatus) =
    statuses.forEach { assertEquals("$selected, $it", decision, HostChoice.decide(selected, it)) }

  @Test
  fun `без записан Mac — избира единствения онлайн, иначе пита, а при стар relay нищо`() {
    assertChoice(HostChoice.Decision.Select("office"), null, status(office), status(office, mini))
    assertChoice(HostChoice.Decision.AskUser, null, status(office, home), status(mini), status())
    assertChoice(HostChoice.Decision.None, null, RelayStatus(true))
  }

  @Test
  fun `записан Mac — нищо, дори да е извън линия, а пита само ако липсва в списъка`() {
    assertChoice(HostChoice.Decision.None, "mini", status(office, home, mini, host = "mini"))
    assertChoice(HostChoice.Decision.None, "default", status(HostInfo("default", online = true), host = "default"))
    assertChoice(HostChoice.Decision.None, "office", RelayStatus(true))
    assertChoice(HostChoice.Decision.AskUser, "gone", status(office, host = "gone"))
  }
}
