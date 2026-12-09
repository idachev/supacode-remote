package com.idachev.supacoderemote

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.idachev.supacoderemote.relay.ConnectionState
import com.idachev.supacoderemote.ui.LocalAppContainer
import com.idachev.supacoderemote.ui.hosts.HostsScreen
import com.idachev.supacoderemote.ui.sessions.SessionsScreen
import com.idachev.supacoderemote.ui.setup.SetupScreen
import com.idachev.supacoderemote.ui.terminal.TerminalScreen
import com.idachev.supacoderemote.ui.worktree.WorktreeScreen

@Composable
fun MainNavigation() {
  val container = LocalAppContainer.current
  val start: NavKey = if (container.settingsStore.settings.value == null) SetupKey() else SessionsKey
  val backStack = rememberNavBackStack(start)
  val snackbar = remember { SnackbarHostState() }
  val connection by container.relay.state.collectAsStateWithLifecycle()

  fun resetTo(key: NavKey) {
    backStack.clear()
    backStack.add(key)
  }

  // „Назад“ от екрана [key] маха само него и само ако е най-горе. Докато екранът излиза с
  // анимация, бутонът му още приема докосвания; второ докосване иначе маха и екрана под
  // него, а празен стек срива NavDisplay.
  fun closeScreen(key: NavKey) {
    if (backStack.size > 1 && backStack.lastOrNull() == key) backStack.removeLastOrNull()
  }

  OpenHostsWhenAsked(backStack)

  // Друг Mac: worktree и терминал в стека са от стария — само „Сесии“ остава. Същият Mac:
  // връзката не се сменя и отвореното под „Mac-ове“ остава.
  fun pickHost(id: String, hostsKey: NavKey) {
    if (id == container.relay.boundHostId.value && backStack.size > 1) return closeScreen(hostsKey)
    container.relay.selectHost(id)
    resetTo(SessionsKey)
  }

  // 401 от relay-а: ключът е грешен, връщаме към „Настройка“ с обяснение.
  LaunchedEffect(connection) {
    if (connection == ConnectionState.Unauthorized && backStack.lastOrNull() !is SetupKey) {
      resetTo(SetupKey(wrongKey = true))
    }
  }

  ShowNotices(snackbar)
  CloseDeletedWorktrees(backStack)
  CloseClosedTabs(backStack)
  OpenTerminalFromNotice(backStack)

  Box(Modifier.fillMaxSize()) {
    NavDisplay(
      backStack = backStack,
      onBack = { if (backStack.size > 1) backStack.removeLastOrNull() },
      // Всеки екран в стека има свой ViewModel; при махане от стека ViewModel-ът се
      // чисти — така терминалът праща `detach`.
      entryDecorators = listOf(
        rememberSaveableStateHolderNavEntryDecorator(),
        rememberViewModelStoreNavEntryDecorator(),
      ),
      entryProvider = entryProvider {
        entry<SetupKey> { key ->
          SetupScreen(
            wrongKey = key.wrongKey,
            canGoBack = backStack.size > 1,
            onBack = { closeScreen(key) },
            onSaved = { resetTo(SessionsKey) },
          )
        }
        entry<SessionsKey> {
          SessionsScreen(
            onOpenWorktree = { repoId, wt -> backStack.add(WorktreeKey(repoId, wt.id, wt.displayName)) },
            onOpenSettings = { backStack.add(SetupKey()) },
            onOpenHosts = { backStack.add(HostsKey) },
            onWorktreeCreated = { reply ->
              // Като от известие: Worktree, после терминалът, за да води „Назад“ към табовете му.
              backStack.add(WorktreeKey(reply.repositoryId, reply.worktreeId, reply.name, created = true))
              val contentId = reply.contentId
              if (contentId != null) {
                backStack.add(TerminalKey(contentId, reply.name))
              } else {
                container.notices.show("Worktree-то „${reply.name}“ е създадено, но първият му таб не се отвори. Отвори „Нов таб“.")
              }
            },
          )
        }
        entry<HostsKey> { key ->
          HostsScreen(
            canGoBack = backStack.size > 1,
            onBack = { closeScreen(key) },
            onPick = { id -> pickHost(id, key) },
          )
        }
        entry<WorktreeKey> { key ->
          WorktreeScreen(
            key = key,
            onBack = { closeScreen(key) },
            onOpenTab = { tab -> backStack.add(TerminalKey(tab.contentId, tab.title ?: "Таб")) },
          )
        }
        entry<TerminalKey> { key ->
          TerminalScreen(key = key, onBack = { closeScreen(key) })
        }
      },
    )
    SnackbarHost(
      hostState = snackbar,
      // Горе, под лентата: долу е полето за писане на терминала.
      modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp),
    ) { data -> SwipeableSnackbar(data) }
  }
}

