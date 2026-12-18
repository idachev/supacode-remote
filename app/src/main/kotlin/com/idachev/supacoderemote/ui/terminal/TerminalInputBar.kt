package com.idachev.supacoderemote.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.idachev.supacoderemote.images.AndroidImageReducer
import com.idachev.supacoderemote.protocol.Caps
import com.idachev.supacoderemote.protocol.Tab
import com.idachev.supacoderemote.protocol.TerminalKeys
import com.idachev.supacoderemote.sessions.findTab
import com.idachev.supacoderemote.terminal.LiveKeys
import com.idachev.supacoderemote.terminal.TerminalViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.idachev.supacoderemote.ui.LocalAppContainer

/** Полето за писане под терминала: предложенията, редът с клавиши и полето за ред или „Живи клавиши“. */
@Composable
internal fun InputBar(
  vm: TerminalViewModel,
  /** Расте при всяко разпъване с бутона: полето (или „Живи клавиши“) взема фокуса. */
  focusRequest: Int,
  /** Прибира полето и клавиатурата; текстът в полето остава. */
  onCollapse: () -> Unit,
  /** Текстът в полето за ред; държи го екранът, за да оцелее прибирането. */
  field: TextFieldState,
  /** Отваря галерията. */
  onPickImages: () -> Unit,
  ctrlSticky: Boolean,
  liveKeys: Boolean,
  suggesting: Boolean,
  suggestions: List<String>,
  modifier: Modifier = Modifier,
) {
  // Паметта за думата в процес живее с екрана; самото View — само докато режимът е включен.
  val liveKeysInput = remember { LiveKeys(vm::sendLive) }
  var liveView by remember { mutableStateOf<LiveKeysView?>(null) }
  val fieldFocus = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current

  // Разпънато с бутона: курсорът в полето и клавиатурата отворена, без второ докосване.
  LaunchedEffect(focusRequest) {
    if (focusRequest == 0) return@LaunchedEffect
    // Полето е добавено в този кадър; фокусът хваща едва след layout-а.
    withFrameNanos { }
    if (liveKeys) {
      liveView?.let { view -> view.post { view.showKeyboard() } }
    } else {
      fieldFocus.requestFocus()
      keyboard?.show()
    }
  }

  LiveKeysFocusEffects(liveKeys, liveView, fieldFocus)

  Column(
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(6.dp),
  ) {
    if (suggestions.isNotEmpty()) {
      SuggestionsRow(
        suggestions,
        onPick = { s ->
          if (vm.canEditLine()) {
            // Предложението е за поправяне преди изпращане — значи в полето за ред.
            vm.setLiveKeys(false)
            field.setTextAndPlaceCursorAtEnd(s)
          }
        },
        onClear = vm::clearSuggestions,
      )
    }
    KeyRow(vm, ctrlSticky, liveKeys, suggesting, onPickImages = onPickImages, onCollapse = onCollapse)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      if (liveKeys) {
        LiveKeysArea(
          keys = liveKeysInput,
          vm = vm,
          ctrlSticky = ctrlSticky,
          onView = { liveView = it },
          modifier = Modifier.weight(1f),
        )
      } else {
        LineField(vm, field, fieldFocus, modifier = Modifier.weight(1f))
      }
      if (!liveKeys) {
        Button(
          onClick = { if (vm.sendLine(field.text.toString())) field.clearText() },
          contentPadding = PaddingValues(horizontal = 12.dp),
          modifier = Modifier.height(40.dp).testTag("terminal-send"),
        ) { Text("Прати") }
      }
    }
  }
}

/**
 * Фокусът при превключване на „Живи клавиши“. Включени: клавиатурата пише в невидимото поле, а не
 * в полето за ред. Изключени: без фокус в полето клавиатурата остава вързана към махнатото невидимо
 * поле и не пише никъде — затова полето го взема, но само при превключване, не при първото показване.
 */
@Composable
private fun LiveKeysFocusEffects(liveKeys: Boolean, liveView: LiveKeysView?, fieldFocus: FocusRequester) {
  val focusManager = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(liveKeys, liveView) {
    val view = liveView ?: return@LaunchedEffect
    if (!liveKeys) return@LaunchedEffect
    focusManager.clearFocus()
    // След layout-а, иначе requestFocus на току-що добавено View понякога не хваща.
    view.post { view.showKeyboard() }
  }
  var wasLiveKeys by remember { mutableStateOf(liveKeys) }
  LaunchedEffect(liveKeys) {
    val switchedOff = wasLiveKeys && !liveKeys
    wasLiveKeys = liveKeys
    if (!switchedOff) return@LaunchedEffect
    // Полето е добавено в този кадър; фокусът хваща едва след layout-а.
    withFrameNanos { }
    fieldFocus.requestFocus()
    keyboard?.show()
  }
}

