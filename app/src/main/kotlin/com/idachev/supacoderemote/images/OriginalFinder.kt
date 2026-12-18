package com.idachev.supacoderemote.images

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

/** Пикселите [argb] ([width] × [height]) на картинка; истинският ѝ размер е [fullWidth] × [fullHeight]. */
class Pixels(val width: Int, val height: Int, val argb: IntArray, val fullWidth: Int, val fullHeight: Int)

fun interface PixelReader {
  /** `null` — картинката не се чете. */
  suspend fun read(image: ByteArray): Pixels?
}

/**
 * Намира коя от пратените картинки е показана като миниатюра в терминала. Грешна картинка е по-лоша от
 * размазана, затова при съмнение отговорът е „няма“.
 */
class OriginalFinder(private val context: CoroutineContext = Dispatchers.Default, private val reader: PixelReader) {

  suspend fun find(thumbnail: ByteArray, sent: List<ByteArray>): ByteArray? = withContext(context) {
    val small = reader.read(thumbnail) ?: return@withContext null
    val blocks = blockColors(small)
    sent.filter { candidate ->
      // Затворен екран: четенето на картинка само не спира.
      ensureActive()
      val large = reader.read(candidate)
      large != null && sameShape(small, large) && largestDifference(blocks, blockColors(large)) <= MAX_DIFFERENCE
    }.singleOrNull()
  }

  private fun sameShape(small: Pixels, large: Pixels): Boolean {
    val height = small.fullWidth.toDouble() * large.fullHeight / large.fullWidth
    return abs(height - small.fullHeight) <= MAX_SHAPE_DIFFERENCE_PX
  }

  /** В най-различното блокче, а не средно: две снимки на същия екран се различават само на едно място. */
  private fun largestDifference(a: DoubleArray, b: DoubleArray): Double = a.indices.maxOf { abs(a[it] - b[it]) }

  /**
   * Средният цвят на [GRID] × [GRID] блокчета: един и същ за копия с различен размер. И на същите, отместени с
   * половин блокче по всяка ос: дребна разлика на границата между две иначе би се разделила между тях.
   */
  private fun blockColors(pixels: Pixels): DoubleArray {
    val columns = SHIFTS.map { blocks(pixels.width, it) }
    val rows = SHIFTS.map { blocks(pixels.height, it) }
    return columns.flatMap { x -> rows.map { y -> blockColors(pixels, x, y) } }.reduce(DoubleArray::plus)
  }

  private fun blockColors(pixels: Pixels, columns: List<List<Part>>, rows: List<List<Part>>): DoubleArray {
    return DoubleArray(rows.size * columns.size * CHANNEL_SHIFTS.size) { i ->
      val block = i / CHANNEL_SHIFTS.size
      mean(pixels, columns[block % columns.size], rows[block / columns.size], CHANNEL_SHIFTS[i % CHANNEL_SHIFTS.size])
    }
  }

  private fun mean(pixels: Pixels, columns: List<Part>, rows: List<Part>, shift: Int): Double {
    var sum = 0.0
    for (row in rows) {
      for (column in columns) {
        val value = (pixels.argb[row.index * pixels.width + column.index] shr shift) and 0xFF
        sum += value * row.weight * column.weight
      }
    }
    return sum / (rows.sumOf { it.weight } * columns.sumOf { it.weight })
  }

  /** Пиксел [index] и каква част от него е в блокчето: границите им не съвпадат с тези на пикселите. */
  private class Part(val index: Int, val weight: Double)

  private fun blocks(size: Int, shift: Double): List<List<Part>> = List(if (shift > 0) GRID - 1 else GRID) { block ->
    val start = (block + shift) * size / GRID
    val end = (block + shift + 1) * size / GRID
    (start.toInt() until size).map { Part(it, minOf(it + 1.0, end) - maxOf(it.toDouble(), start)) }.takeWhile { it.weight > 0 }
  }

  private companion object {
    /** По-едри блокчета скриват дребна разлика, а в по-ситни пречи самото смаляване. */
    const val GRID = 48
    val SHIFTS = listOf(0.0, 0.5)
    val CHANNEL_SHIFTS = intArrayOf(16, 8, 0)

    /** От 255. Миниатюра на Claude Code е до 7 от своята картинка; петно от 10 px в снимка от 1600 px — над 20. */
    const val MAX_DIFFERENCE = 12.0

    /** Размерът на миниатюрата е закръглен до цели пиксели. */
    const val MAX_SHAPE_DIFFERENCE_PX = 2.0
  }
}
