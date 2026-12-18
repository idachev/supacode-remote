package com.idachev.supacoderemote.images

/**
 * Уголемяването и местенето на картинка на цял екран. [imageWidth] × [imageHeight] е размерът ѝ, вписана
 * в екрана; [x] и [y] са отместването на средата ѝ от средата на екрана, при мащаб [scale].
 */
data class ImageZoom(
  val viewWidth: Float,
  val viewHeight: Float,
  val imageWidth: Float,
  val imageHeight: Float,
  val scale: Float = 1f,
  val x: Float = 0f,
  val y: Float = 0f,
) {

  /** [factor] пъти спрямо точката ([atX], [atY]) на екрана, която остава под пръстите, и местене. */
  fun by(factor: Float, atX: Float, atY: Float, moveX: Float, moveY: Float): ImageZoom {
    val next = (scale * factor).coerceIn(1f, MAX)
    val change = next / scale
    val fromMiddleX = atX - viewWidth / 2
    val fromMiddleY = atY - viewHeight / 2
    return copy(
      scale = next,
      x = within(fromMiddleX - change * (fromMiddleX - x) + moveX, imageWidth * next, viewWidth),
      y = within(fromMiddleY - change * (fromMiddleY - y) + moveY, imageHeight * next, viewHeight),
    )
  }

  /** Друга картинка на същото място; уголемяването остава, в нейните краища. */
  fun withImage(width: Float, height: Float): ImageZoom = copy(imageWidth = width, imageHeight = height).by(1f, 0f, 0f, 0f, 0f)

  /** Двоен тап: уголемена към мястото или пак цялата. */
  fun toggled(atX: Float, atY: Float): ImageZoom =
    if (scale > 1f) copy(scale = 1f, x = 0f, y = 0f) else by(DOUBLE_TAP, atX, atY, 0f, 0f)

  private fun within(offset: Float, size: Float, view: Float): Float {
    val most = ((size - view) / 2).coerceAtLeast(0f)
    return offset.coerceIn(-most, most)
  }

  companion object {
    const val MAX = 8f
    private const val DOUBLE_TAP = 3f
  }
}
