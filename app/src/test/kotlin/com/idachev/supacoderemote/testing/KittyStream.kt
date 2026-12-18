package com.idachev.supacoderemote.testing

import com.idachev.supacoderemote.protocol.TerminalBytes
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Поток като този на Claude Code под Ghostty: картинка на части и клетките ѝ. */
object KittyStream {

  /** Началото на PNG с размер [width] × [height]; тялото не е истинско — декодира го само страницата. */
  fun png(width: Int = 24, height: Int = 16, body: Int = 60): String = TerminalBytes.encode(pngBytes(width, height, body))

  fun pngBytes(width: Int = 24, height: Int = 16, body: Int = 60): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).apply {
      writeLong(-0x76afb1b8f2f5e5f6L)
      writeInt(13)
      writeBytes("IHDR")
      writeInt(width)
      writeInt(height)
      write(ByteArray(body))
    }
    return bytes.toByteArray()
  }

  /** Командите за картинка [id]: първата с ключовете, останалите само с `m` и `q`. */
  fun transmit(id: Long, png: String, keys: String = "a=T,U=1,q=2,f=100,i=$id,c=24,r=8,p=1", part: Int = 32): String {
    val parts = png.chunked(part)
    return parts.withIndex().joinToString("") { (i, data) ->
      val more = if (i < parts.lastIndex) 1 else 0
      val control = if (i == 0) "$keys,m=$more" else "m=$more,q=2"
      "\u001b_G$control;$data\u001b\\"
    }
  }

  fun command(control: String): String = "\u001b_G$control\u001b\\"

  /** Клетка с тези комбиниращи знаци. */
  fun cell(vararg marks: Int): String = buildString {
    appendCodePoint(0x10EEEE)
    marks.forEach { appendCodePoint(it) }
  }

  /** Невидимата клетка за xterm.js с тези номера. */
  fun hiddenCell(vararg marks: Int): String = buildString {
    append('\u00a0').appendCodePoint(0xE0001)
    marks.forEach { appendCodePoint(0xE0100 + it) }
  }
}