/** Предложенията от Mac-а над реда с клавиши; [onPick] само пълни полето. */
@Composable
private fun SuggestionsRow(suggestions: List<String>, onPick: (String) -> Unit, onClear: () -> Unit) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("suggestions"),
  ) {
    suggestions.forEach { s ->
      // Предложението само пълни полето. Праща се едва със „Прати“.
      SuggestionChip(
        onClick = { onPick(s) },
        label = { Text(s, fontFamily = FontFamily.Monospace, maxLines = 1) },
      )
    }
    TextButton(onClick = onClear) { Text("✕") }
  }
}

/**
 * Редовете с клавиши. Основният държи честите клавиши; „⋯“ показва втори ред с по-рядките, за да
 * е основният къс. Втори ред, а не падащо меню: менюто се затваря след всеки тап, а ^W или
 * „История ↑“ се натискат по много пъти и се задържат.
 */
@Composable
private fun KeyRow(
  vm: TerminalViewModel,
  ctrlSticky: Boolean,
  liveKeys: Boolean,
  suggesting: Boolean,
  onPickImages: () -> Unit,
  onCollapse: () -> Unit,
) {
  val settings = LocalAppContainer.current.settingsStore
  val moreKeys by settings.moreKeys.collectAsStateWithLifecycle()
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    KeyRowLine(tag = "key-row") {
      MainKeys(vm, ctrlSticky, liveKeys, onCollapse)
      KeyButton("⋯", highlighted = moreKeys, tag = "more-keys") { settings.setMoreKeys(!moreKeys) }
      ImageButton(vm, onClick = onPickImages)
      // В реда с клавиши, а не под „Прати“: там собственикът го натискаше вместо „Прати“.
      SuggestButton(suggesting, onClick = vm::suggest)
      CloseTabButton(vm.contentId)
    }
    if (moreKeys) KeyRowLine(tag = "more-key-row") { MoreKeys(vm) }
  }
}

/** Един ред с клавиши; превърта се настрани, ако не влиза в екрана. */
@Composable
private fun KeyRowLine(tag: String, content: @Composable () -> Unit) {
  Row(
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag(tag),
  ) { content() }
}

/**
 * Честите клавиши: прибиране, „Живи клавиши“, стрелките, Esc, Tab (довършването), Ctrl, ^C, ^L и
 * Enter. Най-ползваните
 * са най-вляво, за да се виждат и когато редът не влиза в екрана.
 */
@Composable
private fun MainKeys(vm: TerminalViewModel, ctrlSticky: Boolean, liveKeys: Boolean, onCollapse: () -> Unit) {
  // Прибирането е тук, а не плаващо над терминала: в ниско място бутонът би покрил ▲ ▼.
  FilledTonalIconButton(onClick = onCollapse, modifier = Modifier.size(36.dp).testTag("input-collapse")) {
    Icon(TerminalIcons.KeyboardHide, contentDescription = "Скрий полето за писане")
  }
  KeyIconButton(TerminalIcons.LiveKeys, "Живи клавиши", highlighted = liveKeys, tag = "live-keys") {
    vm.setLiveKeys(!liveKeys)
  }
  KeyButton("↑") { vm.sendKey(TerminalKeys.UP) }
  KeyButton("↓") { vm.sendKey(TerminalKeys.DOWN) }
  KeyButton("←") { vm.sendKey(TerminalKeys.LEFT) }
  KeyButton("→") { vm.sendKey(TerminalKeys.RIGHT) }
  KeyButton("Esc") { vm.sendKey(TerminalKeys.ESC) }
  KeyButton("Tab") { vm.sendKey(TerminalKeys.TAB) }
  KeyButton("Ctrl", highlighted = ctrlSticky) { vm.toggleCtrl() }
  KeyButton("^C") { vm.sendKey(TerminalKeys.CTRL_C) }
  KeyButton("^L") { vm.sendKey(TerminalKeys.CTRL_L) }
  KeyButton("⏎") { vm.sendKey(TerminalKeys.ENTER) }
}

