package com.idachev.supacoderemote.images

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs

class OriginalFinderTest {

  private val pictures = mutableMapOf<ByteArray, Pixels>()
  private val finder = OriginalFinder(EmptyCoroutineContext) { pictures[it] }
  private var lastByte = 0

  /** Картинка [width] × [height] с цвят по място; x и y са от 0 до 1. */
  private fun picture(width: Int, height: Int, gray: (x: Double, y: Double) -> Int): ByteArray {
    val argb = IntArray(width * height) { i ->
      val value = gray((i % width + 0.5) / width, (i / width + 0.5) / height)
      (0xFF shl 24) or (value shl 16) or (value shl 8) or value
    }
    return byteArrayOf((++lastByte).toByte()).also { pictures[it] = Pixels(width, height, argb, width, height) }
  }

  private val ramp = { x: Double, y: Double -> ((x + y) * 100).toInt() }

  /** Същото с тъмно петно долу вдясно: 1/16 от страната. */
  private val rampWithSpot = { x: Double, y: Double -> if (x > 0.9375 && y > 0.9375) 0 else ramp(x, y) }

  @Test
  fun `намира пратената картинка по съдържанието, не по реда`() = runTest {
    val thumbnail = picture(222, 296, ramp)
    val original = picture(600, 800, ramp)
    assertSame(original, finder.find(thumbnail, listOf(picture(600, 800, rampWithSpot), original, picture(600, 800) { _, _ -> 90 })))
  }

  @Test
  fun `малка разлика, други пропорции и нечетима картинка не са съвпадение`() = runTest {
    val thumbnail = picture(222, 296, ramp)
    assertNull("петно", finder.find(thumbnail, listOf(picture(600, 800, rampWithSpot))))
    assertNull("по-широка", finder.find(thumbnail, listOf(picture(620, 800, ramp))))
    assertNull("завъртяна", finder.find(thumbnail, listOf(picture(800, 600, ramp))))
    assertNull("нечетима", finder.find(thumbnail, listOf(byteArrayOf(99))))
    assertNull("нечетимо копие", finder.find(byteArrayOf(98), listOf(picture(600, 800, ramp))))
  }

  @Test
  fun `дребна промяна, колкото отметка в снимка на екран, е друга картинка`() = runTest {
    val page = { _: Double, _: Double -> 250 }
    // Мястото спрямо границите на блокчетата не бива да има значение; 0,5 е точно на граница.
    val places = listOf(0.5, 0.505, 0.51)
    for ((middleX, middleY) in places.flatMap { x -> places.map { y -> x to y } }) {
      val withCheck = { x: Double, y: Double -> if (abs(x - middleX) < 0.005 && abs(y - middleY) < 0.00375) 0 else 250 }
      assertNull("петно около $middleX, $middleY", finder.find(picture(222, 296, page), listOf(picture(600, 800, withCheck))))
    }
  }

  @Test
  fun `отменено търсене не чете останалите картинки`() = runTest {
    val read = mutableListOf<ByteArray>()
    lateinit var search: Job
    val stopping = OriginalFinder(EmptyCoroutineContext) {
      read += it
      search.cancel()
      Pixels(1, 1, intArrayOf(0), 1, 1)
    }
    search = launch { stopping.find(byteArrayOf(1), List(5) { byteArrayOf(2) }) }
    search.join()
    assertEquals("само малкото копие", 1, read.size)
  }

  @Test
  fun `две различни картинки, които не се отличават в копието, значи несигурно`() = runTest {
    val thumbnail = picture(222, 296, ramp)
    val almostSame = picture(600, 800) { x, y -> ramp(x, y) + 3 }
    assertNull(finder.find(thumbnail, listOf(picture(600, 800, ramp), almostSame)))
  }
}
