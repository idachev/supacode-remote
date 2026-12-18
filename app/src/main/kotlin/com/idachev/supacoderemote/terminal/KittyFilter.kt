package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.protocol.TerminalBytes
import java.io.ByteArrayOutputStream

/**
 * Вади картинките (kitty graphics) от изхода на един терминал, преди той да стигне до xterm.js: командите
 * отиват в [Filtered.events], а клетките им стават невидим текст ([KittyPlaceholders]). Команда или знак
 * може да е срязан между два `out`, затова недовършеното чака следващия.
 */
class KittyFilter {

  /** [b64] е изходът за xterm.js; `null` — няма какво да се пише. */
  data class Filtered(val b64: String?, val events: List<KittyEvent>)

  private var commands = KittyCommands()

  /** Недовършеният край на предишния `out`. */
  private var carry = ByteArray(0)

  /** Тялото на командата, докато сме в нея; иначе `null`. */
  private var command: ByteArrayOutputStream? = null

  /** Командата е над тавана: поглъща се докрай, но не се изпълнява. */
  private var oversized = false

  /** Колко знака с номера още може да има последната клетка; те може да са и в следващия `out`. */
  private var marksLeft = 0

  /** Нов или спрян поток: половин команда или знак от стария не важи за него. */
  fun reset() {
    commands = KittyCommands()
    carry = ByteArray(0)
    command = null
    marksLeft = 0
  }

  fun accept(b64: String): Filtered {
    val chunk = decode(b64)
    // Почти всеки изход: минава същият низ, без ново кодиране.
    if (chunk == null || isBetweenCommands && isPlain(chunk)) return Filtered(b64, emptyList())
    val input = carry + chunk
    carry = ByteArray(0)
    val out = ByteArrayOutputStream(input.size)
    val events = mutableListOf<KittyEvent>()
    var at = 0
    while (at < input.size) {
      at = when {
        command != null -> readCommand(input, at, events)
        marksLeft > 0 -> readMark(input, at, out)
        else -> readText(input, at, out)
      }
    }
    return Filtered(if (out.size() == 0) null else TerminalBytes.encode(out.toByteArray()), events)
  }

  private fun decode(b64: String): ByteArray? = try {
    TerminalBytes.decode(b64)
  } catch (_: IllegalArgumentException) {
    null
  }

  /** Нищо от предишния `out` не чака продължение. */
  private val isBetweenCommands: Boolean get() = carry.isEmpty() && command == null && marksLeft == 0

  private fun isPlain(bytes: ByteArray): Boolean = bytes.indices.none { i ->
    val next = if (i + 1 < bytes.size) bytes[i + 1] else null
    when (bytes[i]) {
      ESC -> next == null || next == APC
      KittyPlaceholders.PLACEHOLDER[0] -> next == null || next == KittyPlaceholders.PLACEHOLDER[1]
      else -> false
    }
  }

  /** Чете обикновен изход от [from]; връща откъде да се продължи. */
  private fun readText(input: ByteArray, from: Int, out: ByteArrayOutputStream): Int {
    val prefix = PREFIXES.firstOrNull { startsWith(input, from, it) } ?: return copyText(input, from, out)
    if (input.size - from < prefix.size) return keep(input, from)
    if (prefix === COMMAND_START) {
      command = ByteArrayOutputStream()
      oversized = false
    } else {
      KittyPlaceholders.writeCell(out)
      marksLeft = KittyPlaceholders.MAX_MARKS
    }
    return from + prefix.size
  }

  /** Съвпада ли [input] от [from] с [prefix], докъдето стига. */
  private fun startsWith(input: ByteArray, from: Int, prefix: ByteArray): Boolean =
    (0 until minOf(prefix.size, input.size - from)).all { input[from + it] == prefix[it] }

  private fun copyText(input: ByteArray, from: Int, out: ByteArrayOutputStream): Int {
    var end = from + 1
    while (end < input.size && PREFIXES.none { it[0] == input[end] }) end++
    out.write(input, from, end - from)
    return end
  }

  private fun keep(input: ByteArray, from: Int): Int {
    carry = input.copyOfRange(from, input.size)
    return input.size
  }

  /**
   * Следващият номер на последната клетка, ако знакът от [from] е такъв. Клетката вече е написана: знак без
   * ширина xterm.js добавя към нея и когато идва в следващия запис.
   */
  private fun readMark(input: ByteArray, from: Int, out: ByteArrayOutputStream): Int {
    val end = from + utf8Length(input[from])
    if (end > input.size) return keep(input, from)
    val mark = KittyPlaceholders.indexOf(input.decodeToString(from, end).codePointAt(0))
    if (mark == null) {
      marksLeft = 0
      return from
    }
    KittyPlaceholders.writeMark(mark, out)
    marksLeft--
    return end
  }

  private fun utf8Length(lead: Byte): Int = when (lead.toInt() and 0xFF) {
    in 0xC0..0xDF -> 2
    in 0xE0..0xEF -> 3
    in 0xF0..0xF7 -> 4
    else -> 1
  }

  /** Чете тялото на командата до ST (`ESC \` или `U+009C`); друг ESC, CAN или SUB я прекъсва, както в xterm.js. */
  private fun readCommand(input: ByteArray, from: Int, events: MutableList<KittyEvent>): Int {
    var end = from
    while (end < input.size && input[end] !in BODY_STOPS) end++
    append(input, from, end)
    return if (end == input.size) end else readBodyStop(input, end, events)
  }

  private fun readBodyStop(input: ByteArray, end: Int, events: MutableList<KittyEvent>): Int {
    val stop = input[end]
    if (stop == CAN || stop == SUB) {
      dropCommand()
      return end + 1
    }
    if (end + 1 == input.size) return keep(input, end)
    if (STRING_ENDS.any { startsWith(input, end, it) }) {
      finishCommand()?.let(events::add)
      return end + 2
    }
    if (stop == ESC) {
      dropCommand()
      return end
    }
    // Друг знак със същия първи байт като U+009C е от тялото.
    append(input, end, end + 1)
    return end + 1
  }

  private fun finishCommand(): KittyEvent? {
    val body = command
    if (body == null || oversized) {
      dropCommand()
      return null
    }
    command = null
    return commands.accept(body.toByteArray().decodeToString())
  }

  private fun dropCommand() {
    command = null
    commands.abort()
  }

  private fun append(input: ByteArray, from: Int, end: Int) {
    val body = command ?: return
    oversized = oversized || body.size() + end - from > MAX_COMMAND_BYTES
    if (oversized) body.reset() else body.write(input, from, end - from)
  }

  private companion object {
    const val ESC: Byte = 0x1B
    const val CAN: Byte = 0x18
    const val SUB: Byte = 0x1A
    const val APC: Byte = '_'.code.toByte()
    val STRING_ENDS = arrayOf("\u001b\\".encodeToByteArray(), "\u009c".encodeToByteArray())
    val BODY_STOPS = byteArrayOf(CAN, SUB) + STRING_ENDS.map { it[0] }
    val COMMAND_START = "\u001b_G".encodeToByteArray()
    val PREFIXES = arrayOf(COMMAND_START, KittyPlaceholders.PLACEHOLDER)

    /** Цяла картинка в една команда, с ключовете ѝ. */
    const val MAX_COMMAND_BYTES = KittyCommands.MAX_PNG_BASE64 + KittyCommands.MAX_KEYS_LENGTH
  }
}
