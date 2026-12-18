package com.idachev.supacoderemote.ui.terminal

import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.TransferableContent
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.idachev.supacoderemote.images.AndroidImageReducer
import com.idachev.supacoderemote.images.ImageDraft
import com.idachev.supacoderemote.images.ImageSource
import com.idachev.supacoderemote.images.ImagesState
import com.idachev.supacoderemote.images.UriImage
import com.idachev.supacoderemote.terminal.TerminalViewModel
import com.idachev.supacoderemote.terminal.TextDiff

/**
 * Полето за ред: в една рамка са миниатюрите на картинките, които чакат „Прати“, и текстът. Приема
 * картинки от clipboard-а и от клавиатурата.
 */
@Composable
internal fun LineField(vm: TerminalViewModel, field: TextFieldState, focus: FocusRequester, modifier: Modifier = Modifier) {
  val images by vm.images.collectAsStateWithLifecycle()
  val interactions = remember { MutableInteractionSource() }
  val focused by interactions.collectIsFocusedAsState()
  val colors = MaterialTheme.colorScheme
  val shape = OutlinedTextFieldDefaults.shape
  Column(modifier.border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outline, shape).clip(shape)) {
    if (images.drafts.isNotEmpty()) DraftImages(images, onRemove = vm::removeImage)
    LineText(vm, field, interactions, modifier = Modifier.focusRequester(focus))
  }
}

/** Самият текст, без рамка: тя е на [LineField], за да обхване и миниатюрите. */
@Composable
private fun LineText(vm: TerminalViewModel, field: TextFieldState, interactions: MutableInteractionSource, modifier: Modifier) {
  val state by vm.state.collectAsStateWithLifecycle()
  val images by vm.images.collectAsStateWithLifecycle()
  OutlinedTextField(
    state = field,
    // Текст, променен по средата на пращането, не би стигнал до Mac-а, а полето се чисти после.
    readOnly = images.sendingField,
    inputTransformation = remember(vm) { stickyCtrl(vm) },
    placeholder = { Text(if (state.ctrlSticky) "Ctrl + буква…" else "Текст за терминала") },
    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
    interactionSource = interactions,
    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color.Transparent, unfocusedBorderColor = Color.Transparent),
    modifier = modifier.fillMaxWidth().receiveImages(vm::addImages).testTag("terminal-input"),
  )
}

/** При лепкав Ctrl следващата буква отива като control код, а не в полето. */
private fun stickyCtrl(vm: TerminalViewModel) = InputTransformation {
  if (!vm.state.value.ctrlSticky) return@InputTransformation
  val ch = TextDiff.insertedChar(originalText.toString(), asCharSequence().toString())
  if (ch != null && vm.consumeCtrl(ch)) revertAllChanges()
}

/** Картинките отиват при [onImages]; другото (текстът) се връща и се поставя в полето както винаги. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.receiveImages(onImages: (List<ImageSource>) -> Unit): Modifier {
  if (!AndroidImageReducer.supported) return this
  val listener = remember(onImages) { ReceiveContentListener { content -> takeImages(content, onImages) } }
  return contentReceiver(listener)
}

@OptIn(ExperimentalFoundationApi::class)
private fun takeImages(content: TransferableContent, onImages: (List<ImageSource>) -> Unit): TransferableContent? {
  if (!content.hasMediaType(MediaType.Image)) return content
  val images = mutableListOf<ImageSource>()
  val rest = content.consume { item ->
    val uri = item.uri
    if (uri == null || item.text != null) return@consume false
    // Правото за четене от клавиатурата е в `content` и живее, докато някой го държи.
    images += UriImage(uri, permission = content)
    true
  }
  if (images.isNotEmpty()) onImages(images)
  return rest
}

@Composable
private fun DraftImages(images: ImagesState, onRemove: (Int) -> Unit) {
  Column(
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 8.dp),
  ) {
    Row(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.horizontalScroll(rememberScrollState()).testTag("draft-images"),
    ) {
      images.drafts.forEach { draft -> DraftThumbnail(draft, removable = !images.sendingField, onRemove = { onRemove(draft.id) }) }
    }
    images.drafts.firstNotNullOfOrNull { it.message }?.let {
      Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
  }
}

@Composable
private fun DraftThumbnail(draft: ImageDraft, removable: Boolean, onRemove: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val shape = RoundedCornerShape(8.dp)
  val frame = if (draft.message != null) colors.error else colors.outlineVariant
  Box(Modifier.size(64.dp).clip(shape).background(colors.surfaceVariant).border(1.dp, frame, shape)) {
    val thumbnail = remember(draft.jpeg) { draft.jpeg?.let(::thumbnailOf) }
    if (thumbnail != null) {
      val alpha = if (draft.status == ImageDraft.Status.SENDING) 0.5f else 1f
      Image(thumbnail, "Картинка в полето", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().alpha(alpha))
    }
    if (draft.status == ImageDraft.Status.PREPARING || draft.status == ImageDraft.Status.SENDING) {
      CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp).align(Alignment.Center))
    }
    if (removable) RemoveButton(onRemove, Modifier.align(Alignment.TopEnd))
  }
}

@Composable
private fun RemoveButton(onClick: () -> Unit, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  // Мястото за докосване е по-голямо от кръгчето: миниатюрата е малка.
  Box(
    contentAlignment = Alignment.TopEnd,
    modifier = modifier.size(36.dp).clickable(role = Role.Button, onClickLabel = "Махни картинката", onClick = onClick)
      .testTag("draft-remove"),
  ) {
    Icon(
      TerminalIcons.CloseTab,
      contentDescription = "Махни картинката",
      tint = colors.onSurface,
      modifier = Modifier.padding(2.dp).size(20.dp).background(colors.surface.copy(alpha = 0.8f), CircleShape).padding(2.dp),
    )
  }
}

/** Декодира се само колкото за миниатюрата: картинката е до 2048 px. */
private fun thumbnailOf(jpeg: ByteArray): ImageBitmap? {
  val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
  options.inSampleSize = (minOf(options.outWidth, options.outHeight) / THUMBNAIL_PX).coerceAtLeast(1)
  options.inJustDecodeBounds = false
  return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)?.asImageBitmap()
}

/** 64 dp при най-гъстите екрани. */
private const val THUMBNAIL_PX = 224
