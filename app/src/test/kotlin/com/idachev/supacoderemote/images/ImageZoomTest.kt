package com.idachev.supacoderemote.images

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageZoomTest {

  // Снимка 3:4 на екран 400 × 1000: по ширина е 400 × 533.
  private val zoom = ImageZoom(viewWidth = 400f, viewHeight = 1000f, imageWidth = 400f, imageHeight = 1600f / 3)

  private fun assertPlace(message: String, scale: Float, x: Float, y: Float, actual: ImageZoom) {
    assertEquals("$message: мащаб", scale, actual.scale, 0.01f)
    assertEquals("$message: x", x, actual.x, 0.5f)
    assertEquals("$message: y", y, actual.y, 0.5f)
  }

  @Test
  fun `мястото под пръстите стои, а картинката не излиза от краищата си`() {
    assertPlace("без уголемяване не се мести", 1f, 0f, 0f, zoom.by(1f, 200f, 500f, 50f, 50f))
    // Пръстите са на 100 px вдясно от средата: при 3 пъти средата отива 200 px наляво.
    assertPlace("към пръстите", 3f, -200f, 0f, zoom.by(3f, 300f, 500f, 0f, 0f))
    assertPlace("до краищата", 3f, 400f, 300f, zoom.by(3f, 200f, 500f, 0f, 0f).by(1f, 0f, 0f, 9000f, 9000f))
    assertPlace("до 8 пъти", ImageZoom.MAX, 0f, 0f, zoom.by(100f, 200f, 500f, 0f, 0f))
    assertPlace("не под цялата", 1f, 0f, 0f, zoom.by(3f, 300f, 500f, 0f, 0f).by(0.01f, 0f, 0f, 0f, 0f))
  }

  @Test
  fun `друга картинка на същото място запазва уголемяването, в нейните краища`() {
    val atEdge = zoom.by(3f, 200f, 500f, 0f, 0f).by(1f, 0f, 0f, 9000f, 9000f)
    assertPlace("по-ниска", 3f, 400f, 100f, atEdge.withImage(400f, 400f))
  }

  @Test
  fun `двоен тап уголемява към мястото и връща цялата`() {
    val near = zoom.toggled(300f, 500f)
    assertPlace("уголемена", 3f, -200f, 0f, near)
    assertPlace("цялата", 1f, 0f, 0f, near.toggled(10f, 10f))
  }
}
