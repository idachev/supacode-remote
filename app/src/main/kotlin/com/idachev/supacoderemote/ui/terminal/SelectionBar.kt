package com.idachev.supacoderemote.ui.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.idachev.supacoderemote.terminal.SelectionStep
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Лентата за маркиране: стои в Compose над WebView-то, а не в страницата, затова е с един
 * и същ размер при всеки pinch zoom. ◀ ▶ местят началото или края с една клетка (задържане
 * повтаря, а след около 2 s — по 10 знака, [SelectionStep]), така че маркираното се
 * нагласява точно и без zoom. „Копирай“ взема точно показаното. Лентата и бутоните са
 * полупрозрачни, за да се вижда маркираното под тях.
 */
@Composable
fun SelectionBar(
  onMoveStart: (Int) -> Unit,
  onMoveEnd: (Int) -> Unit,
  onCopy: () -> Unit,
  onCancel: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    shape = RoundedCornerShape(16.dp),
    // Без сянка: под полупрозрачна лента тя би затъмнила текста, който трябва да се вижда.
    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = BAR_ALPHA),
    border = BorderStroke(OUTLINE_WIDTH, OutlineColor),
    modifier = modifier.testTag("selection-bar"),
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier.padding(10.dp),
    ) {
      Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        SelectionEnd(
          label = "Начало",
          what = "началото",
          tag = "sel-start",
          onMove = onMoveStart,
        )
        SelectionEnd(
          label = "Край",
          what = "края",
          tag = "sel-end",
          onMove = onMoveEnd,
        )
      }
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("sel-cancel")) { Text("Отказ") }
        Button(
          onClick = onCopy,
          colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = BUTTON_ALPHA),
          ),
          modifier = Modifier.testTag("sel-copy"),
        ) { Text("Копирай") }
      }
    }
  }
}

/** Един край на маркираното: надпис и ◀ ▶ под него. */
@Composable
private fun SelectionEnd(label: String, what: String, tag: String, onMove: (Int) -> Unit) {
  Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      SelectionStepButton("◀", "Премести $what наляво", "$tag-left") { fireIndex -> onMove(-SelectionStep.of(fireIndex)) }
      SelectionStepButton("▶", "Премести $what надясно", "$tag-right") { fireIndex -> onMove(SelectionStep.of(fireIndex)) }
    }
  }
}

@Composable
private fun SelectionStepButton(symbol: String, description: String, tag: String, onFire: (fireIndex: Int) -> Unit) {
  Box(
    contentAlignment = Alignment.Center,
    modifier = Modifier
      .size(width = 56.dp, height = 44.dp)
      .floatingOutline(RoundedCornerShape(12.dp))
      .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = BUTTON_ALPHA), RoundedCornerShape(12.dp))
      .testTag(tag)
      .repeatPressCounted(description, onFire),
  ) {
    Text(symbol, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
  }
}

/**
 * Натискане, което се повтаря, докато се държи: първо веднъж, после след
 * [REPEAT_FIRST_MS] на всеки [REPEAT_MS]. За TalkBack е обикновен бутон с [description].
 */
@Composable
fun Modifier.repeatPress(description: String?, onFire: () -> Unit): Modifier =
  repeatPressCounted(description) { onFire() }

/**
 * Като [repeatPress], но [onFire] получава поредния номер в задържането: 0 за самото натискане
 * (и за TalkBack), после 1, 2 … за повторенията. Така бутонът може да ускори при дълго задържане.
 */
@Composable
private fun Modifier.repeatPressCounted(description: String?, onFire: (fireIndex: Int) -> Unit): Modifier {
  val currentOnFire by rememberUpdatedState(onFire)
  return this
    .semantics {
      role = Role.Button
      if (description != null) contentDescription = description
      onClick { currentOnFire(0); true }
    }
    .pointerInput(Unit) {
      coroutineScope {
        awaitEachGesture {
          awaitFirstDown()
          currentOnFire(0)
          val repeat = launch {
            delay(REPEAT_FIRST_MS)
            var fireIndex = 1
            while (true) {
              currentOnFire(fireIndex++)
              delay(REPEAT_MS)
            }
          }
          waitForUpOrCancellation()
          repeat.cancel()
        }
      }
    }
}

private const val REPEAT_FIRST_MS = 400L
private const val REPEAT_MS = 150L

/**
 * Тъмен контур за полупрозрачните бутони върху терминала: върху светъл текст те иначе бледнеят
 * и се губят, а върху тъмния фон контурът не пречи. Слага се преди `alpha`, за да е плътен.
 */
fun Modifier.floatingOutline(shape: Shape): Modifier = border(OUTLINE_WIDTH, OutlineColor, shape)

private val OUTLINE_WIDTH = 2.5.dp
private val OutlineColor = Color.Black.copy(alpha = 0.6f)

/** Колко се вижда фонът на лентата и бутоните: под тях остава видимо маркираното. */
private const val BAR_ALPHA = 0.45f
private const val BUTTON_ALPHA = 0.7f
