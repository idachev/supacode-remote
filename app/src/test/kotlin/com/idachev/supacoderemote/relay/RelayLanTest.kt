package com.idachev.supacoderemote.relay

import com.idachev.supacoderemote.protocol.AttachRequest
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ImagePasteRequest
import com.idachev.supacoderemote.protocol.ListRequest
import com.idachev.supacoderemote.protocol.Output
import com.idachev.supacoderemote.protocol.WatchRequest
import com.idachev.supacoderemote.settings.HostSelection
import com.idachev.supacoderemote.settings.MemoryHostSelection
import com.idachev.supacoderemote.settings.RelaySettings
import com.idachev.supacoderemote.testing.FakeSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.Base64
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Двата пътя заедно: relay (обикновен WebSocket) и LAN (wss с TLS 1.3 и самоподписан
 * сертификат, закован по отпечатък). LAN сървърът тук играе Mac-а.
 *
 * LAN опитът чака, докато тестът сложи отговор в опашката на [lanServer]: така тестът решава кога
 * се вдига LAN, без паузи.
 */
class RelayLanTest {

  private val key = "abcde-fghij"
  private val macCert: HeldCertificate = HeldCertificate.Builder().commonName("mac").build()
  private val fp = LanTrust.fingerprint(macCert.certificate.encoded)

  private val relayServer = MockWebServer()
  private val lanServer = MockWebServer()
  private val sockets = FakeSockets()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val timing = RelayClient.Timing(
    pingIntervalMs = 60_000, firstRetryMs = 50, maxRetryMs = 200, lanConnectTimeoutMs = 10_000, lanRetryFirstMs = 60_000,
  )
  private val clients = mutableListOf<RelayClient>()

  private val fromClientOnRelay = LinkedBlockingQueue<String>()
  private val fromClientOnLan = LinkedBlockingQueue<String>()
  @Volatile private var relaySocket: WebSocket? = null
  @Volatile private var lanSocket: WebSocket? = null

  @Before
  fun setUp() {
    relayServer.start()
    lanServer.useHttps(HandshakeCertificates.Builder().heldCertificate(macCert).build().sslSocketFactory())
    lanServer.start()
  }

  @After
  fun tearDown() {
    clients.forEach { it.setForeground(false) }
    sockets.awaitClosed()
    scope.cancel()
    relayServer.close()
    lanServer.close()
  }

