package com.idachev.supacoderemote.terminal

import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.images.OriginalFinder
import com.idachev.supacoderemote.images.Pixels
import com.idachev.supacoderemote.protocol.TerminalBytes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class ImageViewerViewModelTest {

  private val dispatcher = StandardTestDispatcher().also { Dispatchers.setMain(it) }
  private val notices = Notices()
  private val decoding = CompletableDeferred<Unit>()
  private val finder = OriginalFinder(EmptyCoroutineContext) {
    decoding.await()
    Pixels(1, 1, intArrayOf(it[0] * 50), 1, 1)
  }
  private var sent = listOf<ByteArray>()
  private val vm = ImageViewerViewModel(notices, finder) { sent }
  private val thumbnail = byteArrayOf(1)

  @After
  fun tearDown() = Dispatchers.resetMain()

  private fun tap() = vm.onTap(TerminalBytes.encode(thumbnail))

  @Test
  fun `първо е малкото копие, после пратената картинка го заменя`() = runTest(dispatcher) {
    val original = byteArrayOf(1, 7)
    sent = listOf(byteArrayOf(3), original)
    tap()
    runCurrent()
    val first = vm.viewed.value!!
    assertArrayEquals(thumbnail, first.image)
    assertEquals(ViewedImage.Kind.SEARCHING, first.kind)
    decoding.complete(Unit)
    runCurrent()
    assertSame(original, vm.viewed.value!!.image)
    assertEquals(ViewedImage.Kind.ORIGINAL, vm.viewed.value!!.kind)
  }

  @Test
  fun `без съвпадение остава малкото копие, а затворената не се отваря пак`() = runTest(dispatcher) {
    tap()
    runCurrent()
    vm.close()
    assertNull(vm.viewed.value)
    decoding.complete(Unit)
    runCurrent()
    assertNull("затворена по време на търсенето", vm.viewed.value)
    tap()
    runCurrent()
    assertEquals(ViewedImage.Kind.THUMBNAIL, vm.viewed.value!!.kind)
    assertArrayEquals(thumbnail, vm.viewed.value!!.image)
  }

  @Test
  fun `втори тап, докато първото търсене чака, показва само втората картинка`() = runTest(dispatcher) {
    sent = listOf(byteArrayOf(1, 7))
    tap()
    runCurrent()
    val second = byteArrayOf(3)
    vm.onTap(TerminalBytes.encode(second))
    decoding.complete(Unit)
    runCurrent()
    assertArrayEquals(second, vm.viewed.value!!.image)
  }

  @Test
  fun `картинка без данни не се отваря, а съобщение казва защо`() = runTest(dispatcher) {
    val shown = mutableListOf<String>()
    backgroundScope.launch { notices.messages.collect { shown += it } }
    runCurrent()
    vm.onTap("")
    runCurrent()
    assertNull(vm.viewed.value)
    assertEquals(listOf(ImageViewerViewModel.NO_DATA), shown)
  }
}
