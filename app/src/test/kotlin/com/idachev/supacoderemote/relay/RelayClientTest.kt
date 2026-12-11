package com.idachev.supacoderemote.relay

import com.idachev.supacoderemote.protocol.AttachRequest
import com.idachev.supacoderemote.protocol.HostInfo
import com.idachev.supacoderemote.settings.HostSelection
import com.idachev.supacoderemote.settings.MemoryHostSelection
import com.idachev.supacoderemote.settings.RelaySettings
import com.idachev.supacoderemote.testing.FakeSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Истински WebSocket срещу MockWebServer: 401, Authorization, hello, ping, host, който пада. */
class RelayClientTest {

  private val server = MockWebServer()
  private val sockets = FakeSockets()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val fromClient = LinkedBlockingQueue<String>()
  @Volatile private var serverSocket: WebSocket? = null
  private val clients = mutableListOf<RelayClient>()

  private val timing = RelayClient.Timing(pingIntervalMs = 200, silenceLimitMs = 10_000, firstRetryMs = 50, maxRetryMs = 200)

  @Before
  fun setUp() = server.start()

  @After
  fun tearDown() {
    clients.forEach { it.setForeground(false) }
    sockets.awaitClosed()
    scope.cancel()
    server.close()
  }

  private fun settings(key: String) = RelaySettings("http://${server.hostName}:${server.port}", key)

  /** Клиент на преден план, който вече се свързва. */
  private fun connect(selection: HostSelection = MemoryHostSelection(), key: String = "k"): RelayClient =
    RelayClient(OkHttpClient(), scope, timing, selection).also {
      clients += it
      it.configure(settings(key))
      it.setForeground(true)
    }

  private val helloRequest = """{"t":"hello","v":1}"""
  private val online = """{"t":"relay","hostOnline":true}"""

  /** Relay, който при отваряне праща [statuses] едно след друго. */
  private fun enqueueHost(vararg statuses: String = arrayOf(online), hello: String = """{"t":"hello","v":1,"host":"Test Mac"}""") =
    server.enqueue(
      sockets.upgrade(
        opened = { socket ->
          serverSocket = socket
          statuses.forEach { socket.send(it) }
        },
        received = { socket, text ->
          fromClient.put(text)
          if (text == "ping") socket.send("pong")
          if (text.contains("\"hello\"")) socket.send(hello)
        },
      ),
    )

  private fun next(): String = fromClient.poll(5, TimeUnit.SECONDS) ?: error("нищо от клиента")

  private fun nextNotPing(): String {
    var line = next()
    while (line == "ping") line = next()
    return line
  }

  private fun takeRequest() = server.takeRequest(5, TimeUnit.SECONDS)!!

  private suspend fun <T> StateFlow<T>.await(expected: T) = awaitThat { it == expected }

  private suspend fun <T> StateFlow<T>.awaitThat(predicate: (T) -> Boolean) {
    withTimeout(5_000) { first(predicate) }
  }

  @Test
  fun `401 спира опитите и казва „грешен ключ“`() = runBlocking<Unit> {
    server.enqueue(MockResponse.Builder().code(401).build())
    connect(key = "bad").state.await(ConnectionState.Unauthorized)
    assertEquals(1, server.requestCount)
  }

  @Test
  fun `ключът е в Authorization, hello тръгва при всяко връщане на host-а, после ping`() = runBlocking<Unit> {
    enqueueHost()
    val relay = connect(key = "abcde-fghij")
    val request = takeRequest()
    assertEquals("/client", request.url.encodedPath)
    assertEquals("Bearer abcde-fghij", request.headers["Authorization"])
    assertEquals(helloRequest, next())
    relay.hostName.await("Test Mac")
    assertNull("стар host — без версия", relay.hostApp.value)
    assertEquals(1, relay.hostSession.value)
    assertEquals("ping", next())

    // Mac-ът пада и се връща при жив WebSocket.
    serverSocket!!.send("""{"t":"relay","hostOnline":false}""")
    relay.hostSession.await(null)
    assertEquals(ConnectionState.Connected, relay.state.value)
    serverSocket!!.send(online)
    relay.hostSession.await(2)
    assertEquals(helloRequest, nextNotPing())
  }