  private fun fpMac(clientKey: String, fingerprint: String): String =
    Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(clientKey.encodeToByteArray(), "HmacSHA256")) }
      .doFinal("supacode-lan-fp-v1:$fingerprint".encodeToByteArray())
      .joinToString("") { "%02x".format(it) }

  private fun lanJson(port: Int = lanServer.port, fingerprint: String = fp, mac: String = fpMac(key, fingerprint)) =
    ""","lan":{"addrs":["127.0.0.1"],"port":$port,"fp":"$fingerprint","fpMac":"$mac"}"""

  private fun hello(tail: String) = """{"t":"hello","v":1,"host":"Test Mac"$tail}"""

  /** [hello] е краят на отговора на всеки `hello` (напр. `lan`, `caps`); `null` — отговор няма. */
  private fun relayHost(hello: String? = "", status: String = """{"t":"relay","hostOnline":true}"""): MockResponse =
    sockets.upgrade(
      opened = {
        relaySocket = it
        it.send(status)
      },
      received = { socket, text ->
        fromClientOnRelay.put(text)
        answerHello(socket, text, hello)
        answerAttach(socket, text, screen = "relay-screen")
      },
    )

  /** Mac-ът на LAN: същите текстови съобщения като по relay-а, без relay статус. */
  private fun lanHost(hello: String? = ""): MockResponse = sockets.upgrade(
    opened = { lanSocket = it },
    received = { socket, text ->
      fromClientOnLan.put(text)
      answerHello(socket, text, hello)
      answerAttach(socket, text, screen = "lan-screen")
    },
  )

  private fun answerHello(socket: WebSocket, text: String, hello: String?) {
    if (hello != null && text.contains("\"hello\"")) socket.send(hello(hello))
  }

  /** Mac-ът отговаря на `attach` с `attached` и първия `out` ([screen]). */
  private fun answerAttach(socket: WebSocket, text: String, screen: String) {
    if (!text.contains("\"t\":\"attach\"")) return
    val contentId = Regex("\"contentId\":\"([^\"]+)\"").find(text)!!.groupValues[1]
    val id = Regex("\"id\":(\\d+)").find(text)!!.groupValues[1]
    socket.send("""{"t":"attached","id":$id,"contentId":"$contentId","cols":80,"rows":24}""")
    socket.send(out(contentId, screen))
  }

  /** `out` с текст вместо байтове — по него тестът вижда кой път го е донесъл. */
  private fun out(contentId: String, marker: String) =
    """{"t":"out","contentId":"$contentId","b64":"${Base64.getEncoder().encodeToString(marker.encodeToByteArray())}"}"""

  private fun client(
    selection: HostSelection = MemoryHostSelection(),
    lanRetryMs: Long = timing.lanRetryFirstMs,
  ): RelayClient = RelayClient(OkHttpClient(), scope, timing.copy(lanRetryFirstMs = lanRetryMs), selection).also {
    clients += it
    it.configure(RelaySettings("http://${relayServer.hostName}:${relayServer.port}", key))
    it.setForeground(true)
  }

  private fun next(queue: LinkedBlockingQueue<String>): String = queue.poll(5, TimeUnit.SECONDS) ?: error("нищо")

  private fun nextMatching(queue: LinkedBlockingQueue<String>, part: String): String {
    while (true) {
      val text = next(queue)
      if (text.contains(part)) return text
    }
  }

  private suspend fun <T> StateFlow<T>.await(expected: T) {
    withTimeout(5_000) { first { it == expected } }
  }

  @Test
  fun `без lan в hello няма опит за LAN`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost())
    val relay = client()
    relay.path.await(LinkPath.RELAY)
    assertEquals("""{"t":"hello","v":1}""", next(fromClientOnRelay))
    relay.send(ListRequest(7))
    assertEquals("""{"t":"list","id":7}""", next(fromClientOnRelay))
    assertEquals(0, lanServer.requestCount)
  }

  /**
   * Relay-ят при жив LAN носи само ping — watch по него спира. При връщане от LAN нов
   * `hello` по relay-а не тръгва — важат пазените му caps.
   */
  @Test
  fun `заявките и caps вървят с пътя — relay, LAN и пак relay`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost(""","caps":["watch"]""" + lanJson()))
    val relay = client()
    relay.hostCaps.await(setOf("watch"))
    assertEquals(LinkPath.RELAY, relay.path.value)
    assertTrue(relay.send(WatchRequest(1, true)))
    assertEquals("""{"t":"watch","id":1,"on":true}""", nextMatching(fromClientOnRelay, "watch"))

    lanServer.enqueue(lanHost(hello = null))
    relay.path.await(LinkPath.LAN)
    val lanSession = relay.hostSession.value!!
    val request = lanServer.takeRequest(5, TimeUnit.SECONDS)!!
    assertEquals("/lan", request.url.encodedPath)
    assertEquals("Bearer $key", request.headers["Authorization"])
    // Пътят и caps се сменят заедно: LAN сокетът още не е казал какво разбира.
    assertNull(relay.hostCaps.value)
    assertEquals("""{"t":"hello","v":1}""", next(fromClientOnLan))
    val off = nextMatching(fromClientOnRelay, "watch")
    assertTrue(off, Regex("""\{"t":"watch","id":\d+,"on":false}""").matches(off))
    lanSocket!!.send(hello(""","caps":["watch","attach.keep"]"""))
    relay.hostCaps.await(setOf("watch", "attach.keep"))
    relay.send(ListRequest(8))
    assertEquals("""{"t":"list","id":8}""", next(fromClientOnLan))
    Thread.sleep(200)
    assertFalse("по LAN нищо за watch не тръгва само", fromClientOnLan.any { it.contains("watch") })

    // LAN пада: обратно на relay-а с нова сесия (терминалът прави attach наново).
    fromClientOnRelay.clear()
    lanSocket!!.close(1001, "bye")
    relay.path.await(LinkPath.RELAY)
    assertTrue(relay.hostSession.value!! > lanSession)
    assertEquals(setOf("watch"), relay.hostCaps.value)
    relay.send(ListRequest(9))
    assertEquals("без нов hello", """{"t":"list","id":9}""", next(fromClientOnRelay))
  }

  /** Отговорът идва само по връзката на заявката: при relay → LAN тя е отворена, а при паднал LAN — не. */
  @Test
  fun `проследената заявка знае кога е паднала нейната връзка, а не само сесията`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost(lanJson()))
    val relay = client()
    relay.path.await(LinkPath.RELAY)
    val viaRelay = relay.sendTracked(ImagePasteRequest(1, "c", "AQ=="))!!
    lanServer.enqueue(lanHost())
    relay.path.await(LinkPath.LAN)
    val viaLan = relay.sendTracked(ImagePasteRequest(2, "c", "AQ=="))!!
    nextMatching(fromClientOnLan, "\"id\":2")
    assertTrue("relay сокетът остава отворен", viaRelay.isActive)

    lanSocket!!.close(1001, "bye")
    relay.path.await(LinkPath.RELAY)
    withTimeout(5_000) { viaLan.join() }
    assertTrue(viaRelay.isActive)

    relaySocket!!.send("""{"t":"relay","hostOnline":false}""")
    withTimeout(5_000) { viaRelay.join() }
    relay.setForeground(false)
    assertNull(relay.sendTracked(ImagePasteRequest(3, "c", "AQ==")))
  }

  /**
   * Mac-ът може да се върне с друга версия на Supacode, затова caps на relay сокета не оцеляват
   * `hostOnline:false`: до новия `hello` са `null` и първият attach е без keep, както в уеб.
   */
  @Test
  fun `Mac-ът изчезва от relay-а — caps на сокета чакат новия hello`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost(hello = null))
    val relay = client()
    nextMatching(fromClientOnRelay, "\"hello\"")
    relaySocket!!.send(hello(""","caps":["watch"]"""))
    relay.hostCaps.await(setOf("watch"))
    relaySocket!!.send("""{"t":"relay","hostOnline":false}""")
    relay.path.await(LinkPath.NONE)
    relaySocket!!.send("""{"t":"relay","hostOnline":true}""")
    relay.path.await(LinkPath.RELAY)
    assertNull(relay.hostCaps.value)
    nextMatching(fromClientOnRelay, "\"hello\"")
    relaySocket!!.send(hello(""","caps":["attach.keep"]"""))
    relay.hostCaps.await(setOf("attach.keep"))
  }

  /**
   * Нищо не бива да стигне до адреса от `hello`: ключът е в заявката. Клиентите са заедно, за да
   * чакат веднъж.
   */
  @Test
  fun `чужд сертификат, грешен fpMac или hello от друг Mac — няма LAN и ключът не излиза`() = runBlocking<Unit> {
    val otherFp = LanTrust.fingerprint(HeldCertificate.Builder().commonName("other").build().certificate.encoded)
    ServerSocket(0).use { listener ->
      val accepted = AtomicInteger(0)
      val acceptor = Thread {
        runCatching { while (true) listener.accept().use { accepted.incrementAndGet() } }
      }.apply { isDaemon = true; start() }

      suspend fun relayOnly(hello: String, status: String? = null): RelayClient {
        relayServer.enqueue(if (status == null) relayHost(hello) else relayHost(hello, status))
        val relay = client(MemoryHostSelection(if (status == null) null else "office"))
        relay.path.await(LinkPath.RELAY)
        assertEquals("""{"t":"hello","v":1}""", next(fromClientOnRelay))
        return relay
      }

      lanServer.enqueue(lanHost())
      val relays = mapOf(
        "чужд сертификат" to relayOnly(lanJson(fingerprint = otherFp)),
        "грешен fpMac" to relayOnly(lanJson(listener.localPort, mac = fpMac("$key-other", fp))),
        "друг Mac" to relayOnly(""","hostId":"home"""" + lanJson(), officeStatus),
      )
      Thread.sleep(1_500)
      assertEquals(0, lanServer.requestCount)
      assertEquals(0, accepted.get())
      relays.forEach { (reason, relay) -> assertEquals(reason, LinkPath.RELAY, relay.path.value) }
      acceptor.interrupt()
    }
  }

  private val officeStatus =
    """{"t":"relay","hostOnline":true,"host":"office","hosts":[{"id":"office","name":"Office Mac","online":true}]}"""

  @Test
  fun `hello от свързания Mac води до LAN, а при стар relay записаното id не го спира`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost(""","hostId":"office"""" + lanJson(), officeStatus))
    lanServer.enqueue(lanHost())
    client(MemoryHostSelection("office")).path.await(LinkPath.LAN)

    relayServer.enqueue(relayHost(""","hostId":"home"""" + lanJson()))
    lanServer.enqueue(lanHost())
    client(MemoryHostSelection("office")).path.await(LinkPath.LAN)
  }

  /** Терминалът по relay-а, после се вдига LAN, после LAN пада: всеки път само един поток. */
  @Test
  fun `при смяна на пътя изходът на терминала идва само по единия път`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost(lanJson()))
    lanServer.enqueue(MockResponse.Builder().code(404).build())
    val relay = client(lanRetryMs = 100)
    val seen: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
      relay.messages.collect { message ->
        if (message is Output) seen += String(Base64.getDecoder().decode(message.b64))
        if (message is ErrorReply) seen += message.message
      }
    }

    fun awaitSeen(vararg expected: String) {
      val deadline = System.currentTimeMillis() + 5_000
      while (seen.toList().size < expected.size && System.currentTimeMillis() < deadline) Thread.sleep(10)
      assertEquals(expected.toList(), seen.toList())
      seen.clear()
    }

    /** Нетерминалните кадри минават по всеки път: щом този дойде, всичко преди него е обработено. */
    fun WebSocket.sendLast() = send("""{"t":"error","message":"дотук"}""")

    // 1. Терминалът е отворен по relay-а (първият LAN опит е паднал).
    relay.path.await(LinkPath.RELAY)
    lanServer.takeRequest(5, TimeUnit.SECONDS)!!
    relay.send(AttachRequest(id = 1, contentId = "c1"))
    nextMatching(fromClientOnRelay, "\"t\":\"attach\"")
    awaitSeen("relay-screen")

    // 2. LAN се вдига: терминалът се закача по LAN; relay attach-ът спира след LAN `attached`.
    lanServer.enqueue(lanHost())
    relay.path.await(LinkPath.LAN)
    relay.send(AttachRequest(id = 2, contentId = "c1"))
    nextMatching(fromClientOnLan, "\"t\":\"attach\"")
    awaitSeen("lan-screen")
    assertEquals("""{"t":"detach","contentId":"c1"}""", nextMatching(fromClientOnRelay, "detach"))
    // Mac-ът е пратил още нещо по relay-а, преди да види detach-а: не стига до терминала.
    relaySocket!!.send(out("c1", "relay-late"))
    relaySocket!!.send("""{"t":"size","contentId":"c1","cols":100,"rows":30}""")
    relaySocket!!.sendLast()
    awaitSeen("дотук")
    lanSocket!!.send(out("c1", "lan-live"))
    awaitSeen("lan-live")

    // 3. LAN пада: пак по relay-а; новият attach там носи изхода, само веднъж.
    lanSocket!!.close(1001, "bye")
    relay.path.await(LinkPath.RELAY)
    relay.send(AttachRequest(id = 3, contentId = "c1"))
    awaitSeen("relay-screen")
    relaySocket!!.send(out("c1", "relay-live"))
    relaySocket!!.sendLast()
    awaitSeen("relay-live", "дотук")
    collector.cancel()
  }

  /** Скрит таб след преминаване на LAN — detach по relay-а, по LAN нищо. */
  @Test
  fun `detach по другите пътища тръгва по relay-а, а не по текущия LAN`() = runBlocking<Unit> {
    relayServer.enqueue(relayHost(lanJson()))
    val relay = client()
    relay.path.await(LinkPath.RELAY)
    relay.send(AttachRequest(id = 1, contentId = "b", keep = true))
    nextMatching(fromClientOnRelay, "\"t\":\"attach\"")
    lanServer.enqueue(lanHost())
    relay.path.await(LinkPath.LAN)
    relay.detachOtherPaths("b")
    assertEquals("""{"t":"detach","contentId":"b"}""", nextMatching(fromClientOnRelay, "detach"))
    // Вторият път няма какво да спре: gate-ът вече не държи b никъде.
    relay.detachOtherPaths("b")
    Thread.sleep(300)
    assertFalse(fromClientOnRelay.any { it.contains("detach") })
    assertFalse(fromClientOnLan.any { it.contains("detach") })
  }
}
