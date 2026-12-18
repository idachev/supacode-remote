package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.protocol.TerminalBytes
import com.idachev.supacoderemote.testing.KittyStream
import com.idachev.supacoderemote.testing.KittyStream.cell
import com.idachev.supacoderemote.testing.KittyStream.command
import com.idachev.supacoderemote.testing.KittyStream.hiddenCell
import com.idachev.supacoderemote.testing.KittyStream.transmit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayOutputStream

class KittyFilterTest {

  private val filter = KittyFilter()
  private val png = KittyStream.png()

  /** Изходът за xterm.js и събитията от парчетата [chunks], подадени едно след друго. */
  private fun run(chunks: List<ByteArray>): Pair<String, List<KittyEvent>> {
    // Байтове, а не низове: и обикновена буква може да е срязана между две парчета.
    val text = ByteArrayOutputStream()
    val events = chunks.flatMap { chunk ->
      val filtered = filter.accept(TerminalBytes.encode(chunk))
      filtered.b64?.let { text.write(TerminalBytes.decode(it)) }
      filtered.events
    }
    return text.toByteArray().decodeToString() to events
  }

  private fun run(text: String) = run(listOf(text.encodeToByteArray()))

  @Test
  fun `обикновен изход минава същият, без ново кодиране`() {
    listOf(
      "ls -la\r\n\u001b[31mчервено\u001b[0m",
      // Комбиниращ знак след обикновена буква не е номер на ред.
      "a\u0305 \u001b]0;заглавие\u0007",
      "емоджи 🙂 и друга команда \u001b(B",
    ).forEach { text ->
      val b64 = TerminalBytes.encodeText(text)
      assertSame(text, b64, filter.accept(b64).b64)
    }
    val broken = "не е base64"
    assertSame(broken, filter.accept(broken).b64)
  }

  @Test
  fun `картинка на части и клетките ѝ - данните излизат от изхода, а клетките стават невидими`() {
    val stream = "преди" + transmit(9397550, png) + command("a=p,U=1,q=2,i=9397550,c=16,r=8,p=1") +
      "\u001b[38;2;143;101;46m" + cell(0x305, 0x305) + cell(0x305, 0x30D) + cell(0x30E, 0x1D244, 0x310) + cell() + "след"
    val (text, events) = run(stream)
    assertEquals(
      listOf(KittyEvent.Image(9397550, png, cols = 24, rows = 8), KittyEvent.Placement(9397550, cols = 16, rows = 8)),
      events,
    )
    // U+1D244 е последният (296) от таблицата: над 240 номерата са във втория диапазон.
    val last = "\u00a0" + String(Character.toChars(0xE0001)) + listOf(0xE0102, 0xE0020 + 56, 0xE0103).joinToString("") { String(Character.toChars(it)) }
    assertEquals("преди\u001b[38;2;143;101;46m" + hiddenCell(0, 0) + hiddenCell(0, 1) + last + hiddenCell() + "след", text)
  }

  @Test
  fun `поток, срязан на което и да е място, дава същото`() {
    val stream = ("a" + transmit(7, png) + cell(0x305, 0x30D) + cell(0x30D, 0x1D244, 0x30E) + cell() + "\u001b[0mя" + "\u001b_Xдруга\u001b\\").encodeToByteArray()
    val whole = run(listOf(stream))
    for (at in 1 until stream.size) {
      filter.reset()
      assertEquals("срез на $at", whole, run(listOf(stream.copyOfRange(0, at), stream.copyOfRange(at, stream.size))))
    }
    filter.reset()
    assertEquals("по байт", whole, run(stream.map { byteArrayOf(it) }))
  }

  @Test
  fun `приема се само PNG с данни в потока и в граници`() {
    val rejected = mapOf(
      "суров RGBA" to transmit(1, png, "a=T,U=1,i=1,f=32,s=4,v=4"),
      "формат по подразбиране" to transmit(1, png, "a=T,U=1,i=1"),
      "файл" to transmit(1, png, "a=T,U=1,i=1,f=100,t=f"),
      "временен файл" to transmit(1, png, "a=T,U=1,i=1,f=100,t=t"),
      "споделена памет" to transmit(1, png, "a=T,U=1,i=1,f=100,t=s"),
      "компресия" to transmit(1, png, "a=T,U=1,i=1,f=100,o=z"),
      "без id" to transmit(1, png, "a=T,U=1,f=100"),
      "не е PNG" to transmit(1, TerminalBytes.encode(ByteArray(80))),
      "не е base64 след размера" to transmit(1, png + "\u0000".repeat(8)),
      "къс" to transmit(1, "iVBORw0KGgo="),
      // 32 знака base64, но само 22 байта: височината е срязана.
      "срязан размер" to transmit(1, TerminalBytes.encode(KittyStream.pngBytes().copyOf(22))),
      "огромна страна" to transmit(1, KittyStream.png(9000, 10)),
      "много пиксели" to transmit(1, KittyStream.png(8000, 8000)),
      "нулев размер" to transmit(1, KittyStream.png(0, 10)),
      "над 4 MB" to transmit(1, KittyStream.png(body = 4 * 1024 * 1024), part = 4096),
      "над 4 MB в една команда" to transmit(1, KittyStream.png(body = 5 * 1024 * 1024), part = Int.MAX_VALUE),
    )
    rejected.forEach { (name, stream) -> assertEquals(name, "аб" to emptyList<KittyEvent>(), run("а${stream}б")) }
    assertEquals("следващата минава", 1, run(transmit(2, png)).second.size)
  }

