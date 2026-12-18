package com.idachev.supacoderemote.images

import com.idachev.supacoderemote.protocol.TerminalBytes

/** Откъде идва картинката (галерия, clipboard, клавиатура); знае го само [ImageReducer]. */
interface ImageSource

/** Готовата за пращане картинка: изправена, смалена, без метаданни. */
class ReducedImage(val jpeg: ByteArray) {
  /** Смята се при пращане: картинките в полето чакат дълго и второ копие на всяка би пълнило паметта. */
  fun toB64(): String = TerminalBytes.encode(jpeg)
}

fun interface ImageReducer {
  /** `null` — картинката не се чете или остава твърде голяма. */
  suspend fun reduce(source: ImageSource): ReducedImage?
}
