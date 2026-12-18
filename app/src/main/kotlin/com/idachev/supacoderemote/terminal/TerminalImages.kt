package com.idachev.supacoderemote.terminal

/**
 * Картинките от изхода на терминалите (миниатюрите на Claude Code). Mac-ът ги праща само веднъж: нов
 * attach носи клетките им без данните. Затова живеят тук, с пула, а не със страницата на таба — тя
 * може да е пусната и създадена наново. Само на главната нишка.
 */
class TerminalImages(private val capBytes: Long = CAP_BYTES, private val perTerminal: Int = PER_TERMINAL) {

  /** [version] се сменя само с данните: по нея се познава какво вече има страницата, без да се държи PNG-то. */
  data class Stored(val image: KittyEvent.Image, val version: Long)

  private data class Key(val contentId: String, val id: Long)

  private var lastVersion = 0L

  /** По ред на идване: над тавана излизат най-старите. */
  private val images = LinkedHashMap<Key, Stored>()

  fun accept(contentId: String, event: KittyEvent) {
    val key = Key(contentId, event.id)
    when (event) {
      is KittyEvent.Image -> {
        val same = images.remove(key)?.takeIf { it.image.png == event.png }
        images[key] = Stored(event, same?.version ?: ++lastVersion)
        evict(contentId)
      }
      is KittyEvent.Placement -> images[key]?.let { images[key] = it.copy(image = it.image.copy(cols = event.cols, rows = event.rows)) }
      is KittyEvent.Delete -> images.remove(key)
    }
  }

  private fun evict(contentId: String) {
    while (images.keys.count { it.contentId == contentId } > perTerminal) images.remove(images.keys.first { it.contentId == contentId })
    while (images.size > 1 && images.values.sumOf { it.image.png.length.toLong() } > capBytes) images.remove(images.keys.first())
  }

  /** Картинките на терминала по id, най-старата първа. */
  fun of(contentId: String): Map<Long, Stored> =
    images.entries.filter { it.key.contentId == contentId }.associate { it.key.id to it.value }

  fun contentIds(): Set<String> = images.keys.mapTo(LinkedHashSet()) { it.contentId }

  /** Табът е затворен. */
  fun forget(contentId: String) {
    images.keys.removeAll { it.contentId == contentId }
  }

  /** Недостиг на памет: остават само картинките на [contentIds]. */
  fun retainOnly(contentIds: Set<String>) {
    images.keys.retainAll { it.contentId in contentIds }
  }

  fun clear() = images.clear()

  companion object {
    /** Миниатюра на Claude Code е 50–100 KB. */
    const val CAP_BYTES = 16L * 1024 * 1024

    /** Толкова декодирани картинки държи и страницата на таба, и най-много още толкова изтрити, които се виждат. */
    const val PER_TERMINAL = 24
  }
}
