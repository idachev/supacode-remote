package com.idachev.supacoderemote.images

import kotlin.math.max
import kotlin.math.roundToInt

/** Размерът и качеството на картинката преди пращане. Същите стойности са в `web/public/image-sizing.js`. */
object ImageSizing {

  /** Над толкова Mac-ът отказва. */
  const val MAX_BYTES = 2 * 1024 * 1024

  /** Целта: по бавна мрежа по-голямо съобщение бави `pong` и връзката се смята за паднала. */
  const val TARGET_BYTES = 1024 * 1024

  data class Size(val width: Int, val height: Int)

  /** [quality] е 0–100, както го иска `Bitmap.compress`. */
  data class Encoding(val maxSide: Int, val quality: Int)

  /** Опитите по ред: първо по-ниско качество, после по-малка картинка — текстът в нея да се чете. */
  val ENCODINGS: List<Encoding> = listOf(
    Encoding(2048, 90),
    Encoding(2048, 80),
    Encoding(2048, 70),
    Encoding(2048, 55),
    Encoding(1536, 70),
    Encoding(1024, 70),
  )

  /** Размерът с дълга страна най-много [maxSide]; по-малка картинка остава както е. */
  fun fitWithin(width: Int, height: Int, maxSide: Int): Size {
    val scale = minOf(1.0, maxSide.toDouble() / max(width, height))
    return Size(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
  }

  /**
   * Първото кодиране до целта; ако няма такова — най-малкото, стига да е до тавана. `null`, ако и
   * то е над него.
   */
  fun encodeWithin(encode: (Encoding) -> ByteArray): ByteArray? {
    var smallest: ByteArray? = null
    for (encoding in ENCODINGS) {
      val encoded = encode(encoding)
      if (encoded.size <= TARGET_BYTES) return encoded
      if (smallest == null || encoded.size < smallest.size) smallest = encoded
    }
    return smallest?.takeIf { it.size <= MAX_BYTES }
  }
}