  @Test
  fun `с keepAlive връзката остава във фон и е същата`() = runBlocking<Unit> {
    enqueueHost()
    val relay = connect()
    relay.hostSession.await(1)
    relay.setKeepAlive(true)
    relay.setForeground(false)
    assertEquals(ConnectionState.Connected, relay.state.value)
    assertEquals(1, relay.hostSession.value)
    relay.setForeground(true)
    relay.setKeepAlive(false)
    assertEquals(1, server.requestCount)
    assertEquals(1, relay.hostSession.value)
    relay.setForeground(false)
    relay.state.await(ConnectionState.Idle)
  }

  @Test
  fun `паднала връзка се отваря пак, а във фон се затваря`() = runBlocking<Unit> {
    repeat(2) { enqueueHost() }
    val relay = connect()
    relay.hostSession.await(1)
    serverSocket!!.close(1001, "going away")
    relay.hostSession.await(2)
    assertEquals(2, server.requestCount)

    relay.setForeground(false)
    relay.state.await(ConnectionState.Idle)
    relay.hostSession.await(null)
  }

  @Test
  fun `hello на свързания Mac носи версията на Supacode`() = runBlocking<Unit> {
    enqueueHost(hello = """{"t":"hello","v":1,"host":"Test Mac","app":"Supacode 0.11.5 (154)"}""")
    connect().hostApp.await("Supacode 0.11.5 (154)")
  }

  // ---- Няколко Mac-а ----

  private val officeOn = """{"id":"office","name":"Office Mac","online":true}"""
  private val homeOn = """{"id":"home","name":"Home Mac","online":true}"""
  private val homeOff = """{"id":"home","name":"Home Mac","online":false}"""

