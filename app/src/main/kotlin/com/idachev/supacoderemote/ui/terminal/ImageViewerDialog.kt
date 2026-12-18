package com.idachev.supacoderemote.ui.terminal

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.idachev.supacoderemote.images.ImageZoom
import com.idachev.supacoderemote.terminal.ViewedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Картинка от терминала на цял екран: два пръста и двоен тап уголемяват, „Назад“ и „×“ затварят. */
@Composable
fun ImageViewerDialog(viewed: ViewedImage, onDismiss: () -> Unit) {
  val bitmap by rememberDecoded(viewed.image)
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    Box(Modifier.fillMaxSize().background(Color.Black).testTag("image-viewer")) {
      bitmap?.let { ZoomableImage(it) }
      Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp)) {
        CloseButton(Modifier.align(Alignment.TopEnd).testTag("image-viewer-close"), onDismiss)
        if (viewed.kind == ViewedImage.Kind.THUMBNAIL) SmallCopyNote(Modifier.align(Alignment.BottomCenter))
      }
    }
  }
}

/** Старата остава, докато новата се декодира: екранът не мига в черно. */
@Composable
private fun rememberDecoded(image: ByteArray): State<ImageBitmap?> = produceState<ImageBitmap?>(null, image) {
  value = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(image, 0, image.size)?.asImageBitmap() } ?: value
}

@Composable
private fun SmallCopyNote(modifier: Modifier) {
  Text(
    "Това е малкото копие от терминала. Голямата картинка не е намерена на телефона.",
    color = Color.White,
    style = MaterialTheme.typography.labelMedium,
    modifier = modifier.background(CaptionBackground, RoundedCornerShape(8.dp)).padding(8.dp),
  )
}

@Composable
private fun CloseButton(modifier: Modifier, onClick: () -> Unit) {
  TextButton(onClick = onClick, modifier = modifier.background(CaptionBackground, RoundedCornerShape(24.dp))) {
    Text("×", color = Color.White, style = MaterialTheme.typography.titleLarge)
  }
}

@Composable
private fun ZoomableImage(bitmap: ImageBitmap) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val viewWidth = constraints.maxWidth.toFloat()
    val viewHeight = constraints.maxHeight.toFloat()
    val fit = minOf(viewWidth / bitmap.width, viewHeight / bitmap.height)
    var zoom by remember(viewWidth, viewHeight) {
      mutableStateOf(ImageZoom(viewWidth, viewHeight, bitmap.width * fit, bitmap.height * fit))
    }
    // Голямата картинка на мястото на малката не връща уголемяването в началото.
    LaunchedEffect(bitmap, fit) { zoom = zoom.withImage(bitmap.width * fit, bitmap.height * fit) }
    Image(
      bitmap = bitmap,
      contentDescription = "Картинка от терминала",
      contentScale = ContentScale.Fit,
      filterQuality = FilterQuality.Medium,
      modifier = Modifier
        .fillMaxSize()
        .zoomGestures(constraints) { change -> zoom = zoom.change() }
        .graphicsLayer {
          scaleX = zoom.scale
          scaleY = zoom.scale
          translationX = zoom.x
          translationY = zoom.y
        },
    )
  }
}

/** Два пръста и двоен тап. [view] е мястото, за което е [onZoom]: с друго място жестът почва наново. */
private fun Modifier.zoomGestures(view: Constraints, onZoom: (ImageZoom.() -> ImageZoom) -> Unit): Modifier = this
  .pointerInput(view) { detectTransformGestures { at, move, factor, _ -> onZoom { by(factor, at.x, at.y, move.x, move.y) } } }
  .pointerInput(view) { detectTapGestures(onDoubleTap = { onZoom { toggled(it.x, it.y) } }) }

private val CaptionBackground = Color.Black.copy(alpha = 0.6f)
