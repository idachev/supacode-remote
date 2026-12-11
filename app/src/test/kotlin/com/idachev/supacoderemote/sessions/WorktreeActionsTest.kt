package com.idachev.supacoderemote.sessions

import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.protocol.ErrorReply
import com.idachev.supacoderemote.protocol.ListReply
import com.idachev.supacoderemote.protocol.ServerMessage
import com.idachev.supacoderemote.protocol.WorktreeDeleteReply
import com.idachev.supacoderemote.protocol.WorktreeDeleteRequest
import com.idachev.supacoderemote.protocol.WorktreesRefreshRequest
import com.idachev.supacoderemote.testing.FakeHostLink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WorktreeActionsTest {

  private val link = FakeHostLink()
  private val notices = Notices()
  private val shown = mutableListOf<String>()
  private val deleted = mutableListOf<String>()
  private var refreshes = 0

  private fun TestScope.actions(): WorktreeActions {
    val actions = WorktreeActions(link, notices, refreshList = { refreshes++ }, scope = backgroundScope)
    backgroundScope.launch { notices.messages.collect { shown += it } }
    backgroundScope.launch { actions.deleted.collect { deleted += it } }
    runCurrent()
    return actions
  }

  private fun TestScope.delete(actions: WorktreeActions, name: String) {
    actions.delete("/w/$name", name)
    runCurrent()
  }

  private fun TestScope.emit(message: ServerMessage) {
    link.messages.tryEmit(message)
    runCurrent()
  }

  @Test
  fun `изтриване - една заявка, Изтривам и после списъкът и затварянето на екраните`() = runTest {
    val a = actions()
    a.delete("/w/x", "x")
    delete(a, "x")
    assertEquals("второто натискане докато чака не праща нищо", WorktreeDeleteRequest(1, "/w/x"), link.sent.single())
    assertEquals(setOf("/w/x"), a.deleting.value)
    emit(WorktreeDeleteReply(1, "/w/x", "r1"))
    assertTrue(a.deleting.value.isEmpty())
    assertEquals(listOf("Изтрих „x“"), shown)
    assertEquals(1, refreshes)
    assertEquals(listOf("/w/x"), deleted)
  }

  @Test
  fun `worktree_dirty - редът остава и съобщението изброява файловете`() = runTest {
    val a = actions()
    delete(a, "x")
    emit(ErrorReply(1, "the worktree has uncommitted changes (1): a.txt", code = ErrorReply.WORKTREE_DIRTY))
    assertTrue(a.deleting.value.isEmpty())
    assertEquals(listOf("Не изтрих „x“: the worktree has uncommitted changes (1): a.txt"), shown)
    assertTrue(deleted.isEmpty())
  }

  @Test
  fun `worktree_timeout, таймаут и нова сесия казват че изходът не е известен`() = runTest {
    val a = actions()
    delete(a, "a")
    emit(ErrorReply(1, "still running", code = ErrorReply.WORKTREE_TIMEOUT))
    delete(a, "b")
    advanceTimeBy(WorktreeActions.DELETE_TIMEOUT_MS + 1)
    runCurrent()
    delete(a, "c")
    link.hostSession.value = 2
    runCurrent()
    assertEquals(List(3) { WorktreeActions.DELETE_UNKNOWN }, shown)
    assertTrue(a.deleting.value.isEmpty())
    assertEquals(3, link.sent.size)
  }

  @Test
  fun `опресняване - list със същото id го приключва, refresh_timeout се казва на български, а без връзка не тръгва`() = runTest {
    val a = actions()
    assertTrue(a.refresh())
    runCurrent()
    assertEquals(WorktreesRefreshRequest(1), link.sent.single())
    assertTrue(a.refreshing.value)
    // Обикновен list (без id или с друго) не е отговорът.
    emit(ListReply(id = null))
    assertTrue(a.refreshing.value)
    emit(ListReply(id = 1, canRefreshWorktrees = true))
    assertFalse(a.refreshing.value)

    a.refresh()
    runCurrent()
    emit(ErrorReply(2, "the refresh is still running", code = ErrorReply.REFRESH_TIMEOUT))
    assertFalse(a.refreshing.value)
    assertEquals(listOf(WorktreeActions.REFRESH_LATER), shown)

    link.hostSession.value = null
    runCurrent()
    assertFalse(a.refresh())
    assertEquals(2, link.sent.size)
  }
}