  @Test
  fun `команда над тавана, дошла на парчета, не минава като съкратена картинка`() {
    val command = transmit(1, KittyStream.png(body = 5 * 1024 * 1024), part = Int.MAX_VALUE).encodeToByteArray()
    val chunks = command.asList().chunked(1_000_000).map { it.toByteArray() }
    assertEquals("" to emptyList<KittyEvent>(), run(chunks))
    assertEquals(1, run(transmit(2, png)).second.size)
  }

  @Test
  fun `клетка в края на парчето се пише веднага, а знаците ѝ от следващото отиват в нея`() {
    val cellBytes = cell(0x305, 0x30D).encodeToByteArray()
    assertEquals(hiddenCell(0, 1), run(listOf(cellBytes)).first)
    val third = run(String(Character.toChars(0x30E))).first
    assertEquals("старшият байт", hiddenCell(0, 1, 2), hiddenCell(0, 1) + third)
    assertEquals("след трите номера е обикновен текст", "\u030E", run("\u030E").first)
  }

  @Test
  fun `въпрос не прекъсва картинка на части, а друга команда и нов поток — да`() {
    val commands = transmit(5, png).split("\u001b\\").filter { it.isNotEmpty() }.map { "$it\u001b\\" }
    val rest = commands.drop(1).joinToString("")
    assertEquals(1, run(commands[0] + command("i=31,s=1,v=1,a=q,t=d,f=24;AAAA") + rest).second.size)
    assertEquals(listOf(KittyEvent.Delete(5)), run(commands[0] + command("a=d,d=I,i=5,q=2") + rest).second)
    // Само ASCII: друг знак и сам прекъсва командата.
    run(commands[0] + "\u001b_Gm=1;AAAA")
    filter.reset()
    assertEquals("screen" to emptyList<KittyEvent>(), run("screen"))
  }

  @Test
  fun `развалена част прекъсва картинката, вместо останалите да се слепят без нея`() {
    val commands = transmit(5, png).split("\u001b\\").filter { it.isNotEmpty() }.map { "$it\u001b\\" }
    val broken = mapOf(
      "над тавана" to command("m=1;" + "A".repeat(6 * 1024 * 1024)),
      "спряна с CAN" to "\u001b_Gm=1;AAAA\u0018",
      "спряна с друг ESC" to "\u001b_Gm=1;AAAA\u001b[m",
    )
    broken.forEach { (name, part) ->
      assertEquals(name, emptyList<KittyEvent>(), run(commands[0] + part + commands.drop(1).joinToString("")).second)
    }
  }

  @Test
  fun `команда с прекалено много ключове не се разбира`() {
    val keys = "a=T,U=1,q=2,f=100,i=5,c=24,r=8" + ",p=1".repeat(1000)
    assertEquals(emptyList<KittyEvent>(), run(transmit(5, png, keys)).second)
    assertEquals(1, run(transmit(6, png)).second.size)
  }

  @Test
  fun `само изтриването с данните им по id маха картинка`() {
    assertEquals(listOf(KittyEvent.Delete(5)), run(command("a=d,d=I,i=5,q=2")).second)
    listOf("a=d", "a=d,d=A", "a=d,d=i,i=5", "a=d,d=I", "a=p,i=5,c=3,r=2", "a=f,i=5").forEach {
      assertEquals(it, emptyList<KittyEvent>(), run(command(it)).second)
    }
  }

  @Test
  fun `прекъсната команда не поглъща изхода след нея`() {
    assertEquals("\u001b[1mтекст", run("\u001b_Ga=T,i=1;iVB\u001b[1mтекст").first)
    assertEquals("текст", run("\u001b_Ga=T,i=1;iVB\u0018текст").first)
    // Знак извън ASCII прекъсва командата и в xterm.js; управляващите изпълнява той.
    assertEquals("текст", run("\u001b_Ga=T,i=1;iVBтекст").first)
    assertEquals("\u0085текст", run("\u001b_Ga=T,i=1;iVB\u0085текст").first)
    assertEquals("\u009b1mтекст", run("\u001b_Ga=T,i=1;iVB\u009b1mтекст").first)
  }

  @Test
  fun `командата свършва и с еднознаковия ST, както в xterm_js, и когато е срязан`() {
    val stream = ("\u001b_Ga=d,d=I,i=5\u009cтекст" + "\u001b_Ga=q;AAAA\u009cоще").encodeToByteArray()
    val expected = "текстоще" to listOf<KittyEvent>(KittyEvent.Delete(5))
    assertEquals(expected, run(listOf(stream)))
    assertEquals("по байт", expected, run(stream.map { byteArrayOf(it) }))
  }
}
