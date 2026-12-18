package com.idachev.supacoderemote.images

import android.graphics.BitmapFactory

/** Чете картинката смалена: за сравнението стигат няколкостотин пиксела на страна. */
class AndroidPixelReader : PixelReader {

  override suspend fun read(image: ByteArray): Pixels? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(image, 0, image.size, options)
    val fullWidth = options.outWidth
    val fullHeight = options.outHeight
    if (fullWidth <= 0 || fullHeight <= 0) return null
    options.inSampleSize = (maxOf(fullWidth, fullHeight) / ENOUGH_PX).coerceAtLeast(1)
    options.inJustDecodeBounds = false
    val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size, options) ?: return null
    val argb = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return Pixels(bitmap.width, bitmap.height, argb, fullWidth, fullHeight).also { bitmap.recycle() }
  }

  private companion object {
    const val ENOUGH_PX = 512
  }
}
