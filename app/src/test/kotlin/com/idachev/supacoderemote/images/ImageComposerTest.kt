package com.idachev.supacoderemote.images

import com.idachev.supacoderemote.images.ImageDraft.Status
import com.idachev.supacoderemote.images.ImagesState.Progress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Същите случаи са в `web/test/image-composer.test.mjs`. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImageComposerTest {

  private data class Source(val name: String) : ImageSource

  private val shown = mutableListOf<String>()
  private val sent = mutableListOf<String>()
  private var reply = CompletableDeferred<ImageOutcome>()
  private var lines = 0

  /** Картинката „a“ става JPEG с байтовете на „a“; „?“ не се чете. */
  private fun TestScope.composer(reducer: ImageReducer = ImageReducer { reduced(it) }) = ImageComposer(
    backgroundScope,
    reducer,
    paste = { image ->
      sent += image.jpeg.decodeToString()
      reply = CompletableDeferred()
      reply.await()
    },
    notify = shown::add,
  )

  private fun reduced(source: ImageSource): ReducedImage? =
    (source as Source).name.takeIf { it != "?" }?.let { ReducedImage(it.encodeToByteArray()) }

  private fun sources(names: String) = names.map { Source(it.toString()) }

  private fun TestScope.answer(outcome: ImageOutcome = ImageOutcome.Accepted) {
    reply.complete(outcome)
    runCurrent()
  }

  private fun ImageComposer.drafts() = state.value.drafts.map { it.jpeg?.decodeToString() to it.status }

  private fun TestScope.sendField(composer: ImageComposer) {
    composer.sendDrafts { lines++ }
    runCurrent()
  }

  private val refused = ImageOutcome.Refused("the image could not be saved on the Mac", shown = true)

  // ---- в полето ----

  @Test
  fun `картинките в полето чакат, после тръгват една по една, излизат от полето и след тях е редът`() = runTest {
    val c = composer()
    c.addDrafts(sources("abx"))
    runCurrent()
    assertEquals(listOf("a" to Status.READY, "b" to Status.READY, "x" to Status.READY), c.drafts())
    c.removeDraft(c.state.value.drafts.last().id)
    assertTrue(sent.isEmpty())

    sendField(c)
    assertEquals(listOf("a"), sent)
    assertEquals(Progress(1, 2), c.state.value.progress)
    assertTrue(c.state.value.sendingField)
    sendField(c)
    assertEquals("второ „Прати“, докато първото тече", listOf("a"), sent)
    answer()
    assertEquals(listOf("b" to Status.SENDING), c.drafts())
    assertEquals(0, lines)
    answer()
    assertEquals(listOf("a", "b"), sent)
    assertEquals(1, lines)
    assertEquals(ImagesState(), c.state.value)
  }

  @Test
  fun `провалена картинка и следващите остават, редът не тръгва, а ново пращане не повтаря приетата`() = runTest {
    val c = composer()
    c.addDrafts(sources("abc"))
    sendField(c)
    answer()
    answer(refused)
    assertEquals(listOf("b" to Status.FAILED, "c" to Status.READY), c.drafts())
    assertEquals(refused.message, c.state.value.drafts.first().message)
    assertEquals("грешката на Mac-а вече е в snackbar-а", emptyList<String>(), shown)
    assertEquals(0, lines)
    assertFalse(c.state.value.sending)

    sendField(c)
    assertNull(c.state.value.drafts.first().message)
    answer(ImageOutcome.Unknown)
    assertEquals(Status.UNKNOWN, c.state.value.drafts.first().status)
    assertEquals(ImageOutcome.Unknown.MESSAGE, c.state.value.drafts.first().message)
    assertEquals("за неизвестната вече е казано", 1, c.remaining)
    assertEquals("полето може да е прибрано", listOf(ImageOutcome.Unknown.MESSAGE), shown)
    sendField(c)
    answer()
    answer()
    assertEquals(listOf("a", "b", "b", "b", "c"), sent)
    assertEquals(1, lines)
  }

  @Test
  fun `„Прати“ изчаква смаляването, а нечетима картинка остава и спира реда, докато не бъде махната`() = runTest {
    val ready = CompletableDeferred<ReducedImage?>()
    val slow = composer { ready.await() }
    slow.addDrafts(sources("a"))
    sendField(slow)
    assertTrue(sent.isEmpty())
    ready.complete(ReducedImage("a".encodeToByteArray()))
    runCurrent()
    assertEquals(listOf("a"), sent)
    assertEquals(listOf("a" to Status.SENDING), slow.drafts())
    answer()
    assertEquals(1, lines)

    val bad = CompletableDeferred<ReducedImage?>()
    val unreadable = composer { bad.await() }
    unreadable.addDrafts(sources("?"))
    sendField(unreadable)
    bad.complete(null)
    runCurrent()
    assertEquals(listOf(ImageComposer.UNREADABLE), shown)
    assertEquals(listOf(null to Status.FAILED), unreadable.drafts())
    sendField(unreadable)
    assertEquals("редът не тръгва без нея", 1, lines)
    assertEquals(ImageComposer.UNREADABLE, unreadable.state.value.drafts.single().message)
    unreadable.removeDraft(unreadable.state.value.drafts.single().id)
    sendField(unreadable)
    assertEquals(2, lines)
  }

  @Test
  fun `картинките се смаляват една по една - голяма снимка заема десетки MB`() = runTest {
    val running = mutableListOf<CompletableDeferred<ReducedImage?>>()
    val c = composer { CompletableDeferred<ReducedImage?>().also(running::add).await() }
    c.addDrafts(sources("ab"))
    runCurrent()
    assertEquals(1, running.size)
    running[0].complete(ReducedImage("a".encodeToByteArray()))
    runCurrent()
    assertEquals(2, running.size)
    running[1].complete(ReducedImage("b".encodeToByteArray()))
    runCurrent()
    assertEquals(listOf("a" to Status.READY, "b" to Status.READY), c.drafts())
  }

  // ---- веднага ----

  @Test
  fun `картинка при „Живи клавиши“ тръгва веднага, след вече чакащите, а полето не се пипа`() = runTest {
    val c = composer()
    c.addDrafts(sources("f"))
    c.sendNow(sources("ab"))
    runCurrent()
    assertEquals(Progress(1, 2), c.state.value.progress)
    assertFalse(c.state.value.sendingField)
    c.sendNow(sources("c"))
    assertEquals("пътуващата, две от опашката и една в полето", 4, c.remaining)
    answer()
    assertEquals(Progress(2, 3), c.state.value.progress)
    answer()
    answer()
    assertEquals(listOf("a", "b", "c"), sent)
    assertFalse(c.state.value.sending)

    // Поставена, докато полето се праща: след него.
    sendField(c)
    c.sendNow(sources("d"))
    answer()
    assertEquals(1, lines)
    assertEquals("d", sent.last())
    answer()
    assertEquals(0, c.remaining)
  }

  @Test
  fun `при провал на картинка, пратена веднага, следващите спират, а грешката на Mac-а не се повтаря`() = runTest {
    val c = composer()
    c.sendNow(sources("abc"))
    runCurrent()
    answer(refused)
    assertEquals(listOf("a"), sent)
    assertEquals(listOf("Неизпратени остават: 2"), shown)
    assertFalse(c.state.value.sending)

    shown.clear()
    c.sendNow(sources("ab"))
    runCurrent()
    answer(ImageOutcome.Unknown)
    assertEquals(listOf("${ImageOutcome.Unknown.MESSAGE}. Неизпратени остават: 1"), shown)

    shown.clear()
    c.sendNow(sources("?"))
    runCurrent()
    assertEquals(listOf(ImageComposer.UNREADABLE), shown)
  }
}
