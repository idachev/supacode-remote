package com.idachev.supacoderemote.testing

import mockwebserver3.MockResponse
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.atomic.AtomicInteger

/** WebSocket-ите откъм сървъра (relay-ят или Mac-ът). */
class FakeSockets {

  private val open = AtomicInteger(0)

  /** Отговор на клиента, който става WebSocket. */
  fun upgrade(opened: (WebSocket) -> Unit, received: (WebSocket, String) -> Unit): MockResponse =
    MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) {
        open.incrementAndGet()
        opened(webSocket)
      }

      override fun onMessage(webSocket: WebSocket, text: String) = received(webSocket, text)

      override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
      }

      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        open.decrementAndGet()
      }

      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        open.decrementAndGet()
      }
    }).build()

  /** MockWebServer чака отворените WebSocket-и да се затворят, иначе `close()` пада. */
  fun awaitClosed() {
    val deadline = System.currentTimeMillis() + 5_000
    while (open.get() > 0 && System.currentTimeMillis() < deadline) Thread.yield()
  }
}
