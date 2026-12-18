package com.idachev.supacoderemote.images

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Картинка зад `content://` адрес. [permission] е обектът, с който върви правото за четене: живее, докато е тук. */
class UriImage(val uri: Uri, val permission: Any? = null) : ImageSource

/**
 * Картинката става JPEG за Mac-а. Само с `ImageDecoder`: той сам завърта по EXIF, чете HEIC и
 * декодира направо в малкия размер. Рисува се наново върху бял фон: JPEG няма прозрачност, а така
 * отпадат и метаданните, и HDR слоят.
 */
class AndroidImageReducer(private val resolver: ContentResolver) : ImageReducer {

  override suspend fun reduce(source: ImageSource): ReducedImage? {
    if (!supported || source !is UriImage) return null
    return withContext(Dispatchers.Default) {
      try {
        val bitmap = decode(source.uri)
        ImageSizing.encodeWithin { jpeg(bitmap, it) }?.let(::ReducedImage)
      } catch (e: IOException) {
        unreadable(e)
      } catch (e: RuntimeException) {
        // Картинката идва от чуждо приложение: изтекло право или грешка в него не бива да ни спре.
        unreadable(e)
      }
    }
  }

  /** Само видът на грешката: съобщението ѝ може да носи името на файла. */
  private fun unreadable(error: Exception): ReducedImage? {
    Log.w("ImageReducer", "картинката не се чете, error_type: ${error.javaClass.simpleName}")
    return null
  }

  @RequiresApi(Build.VERSION_CODES.P)
  private fun decode(uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
      val size = ImageSizing.fitWithin(info.size.width, info.size.height, ImageSizing.ENCODINGS.first().maxSide)
      decoder.setTargetSize(size.width, size.height)
      // Hardware bitmap не се рисува върху обикновен canvas.
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

  private fun jpeg(bitmap: Bitmap, encoding: ImageSizing.Encoding): ByteArray {
    val size = ImageSizing.fitWithin(bitmap.width, bitmap.height, encoding.maxSide)
    val page = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    Canvas(page).apply {
      drawColor(Color.WHITE)
      drawBitmap(bitmap, null, Rect(0, 0, size.width, size.height), Paint(Paint.FILTER_BITMAP_FLAG))
    }
    return ByteArrayOutputStream().use { out ->
      page.compress(Bitmap.CompressFormat.JPEG, encoding.quality, out)
      out.toByteArray()
    }
  }

  companion object {
    /** Android 9: оттам е `ImageDecoder`. По-стар телефон няма бутон и paste на картинки. */
    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.P)
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
  }
}
