package com.idachev.supacoderemote.terminal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idachev.supacoderemote.Notices
import com.idachev.supacoderemote.images.OriginalFinder
import com.idachev.supacoderemote.protocol.TerminalBytes
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Картинката на цял екран; [image] е PNG или JPEG. */
class ViewedImage(val image: ByteArray, val kind: Kind) {
  enum class Kind {
    /** Малкото копие от терминала, докато се търси голямата. */
    SEARCHING,
    THUMBNAIL,

    /** Картинката, както е пратена от този телефон. */
    ORIGINAL,
  }
}

/** Докосната миниатюра в терминала: първо малкото копие, после голямата картинка, ако е пратена от този телефон. */
class ImageViewerViewModel(
  private val notices: Notices,
  private val finder: OriginalFinder,
  /** Картинките, пратени от телефона към този терминал. */
  private val sent: () -> List<ByteArray>,
) : ViewModel() {

  private val _viewed = MutableStateFlow<ViewedImage?>(null)
  val viewed: StateFlow<ViewedImage?> = _viewed.asStateFlow()

  private var search: Job? = null

  /** [b64] е миниатюрата от страницата; празно — данните ѝ ги няма. */
  fun onTap(b64: String) {
    if (b64.isEmpty()) {
      notices.show(NO_DATA)
      return
    }
    val thumbnail = TerminalBytes.decode(b64)
    _viewed.value = ViewedImage(thumbnail, ViewedImage.Kind.SEARCHING)
    search?.cancel()
    search = viewModelScope.launch {
      val original = finder.find(thumbnail, sent())
      _viewed.value = if (original == null) {
        ViewedImage(thumbnail, ViewedImage.Kind.THUMBNAIL)
      } else {
        ViewedImage(original, ViewedImage.Kind.ORIGINAL)
      }
    }
  }

  fun close() {
    search?.cancel()
    _viewed.value = null
  }

  companion object {
    const val NO_DATA = "Картинката я няма на телефона — най-често е пратена, преди той да се закачи"
  }
}
