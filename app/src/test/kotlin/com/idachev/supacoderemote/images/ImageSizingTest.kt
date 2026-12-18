package com.idachev.supacoderemote.images

import com.idachev.supacoderemote.images.ImageSizing.ENCODINGS
import com.idachev.supacoderemote.images.ImageSizing.Encoding
import com.idachev.supacoderemote.images.ImageSizing.MAX_BYTES
import com.idachev.supacoderemote.images.ImageSizing.Size
import com.idachev.supacoderemote.images.ImageSizing.TARGET_BYTES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Същите случаи са в `web/test/image-sizing.test.mjs`. */
class ImageSizingTest {

  @Test
  fun `дългата страна става най-много толкова, а малка картинка не се уголемява`() {
    val cases = mapOf(
      Size(4000, 3000) to Size(2048, 1536),
      Size(3000, 4000) to Size(1536, 2048),
      Size(2048, 100) to Size(2048, 100),
      Size(640, 480) to Size(640, 480),
      // Много тясна картинка не бива да остане без пиксели.
      Size(10_000, 2) to Size(2048, 1),
    )
    cases.forEach { (from, to) -> assertEquals("$from", to, ImageSizing.fitWithin(from.width, from.height, 2048)) }
  }

  /** Размерът на избраното кодиране и опитите до него; всяка стъпка дава следващия от [sizes]. */
  private fun encode(vararg sizes: Int): Pair<Int?, List<Encoding>> {
    val tried = mutableListOf<Encoding>()
    val chosen = ImageSizing.encodeWithin {
      tried += it
      ByteArray(sizes[minOf(tried.size, sizes.size) - 1])
    }
    return chosen?.size to tried
  }

  @Test
  fun `взема се първото кодиране до целта, после най-малкото до тавана, а над тавана - нищо`() {
    assertEquals(TARGET_BYTES to ENCODINGS.take(1), encode(TARGET_BYTES))
    assertEquals(900_000 to ENCODINGS.take(3), encode(3_000_000, 2_000_000, 900_000))
    assertEquals(MAX_BYTES to ENCODINGS, encode(5_000_000, MAX_BYTES))
    assertNull(encode(MAX_BYTES + 1).first)
  }
}
