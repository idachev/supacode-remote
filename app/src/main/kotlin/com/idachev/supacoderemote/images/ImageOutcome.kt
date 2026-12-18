package com.idachev.supacoderemote.images

/** Какво стана с една картинка. */
sealed interface ImageOutcome {
  /** Пътят ѝ е написан в терминала. */
  data object Accepted : ImageOutcome

  /** Не е стигнала. [shown] — съобщението вече е в snackbar-а (грешките на Mac-а ги показва `AppContainer`). */
  data class Refused(val message: String, val shown: Boolean = false) : ImageOutcome

  /** Тръгнала е, но потвърждение няма: може и да е стигнала. */
  data object Unknown : ImageOutcome {
    const val MESSAGE = "Не знам дали картинката е стигнала: Mac-ът не потвърди. Виж терминала, преди да я пратиш пак"
  }
}
