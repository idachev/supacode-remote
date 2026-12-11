package com.idachev.supacoderemote.sessions

import androidx.lifecycle.ViewModelStore
import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.Repository
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.WorktreeNewReply
import com.idachev.supacoderemote.protocol.WorktreeNewRequest
import com.idachev.supacoderemote.terminal.GridSize
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NewWorktreeViewModelTest {

  private val dispatcher = StandardTestDispatcher().also { Dispatchers.setMain(it) }
  private val repo = Repository("r1", "supacode", canCreateWorktree = true)
  private val link = FakeHostLink()
  private val notices = Notices()
  private val shown = mutableListOf<String>()
  private val created = mutableListOf<WorktreeNewReply>()
  private var refreshes = 0
  private val store = ViewModelStore()
  private val vm =
    NewWorktreeViewModel(link, notices, refresh = { refreshes++ }, timeoutMs = 320_000, startGrid = { GridSize(90, 30) })
      .also {
        store.put("vm", it)
        it.setVisible(true)
      }

  private val reply = WorktreeNewReply(1, "r1", "/w/feature-x", "feature-x", "t1", "c1")

  @After
  fun tearDown() {
    store.clear()
    Dispatchers.resetMain()
  }

  private fun TestScope.collect() {
    backgroundScope.launch {
      vm.created.collect { reply ->
        if (reply != null) {
          created += reply
          vm.consumeCreated()
        }
      }
    }
    backgroundScope.launch { notices.messages.collect { shown += it } }
    runCurrent()
  }

  private fun TestScope.create() {
    vm.create(existing = listOf("main"))
    runCurrent()
  }

  private fun TestScope.startCreating(name: String = " feature-x ") {
    vm.open(repo)
    vm.setName(name)
    create()
  }

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  private fun assertError(expected: String) {
    val dialog = vm.dialog.value!!
    assertEquals(expected, dialog.error)
    assertFalse(dialog.pending)
  }

  @Test
  fun `име с подсказка не тръгва`() = runTest(dispatcher) {
    startCreating("Main")
    startCreating("")
    assertTrue(link.sent.isEmpty())
  }

  @Test
  fun `успех праща името без интервали и размера и отваря първия таб`() = runTest(dispatcher) {
    collect()
    startCreating()
    assertEquals(WorktreeNewRequest(1, "r1", "feature-x", 90, 30), link.sent.last())
    assertTrue(vm.dialog.value!!.pending)
    emit(reply)
    assertNull(vm.dialog.value)
    assertEquals(listOf("c1"), created.map { it.contentId })
    assertEquals(1, refreshes)
  }

  @Test
  fun `отказ и неизвестен изход остават в диалога с името, а закъснелият успех опреснява списъка`() = runTest(dispatcher) {
    collect()
    startCreating()
    emit(ErrorReply(1, "Branch name already exists: Choose another", code = "worktree_failed"))
    assertError("Branch name already exists: Choose another")
    assertEquals(" feature-x ", vm.dialog.value!!.name)
    assertTrue("нищо в snackbar-а", shown.isEmpty())

    create()
    emit(ErrorReply(2, "still running", code = ErrorReply.WORKTREE_TIMEOUT))
    assertError(NewWorktreeViewModel.UNKNOWN_OUTCOME)

    create()
    advanceTimeBy(320_001)
    runCurrent()
    assertError(NewWorktreeViewModel.UNKNOWN_OUTCOME)
    emit(reply.copy(id = 3))
    assertEquals(1, refreshes)
    assertTrue(created.isEmpty())
  }

  @Test
  fun `нова сесия с host-а - отговорът няма да дойде и нов опит няма`() = runTest(dispatcher) {
    collect()
    startCreating()
    link.hostSession.value = null
    runCurrent()
    assertEquals(NewWorktreeViewModel.UNKNOWN_OUTCOME, vm.dialog.value!!.error)
    link.hostSession.value = 2
    runCurrent()
    assertEquals(1, link.sent.size)
    // Закъснял отговор от старата връзка не отваря нищо.
    emit(reply)
    assertTrue(created.isEmpty())
  }

  @Test
  fun `затворен диалог - Mac-ът продължава, успехът опреснява, отказът е в snackbar-а`() = runTest(dispatcher) {
    fun startAndDismiss(name: String) {
      startCreating(name)
      vm.dismiss()
      assertNull(vm.dialog.value)
    }
    collect()
    startAndDismiss("feature-x")
    emit(reply)
    assertTrue(created.isEmpty())
    assertEquals(1, refreshes)

    startAndDismiss("other")
    emit(ErrorReply(2, "a worktree with this branch is already being created", code = "worktree_busy"))
    startAndDismiss("slow")
    emit(ErrorReply(3, "worktree creation is still running on the Mac", code = ErrorReply.WORKTREE_TIMEOUT))
    assertEquals(
      listOf(
        "Worktree-то „feature-x“ е създадено",
        "a worktree with this branch is already being created",
        NewWorktreeViewModel.UNKNOWN_OUTCOME,
      ),
      shown,
    )
  }

  @Test
  fun `напуснати Сесии докато чака - успехът не прехвърля в терминала после`() = runTest(dispatcher) {
    collect()
    startCreating()
    vm.setVisible(false)
    assertNull(vm.dialog.value)
    emit(reply)
    vm.setVisible(true)
    runCurrent()
    assertTrue(created.isEmpty())
    assertEquals(1, refreshes)
  }

  @Test
  fun `без връзка заявката не тръгва и диалогът го казва`() = runTest(dispatcher) {
    link.up = false
    startCreating()
    assertError("Няма връзка — не е изпратено")
  }
}