  private fun relay(online: Boolean, host: String?, vararg hosts: String): String {
    val bound = host?.let { ""","host":"$it"""" }.orEmpty()
    return """{"t":"relay","hostOnline":$online$bound,"hosts":[${hosts.joinToString(",")}]}"""
  }

  @Test
  fun `записаният Mac отива в host, а нов списък на Mac-овете не праща втори hello`() = runBlocking<Unit> {
    enqueueHost(relay(true, "office", officeOn), relay(true, "office", officeOn, homeOn))
    val selection = MemoryHostSelection("office")
    val relay = connect(selection)
    assertEquals("host=office", takeRequest().url.encodedQuery)
    assertEquals(helloRequest, next())
    relay.hosts.awaitThat { it.size == 2 }
    assertEquals("ping", next())
    assertEquals(1, relay.hostSession.value)
    assertEquals(HostInfo("office", "Office Mac", true), relay.hosts.value[0])
    assertEquals("office", relay.boundHostId.value)
    assertTrue(relay.multiHost.value)
    assertEquals(0, relay.hostPickRequests.value)
    assertEquals("office", selection.selectedHostId.value)
  }

  @Test
  fun `без записан и с един онлайн Mac — избира го и се връзва към него`() = runBlocking<Unit> {
    enqueueHost(relay(false, null, officeOn, """{"id":"mini","online":false}"""))
    enqueueHost(relay(true, "office", officeOn))
    val selection = MemoryHostSelection()
    val relay = connect(selection)
    assertNull(takeRequest().url.encodedQuery)
    assertEquals("host=office", takeRequest().url.encodedQuery)
    assertEquals("office", selection.selectedHostId.value)
    assertEquals("office", relay.boundHostId.value)
    // Несвързаната връзка не праща нищо: hello е първото и идва по новата.
    assertEquals(helloRequest, next())
    relay.hostSession.awaitThat { it != null }
  }

  @Test
  fun `без записан и с два онлайн — пита веднъж, а щом остане един, избира него`() = runBlocking<Unit> {
    val both = relay(false, null, officeOn, homeOn)
    enqueueHost(both, both)
    enqueueHost(relay(true, "office", officeOn))
    val selection = MemoryHostSelection()
    val relay = connect(selection)
    relay.hostPickRequests.await(1)
    relay.hosts.awaitThat { it.size == 2 }
    Thread.sleep(300)
    assertEquals(1, relay.hostPickRequests.value)
    assertTrue(relay.hostPickPending.value)
    assertNull(selection.selectedHostId.value)
    assertEquals(1, server.requestCount)
    assertNull(relay.hostSession.value)
    // Без свързан Mac към relay-а не тръгва нищо освен ping.
    assertEquals("ping", next())

    serverSocket!!.send(relay(false, null, officeOn, homeOff))
    relay.hostSession.awaitThat { it != null }
    assertEquals("office", selection.selectedHostId.value)
    assertFalse("изборът вече не чака", relay.hostPickPending.value)
  }

  @Test
  fun `записан Mac, който липсва в списъка, остава избран, а „Mac-ове“ се отваря веднъж за ключ`() = runBlocking<Unit> {
    val status = relay(false, "gone", officeOn)
    enqueueHost(status, status)
    enqueueHost(status)
    val selection = MemoryHostSelection("gone")
    val relay = connect(selection)
    relay.hostPickRequests.await(1)
    Thread.sleep(300)
    assertEquals(1, relay.hostPickRequests.value)
    assertEquals("gone", selection.selectedHostId.value)
    assertEquals("gone", relay.boundHostId.value)
    assertFalse(relay.hostOnline.value)
    assertEquals(1, server.requestCount)

    relay.configure(settings("k2"))
    relay.hostPickRequests.await(2)
  }

  @Test
  fun `selectHost записва и почва нова сесия с новия Mac, а detach на стария не тръгва към него`() = runBlocking<Unit> {
    enqueueHost(relay(true, "office", officeOn, homeOn))
    // Новата връзка е отворена, но relay-ят още не е казал hostOnline:true.
    enqueueHost(relay(false, "home", officeOn, homeOff))
    val selection = MemoryHostSelection("office")
    val relay = connect(selection)
    assertEquals("host=office", takeRequest().url.encodedQuery)
    assertEquals(helloRequest, next())
    relay.hostSession.await(1)
    assertTrue(relay.send(AttachRequest(7, "c-office")))
    assertEquals("""{"t":"attach","id":7,"contentId":"c-office","scrollback":500}""", nextNotPing())

    relay.selectHost("home")
    assertEquals("home", selection.selectedHostId.value)
    assertEquals("home", relay.boundHostId.value)
    assertEquals("host=home", takeRequest().url.encodedQuery)
    relay.hosts.awaitThat { list -> list.any { it.id == "home" && !it.online } }
    assertEquals(ConnectionState.Connected, relay.state.value)
    fromClient.clear()
    assertTrue(relay.detach("c-office", 7))
    Thread.sleep(400)
    assertTrue(fromClient.none { it.contains("detach") })

    serverSocket!!.send(relay(true, "home", officeOn, homeOn))
    relay.hostSession.await(2)
    assertEquals(helloRequest, nextNotPing())
    // Същият Mac пак: нищо ново.
    relay.selectHost("home")
    Thread.sleep(200)
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `стар relay без hosts — един Mac, записаният избор остава`() = runBlocking<Unit> {
    enqueueHost()
    val selection = MemoryHostSelection("office")
    val relay = connect(selection)
    assertEquals(helloRequest, next())
    relay.hostSession.await(1)
    assertFalse(relay.multiHost.value)
    assertEquals(emptyList<HostInfo>(), relay.hosts.value)
    assertEquals(0, relay.hostPickRequests.value)
    assertEquals("office", selection.selectedHostId.value)
  }

  @Test
  fun `hello от друг Mac не сменя името на свързания`() = runBlocking<Unit> {
    enqueueHost(relay(true, "office", officeOn), hello = """{"t":"hello","v":1,"host":"Home Mac","hostId":"home"}""")
    val relay = connect(MemoryHostSelection("office"))
    assertEquals(helloRequest, next())
    Thread.sleep(300)
    assertNull(relay.hostName.value)
    assertNull(relay.hostApp.value)
  }
}
