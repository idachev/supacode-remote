package com.idachev.supacoderemote.terminal

/**
 * С колко знака мести ◀ ▶ в лентата за маркиране. Кратко натискане е точно с един знак, а
 * при по-дълго задържане крачката става [FAST] знака, за да не се чака при дълъг текст.
 */
object SelectionStep {
  /**
   * От това повторение нататък (броено от 0 — самото натискане) крачката е [FAST]. Повторенията
   * идват на 400 ms, после на всеки 150 ms, затова 12-ото е около 2 s задържане.
   */
  const val FAST_AFTER = 12

  const val FAST = 10

  fun of(fireIndex: Int): Int = if (fireIndex >= FAST_AFTER) FAST else 1
}
