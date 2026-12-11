package com.idachev.supacoderemote.sessions

import com.idachev.supacoderemote.protocol.Repository
import com.idachev.supacoderemote.protocol.Worktree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Същите примери като `web/test/worktree-name.test.mjs`. */
class WorktreeNameTest {

  @Test
  fun `добро име няма подсказка, а при лошо тя казва какво не е наред`() {
    // Интервалите около името не пречат, а кирилицата е по 2 байта.
    for (good in listOf("feature/x-1", "  fix-bug  ", "поправка", "a".repeat(200))) assertNull(good, WorktreeName.hint(good))
    listOf(
      "" to "^Напиши име на branch$",
      "   " to "^Напиши име на branch$",
      "a b" to "^Без интервали в името$",
      "a\tb" to "^Без интервали в името$",
      "-x" to "„-“",
      "a..b" to "„\\.\\.“",
      "a~b" to "^Без знаците", "a^b" to "^Без знаците", "a:b" to "^Без знаците", "a?b" to "^Без знаците",
      "a*b" to "^Без знаците", "a[b" to "^Без знаците", "a\\b" to "^Без знаците",
      "a/" to "завършва",
      "a.lock" to "завършва",
      "a".repeat(201) to "200 байта",
      "я".repeat(101) to "200 байта",
      "Feature-X" to "^Вече има",
    ).forEach { (name, pattern) ->
      val hint = WorktreeName.hint(name, existing = listOf("feature-x"))
      assertTrue("$name: $hint", hint!!.contains(Regex(pattern)))
    }
    assertNull(WorktreeName.hint("feature-y", listOf("feature-x")))
  }

  @Test
  fun `имената са от пълния списък на repository-то`() {
    val repos = listOf(
      Repository("r1", "r1", worktrees = listOf(Worktree("w1", "main", branch = "main"), Worktree("w2", "wt", branch = "feat/wt"))),
      Repository("r2", "r2", worktrees = listOf(Worktree("w3", "other"))),
    )
    assertEquals(listOf("main", "main", "wt", "feat/wt"), WorktreeName.existing(repos, "r1"))
    assertEquals(emptyList<String>(), WorktreeName.existing(repos, "nope"))
    assertEquals(emptyList<String>(), WorktreeName.existing(null, "r1"))
  }
}