/**
 * По-рядките клавиши, по групи: историята на командите, триене в реда, екран, Claude Code,
 * страници към програмата, историята на телефона, знаци. ^D е последен: в празен shell той затваря таба.
 */
@Composable
private fun MoreKeys(vm: TerminalViewModel) {
  KeyButton("^R") { vm.sendKey(TerminalKeys.CTRL_R) }
  KeyButton("^P") { vm.sendKey(TerminalKeys.CTRL_P) }
  KeyButton("^N") { vm.sendKey(TerminalKeys.CTRL_N) }
  KeyButton("^U") { vm.sendKey(TerminalKeys.CTRL_U) }
  KeyButton("^W") { vm.sendKey(TerminalKeys.CTRL_W) }
  KeyButton("^K") { vm.sendKey(TerminalKeys.CTRL_K) }
  KeyButton("Изчисти", tag = "clear-terminal") { vm.clearTerminal() }
  KeyButton("^X") { vm.sendKey(TerminalKeys.CTRL_X) }
  KeyButton("PgUp") { vm.sendKey(TerminalKeys.PAGE_UP) }
  KeyButton("PgDn") { vm.sendKey(TerminalKeys.PAGE_DOWN) }
  KeyButton("Home") { vm.sendKey(TerminalKeys.HOME) }
  KeyButton("End") { vm.sendKey(TerminalKeys.END) }
  // Историята на телефона (xterm.js), за shell; PgUp, PgDn, Home и End преди нея са за програмата.
  // Повтарят, докато се държат, както ▲ ▼: историята се превърта с много страници.
  RepeatKeyChip("История ↑", tag = "history-up") { vm.scrollHistory(-1) }
  RepeatKeyChip("История ↓", tag = "history-down") { vm.scrollHistory(1) }
  KeyButton("Долу", tag = "history-bottom") { vm.scrollToBottom() }
  KeyButton("!") { vm.sendKey("!") }
  KeyButton("/") { vm.sendKey("/") }
  KeyButton("^D") { vm.sendKey(TerminalKeys.CTRL_D) }
}

/**
 * „Предложи“ с иконата за AI: предложенията само пълнят полето за ред, нищо не се праща само.
 * Докато Mac-ът мисли, на мястото на иконата се върти индикатор.
 */
@Composable
private fun SuggestButton(suggesting: Boolean, onClick: () -> Unit) {
  OutlinedIconButton(
    onClick = onClick,
    enabled = !suggesting,
    modifier = Modifier.size(36.dp).testTag("terminal-suggest"),
  ) {
    if (suggesting) {
      CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
    } else {
      Icon(TerminalIcons.Suggest, contentDescription = "Предложи")
    }
  }
}

/** „Картинка“ от галерията; само ако Mac-ът разбира `image.paste` и в таба може да се пише. */
@Composable
private fun ImageButton(vm: TerminalViewModel, onClick: () -> Unit) {
  val container = LocalAppContainer.current
  val images by vm.images.collectAsStateWithLifecycle()
  val caps by container.relay.hostCaps.collectAsStateWithLifecycle()
  val repos by container.sessions.repos.collectAsStateWithLifecycle()
  if (!AndroidImageReducer.supported || caps?.contains(Caps.IMAGE_PASTE) != true) return
  if (repos.findTab(vm.contentId)?.readOnly == true) return
  OutlinedIconButton(onClick = onClick, enabled = !images.sending, modifier = Modifier.size(36.dp).testTag("terminal-image")) {
    Icon(TerminalIcons.Image, contentDescription = "Картинка")
  }
}

/**
 * „Затвори таба“ (⌘W на Mac-а), най-вдясно, за да не се натисне случайно. Само ако Mac-ът разбира
 * `tab.close` и табът е в списъка (там е id-то му). Пита винаги: затварянето спира и програмата в
 * таба, а отмяна няма.
 */
@Composable
private fun CloseTabButton(contentId: String) {
  val container = LocalAppContainer.current
  val caps by container.relay.hostCaps.collectAsStateWithLifecycle()
  val repos by container.sessions.repos.collectAsStateWithLifecycle()
  if (caps?.contains(Caps.TAB_CLOSE) != true) return
  val tab = repos.findTab(contentId) ?: return
  var asking by remember { mutableStateOf(false) }
  FilledTonalIconButton(onClick = { asking = true }, modifier = Modifier.size(36.dp).testTag("terminal-close-tab")) {
    Icon(TerminalIcons.CloseTab, contentDescription = "Затвори таба")
  }
  if (asking) CloseTabDialog(tab, onDismiss = { asking = false })
}

