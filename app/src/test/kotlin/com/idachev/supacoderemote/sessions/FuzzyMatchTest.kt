package com.idachev.supacoderemote.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyMatchTest {

  @Test
  fun `две грешки от четвъртата буква нататък, а дотогава — точно`() {
    assertEquals(listOf(0, 0, 0, 0, 2, 2), listOf("", "a", "ab", "abc", "abcd", "abcdefghijkl").map(FuzzyMatch::allowedErrors))
  }

  private fun assertMatches(maxErrors: Int, vararg cases: Pair<String, String>) = cases.forEach { (text, query) ->
    assertTrue("$query в $text", FuzzyMatch.matches(text, query, maxErrors))
  }

  private fun assertNoMatch(maxErrors: Int, vararg cases: Pair<String, String>) = cases.forEach { (text, query) ->
    assertFalse("$query в $text", FuzzyMatch.matches(text, query, maxErrors))
  }

  @Test
  fun `точното парче се намира навсякъде, без значение от главните букви, а празното — във всичко`() {
    assertMatches(0, "feature/billing" to "BILL", "Поправка на входа" to "входа", "web-shop" to "b-s", "main" to "")
    assertNoMatch(0, "shop" to "shx")
  }

  @Test
  fun `грешката е сменена, липсваща, излишна или разменена буква`() {
    assertMatches(1, "web-shop" to "shap", "web-shop" to "shoop", "supacode" to "spaco", "notes-app" to "ntoes")
    assertNoMatch(1, "web-shop" to "sxap")
    // „bilign“ е с липсващо „l“ и разменени „ng“.
    assertMatches(
      2, "web-shop" to "sxap", "feature/billing" to "bilign", "resume-picker" to "resme-pikcer", "Поправка на входа" to "пправкя",
    )
    assertNoMatch(2, "feature/billing" to "bxlxxng", "main" to "billing")
  }
}