/**
 * [Notices] в snackbar-а: `showSnackbar` чака, докато съобщението изчезне, затова излизат едно след
 * друго. Срокът е наш, а не `Short` / `Long`: те са 4 s и 10 s, а настройките за достъпност на
 * Android ги удължават още — кратко потвърждение би закривало горната част на екрана.
 */
@Composable
private fun ShowNotices(snackbar: SnackbarHostState) {
  val container = LocalAppContainer.current
  LaunchedEffect(Unit) {
    container.notices.messages.collect { message ->
      // Прекъснат `showSnackbar` маха съобщението.
      withTimeoutOrNull(noticeMillis(message)) {
        snackbar.showSnackbar(message, duration = SnackbarDuration.Indefinite)
      }
    }
  }
}

/** Дълъг текст (напр. `worktree_dirty` с файловете) стои по-дълго, за да се прочете. */
private fun noticeMillis(message: String): Long = if (message.length > LONG_NOTICE_CHARS) 6_000L else 2_500L

private const val LONG_NOTICE_CHARS = 120

/** Snackbar, който се маха с плъзгане настрани, без да чака срока. */
@Composable
private fun SwipeableSnackbar(data: SnackbarData) {
  // Нов state за всяко съобщение: иначе следващото би тръгнало вече плъзнато.
  key(data) {
    val state = rememberSwipeToDismissBoxState()
    LaunchedEffect(state.currentValue) {
      if (state.currentValue != SwipeToDismissBoxValue.Settled) data.dismiss()
    }
    SwipeToDismissBox(state = state, backgroundContent = {}) { Snackbar(data) }
  }
}

/** Изтрит worktree (ЗД13): екранът му и терминалите над него се затварят — към списъка. */
@Composable
private fun CloseDeletedWorktrees(backStack: MutableList<NavKey>) {
  val container = LocalAppContainer.current
  LaunchedEffect(Unit) {
    container.worktreeActions.deleted.collect { backStack.closeWorktree(it) }
  }
}

/**
 * Затворен от телефона таб: маха се само екранът му, а терминалът излиза от пула. Отворен над него екран (напр. „Mac-ове“, докато
 * чака отговор) остава. Терминалът никога не е на дъното на стека.
 */
@Composable
private fun CloseClosedTabs(backStack: MutableList<NavKey>) {
  val container = LocalAppContainer.current
  LaunchedEffect(Unit) {
    container.tabActions.closed.collect { contentId ->
      backStack.removeAll { it is TerminalKey && it.contentId == contentId }
      container.terminalPool.forget(contentId)
    }
  }
}

/** Маха worktree-то [worktreeId] и всичко над него; „Сесии“ на дъното остава. */
private fun MutableList<NavKey>.closeWorktree(worktreeId: String) {
  val at = indexOfFirst { it is WorktreeKey && it.worktreeId == worktreeId }
  if (at > 0) while (size > at) removeAt(lastIndex)
}

/**
 * Докоснато известие: Сесии → Worktree → Терминал, за да води „Назад“ натам, откъдето
 * потребителят би стигнал до таба и сам.
 */
@Composable
private fun OpenTerminalFromNotice(backStack: MutableList<NavKey>) {
  val container = LocalAppContainer.current
  val openRequest by container.openTerminalRequests.collectAsStateWithLifecycle()
  LaunchedEffect(openRequest) {
    val request = openRequest ?: return@LaunchedEffect
    container.openTerminalRequests.value = null
    if (container.settingsStore.settings.value == null) return@LaunchedEffect
    // Известие от друг Mac (АН6): първо към него, после терминалът — той прави attach с новата сесия.
    if (request.hostId.isNotEmpty() && request.hostId != container.relay.boundHostId.value) {
      container.relay.selectHost(request.hostId)
    }
    backStack.clear()
    backStack.add(SessionsKey)
    if (request.worktreeId.isNotEmpty()) {
      backStack.add(WorktreeKey(request.repositoryId, request.worktreeId, request.worktreeName))
    }
    backStack.add(TerminalKey(request.contentId, request.tabTitle))
  }
}

/**
 * Relay-ят казва, че потребителят трябва да избере Mac (АН2): „Mac-ове“ веднъж на всяко
 * поискване. Не над „Настройка“ — там се чака, докато тя се затвори. Поискано, докато екранът не
 * се е виждал, и вече решено (напр. автоматичен избор) — нищо.
 */
@Composable
private fun OpenHostsWhenAsked(backStack: MutableList<NavKey>) {
  val container = LocalAppContainer.current
  val pickRequests by container.relay.hostPickRequests.collectAsStateWithLifecycle()
  val top = backStack.lastOrNull()
  LaunchedEffect(pickRequests, top) {
    if (pickRequests <= container.handledHostPicks || top is SetupKey) return@LaunchedEffect
    container.handledHostPicks = pickRequests
    if (top !is HostsKey && container.relay.hostPickPending.value) backStack.add(HostsKey)
  }
}