/** Въпросът преди затваряне; при зает таб казва, че програмата ще спре. */
@Composable
private fun CloseTabDialog(tab: Tab, onDismiss: () -> Unit) {
  val tabActions = LocalAppContainer.current.tabActions
  val title = tab.title?.ifBlank { null } ?: "Таб"
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Да затворя ли таба „$title“?") },
    text = { Text(if (tab.isBusy) "В таба работи програма. Тя ще спре на Mac-а." else "Табът се затваря и на Mac-а.") },
    confirmButton = {
      TextButton(
        onClick = {
          onDismiss()
          tabActions.close(tab.id, tab.contentId, title)
        },
        modifier = Modifier.testTag("terminal-close-tab-confirm"),
      ) { Text("Затвори") }
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Отказ") } },
  )
}

/**
 * Мястото на полето за ред при „Живи клавиши“: невидимото [LiveKeysView] върху надпис.
 * Докосване показва клавиатурата отново, ако е била скрита.
 */
@Composable
private fun LiveKeysArea(
  keys: LiveKeys,
  vm: TerminalViewModel,
  ctrlSticky: Boolean,
  onView: (LiveKeysView?) -> Unit,
  modifier: Modifier = Modifier,
) {
  Box(
    contentAlignment = Alignment.CenterStart,
    modifier = modifier
      .height(56.dp)
      .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
      .padding(horizontal = 12.dp),
  ) {
    Text(
      if (ctrlSticky) "Ctrl + буква…" else "Живи клавиши: всеки знак отива веднага",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    AndroidView(
      factory = { context ->
        LiveKeysView(context, keys, onImages = if (AndroidImageReducer.supported) vm::addImages else null).apply {
          setOnClickListener { showKeyboard() }
          onView(this)
        }
      },
      // Режимът е изключен: клавиатурата се скрива с полето, за да не пише в нищото.
      onRelease = { view ->
        view.hideKeyboard()
        onView(null)
      },
      modifier = Modifier.matchParentSize().testTag("live-keys-input"),
    )
  }
}

@Composable
private fun KeyButton(label: String, highlighted: Boolean = false, tag: String = "key-$label", onClick: () -> Unit) {
  val colors = if (highlighted) {
    ButtonDefaults.filledTonalButtonColors(
      containerColor = MaterialTheme.colorScheme.primary,
      contentColor = MaterialTheme.colorScheme.onPrimary,
    )
  } else {
    ButtonDefaults.filledTonalButtonColors()
  }
  FilledTonalButton(
    onClick = onClick,
    colors = colors,
    contentPadding = PaddingValues(horizontal = 10.dp),
    modifier = Modifier.height(36.dp).testTag(tag),
  ) { Text(label, fontFamily = FontFamily.Monospace) }
}

/** Клавиш с икона вместо надпис; [highlighted] е включеното състояние, както при Ctrl. */
@Composable
private fun KeyIconButton(
  icon: ImageVector,
  description: String,
  highlighted: Boolean,
  tag: String,
  onClick: () -> Unit,
) {
  val colors = if (highlighted) {
    IconButtonDefaults.filledTonalIconButtonColors(
      containerColor = MaterialTheme.colorScheme.primary,
      contentColor = MaterialTheme.colorScheme.onPrimary,
    )
  } else {
    IconButtonDefaults.filledTonalIconButtonColors()
  }
  FilledTonalIconButton(onClick = onClick, colors = colors, modifier = Modifier.size(36.dp).testTag(tag)) {
    Icon(icon, contentDescription = description)
  }
}

/**
 * На вид като [KeyButton], но повтаря, докато се държи ([repeatPress]). Не е `Button`:
 * неговото докосване би дало второ действие освен това на [repeatPress]. Само за превъртане
 * на историята — клавиш, повторен към агента, би бил много клавиши наведнъж.
 */
@Composable
private fun RepeatKeyChip(label: String, tag: String, onFire: () -> Unit) {
  Surface(
    shape = ButtonDefaults.filledTonalShape,
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier = Modifier
      .height(36.dp)
      .clip(ButtonDefaults.filledTonalShape)
      .testTag(tag)
      .repeatPress(description = label, onFire = onFire),
  ) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxHeight().padding(horizontal = 10.dp)) {
      Text(label, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelLarge)
    }
  }
}
