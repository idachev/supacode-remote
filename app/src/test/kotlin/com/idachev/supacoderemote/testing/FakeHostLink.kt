package com.idachev.supacoderemote.testing

import com.idachev.supacoderemote.protocol.ClientMessage
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.relay.HostLink
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** Връзката към Mac-а без WebSocket: пази изпратеното, а отговорите и сесията ги дава тестът. */
open class FakeHostLink(session: Int? = 1, caps: Set<String>? = null) : HostLink {
  override val messages = MutableSharedFlow<ServerMessage>(extraBufferCapacity = 64)
  override val hostSession = MutableStateFlow(session)
  override val hostCaps = MutableStateFlow(caps)
  val sent = mutableListOf<ClientMessage>()

  /** `false` — връзката не е горе и нищо не тръгва. */
  var up = true
  private var id = 0

  override fun send(message: ClientMessage): Boolean {
    if (up) sent += message
    return up
  }

  override fun nextId(): Int = ++id
}
