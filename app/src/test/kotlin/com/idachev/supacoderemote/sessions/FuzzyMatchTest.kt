package com.idachev.supacoderemote.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyMatchTest {

  @Test
  fun `точното парче се намира навсякъде в името, без значение от главните букви`() {
    assertTrue(FuzzyMatch.matches("feature/billing", "BILL", maxErrors = 0))
    assertTrue(FuzzyMatch.matches("Поправка на входа", "входа", maxErrors = 0))
    assertTrue(FuzzyMatch.matches("web-shop", "b-s", maxErrors = 0))
    assertFalse(FuzzyMatch.matches("shop", "shx", maxErrors = 0))
  }

  @Test
  fun `две грешки от четвъртата буква нататък, а дотогава — точно`() {
    assertEquals(listOf(0, 0, 0, 0, 2, 2), listOf("", "a", "ab", "abc", "abcd", "abcdefghijkl").map(FuzzyMatch::allowedErrors))
  }

  @Test
  fun `една грешка е сменена, липсваща, излишна или разменена буква`() {
    assertTrue(FuzzyMatch.matches("web-shop", "shap", maxErrors = 1))
    assertTrue(FuzzyMatch.matches("web-shop", "shoop", maxErrors = 1))
    assertTrue(FuzzyMatch.matches("supacode", "spaco", maxErrors = 1))
    assertTrue(FuzzyMatch.matches("notes-app", "ntoes", maxErrors = 1))
    assertFalse(FuzzyMatch.matches("web-shop", "sxap", maxErrors = 1))
  }

  @Test
  fun `две грешки`() {
    assertTrue(FuzzyMatch.matches("web-shop", "sxap", maxErrors = 2))
    // Липсващо „l“ и разменени „ng“.
    assertTrue(FuzzyMatch.matches("feature/billing", "bilign", maxErrors = 2))
    assertTrue(FuzzyMatch.matches("resume-picker", "resme-pikcer", maxErrors = 2))
    assertTrue(FuzzyMatch.matches("Поправка на входа", "пправкя", maxErrors = 2))
    assertFalse(FuzzyMatch.matches("feature/billing", "bxlxxng", maxErrors = 2))
    assertFalse(FuzzyMatch.matches("main", "billing", maxErrors = 2))
  }

  @Test
  fun `празно търсене отговаря на всичко`() {
    assertTrue(FuzzyMatch.matches("main", "", maxErrors = 0))
  }
}
