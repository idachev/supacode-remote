package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.protocol.TerminalBytes
import java.nio.ByteBuffer

/** Какво казва потокът за картинка [id] в терминала. */
sealed interface KittyEvent {
  val id: Long

  /** Цялата картинка: [png] е base64, [cols] × [rows] са клетките, в които се вписва (0 — не е казано). */
  data class Image(override val id: Long, val png: String, val cols: Int, val rows: Int) : KittyEvent

  /** Клетките на вече пратена картинка. */
  data class Placement(override val id: Long, val cols: Int, val rows: Int) : KittyEvent

  data class Delete(override val id: Long) : KittyEvent
}

/**
 * Командите на kitty graphics от един поток. Идват от програма в терминала, затова са недоверени: приема се
 * само PNG с данни в самия поток, в граници. Отговор към програмата няма — дава го Ghostty на Mac-а.
 */
internal class KittyCommands {

  /** Картинка, която идва на части. [png] е `null`, ако не е от приеманите: частите ѝ само се махат. */
  private class Transfer(val id: Long, val cols: Int, val rows: Int, var png: StringBuilder?)

  private var transfer: Transfer? = null

  /** Част от картинката е загубена: останалите не бива да се слепят без нея. */
  fun abort() {
    transfer = null
  }

  fun accept(command: String): KittyEvent? {
    val control = command.substringBefore(';')
    if (control.length > MAX_KEYS_LENGTH) {
      abort()
      return null
    }
    val keys = control.split(',').associate { it.substringBefore('=') to it.substringAfter('=', "") }
    val payload = command.substringAfter(';', "")
    val current = transfer
    val action = keys["a"] ?: "t"
    return when {
      current != null && keys.keys.all { it in CONTINUATION_KEYS } -> append(current, keys, payload)
      action == "q" -> null
      else -> {
        abort()
        start(action, keys, payload)
      }
    }
  }

  private fun start(action: String, keys: Map<String, String>, payload: String): KittyEvent? {
    val id = keys["i"]?.toLongOrNull()?.takeIf { it in 1..MAX_ID } ?: 0
    val cols = keys.cells("c")
    val rows = keys.cells("r")
    return when (action) {
      "t", "T" -> append(Transfer(id, cols, rows, if (id > 0 && isDirectPng(keys)) StringBuilder() else null), keys, payload)
      "p" -> KittyEvent.Placement(id, cols, rows).takeIf { id > 0 && keys["U"] == "1" }
      // Само това маха данните на картинка с такива клетки по id.
      "d" -> KittyEvent.Delete(id).takeIf { id > 0 && keys["d"] == "I" }
      else -> null
    }
  }

  private fun Map<String, String>.cells(key: String): Int = this[key]?.toIntOrNull()?.takeIf { it in 1..MAX_CELLS } ?: 0

  private fun isDirectPng(keys: Map<String, String>): Boolean =
    keys["f"] == "100" && (keys["t"] ?: "d") == "d" && keys["o"] == null

  private fun append(current: Transfer, keys: Map<String, String>, payload: String): KittyEvent? {
    current.png?.let { png -> if (png.length + payload.length <= MAX_PNG_BASE64) png.append(payload) else current.png = null }
    transfer = current.takeIf { keys["m"] == "1" }
    if (transfer != null) return null
    val png = current.png?.toString()?.takeIf(::isAcceptedPng) ?: return null
    return KittyEvent.Image(current.id, png, current.cols, current.rows)
  }

  /** Подписът и размерът са в първите 24 байта; самата картинка я декодира страницата. */
  private fun isAcceptedPng(base64: String): Boolean {
    // Знаците отиват към страницата като JSON низ, а там контролен знак става шест.
    if (base64.length < PNG_HEADER_BASE64 || !base64.all(::isBase64)) return false
    val header = try {
      ByteBuffer.wrap(TerminalBytes.decode(base64.take(PNG_HEADER_BASE64)))
    } catch (_: IllegalArgumentException) {
      return false
    }
    // С padding 32-та знака са по-малко байтове.
    if (header.limit() < PNG_HEADER_BYTES || header.getLong(0) != PNG_SIGNATURE || header.getInt(CHUNK_NAME_AT) != IHDR) return false
    val width = header.getInt(WIDTH_AT)
    val height = header.getInt(HEIGHT_AT)
    return width in 1..MAX_SIDE && height in 1..MAX_SIDE && width.toLong() * height <= MAX_PIXELS
  }

  private fun isBase64(char: Char): Boolean =
    char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '+' || char == '/' || char == '='

  companion object {
    /** 4 MB PNG в base64. */
    const val MAX_PNG_BASE64 = 4 * 1024 * 1024 / 3 * 4

    /** Ключовете са няколко десетки знака; милиони къси биха заели много пъти повече памет от командата. */
    const val MAX_KEYS_LENGTH = 1024

    private val CONTINUATION_KEYS = setOf("m", "q")
    private const val MAX_ID = 0xFFFFFFFFL

    /** Толкова номера има таблицата на kitty за ред и колона. */
    private const val MAX_CELLS = 297
    private const val MAX_SIDE = 8192
    private const val MAX_PIXELS = 16_000_000L

    private const val PNG_HEADER_BYTES = 24
    private const val PNG_HEADER_BASE64 = PNG_HEADER_BYTES / 3 * 4
    private const val PNG_SIGNATURE = -0x76afb1b8f2f5e5f6L
    private const val CHUNK_NAME_AT = 12
    private const val IHDR = 0x49484452
    private const val WIDTH_AT = 16
    private const val HEIGHT_AT = 20
  }
}
