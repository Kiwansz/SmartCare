package com.example.smartcare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConsultationFormTest {
    private val options = listOf("Fever", "Cough", "Others")
    private val codes = listOf("FEVER", "COUGH_FLU", "OTHER")

    @Test
    fun savedValueInListSelectsIt() {
        assertEquals("Cough" to "", resolveOption("Cough", options))
        assertEquals("Cough" to "", resolveOption("  cough ", options))
    }

    @Test
    fun unknownValueSelectsOthersWithText() {
        assertEquals("Others" to "Dengue fever", resolveOption("Dengue fever", options))
    }

    @Test
    fun blankGivesNothingSelected() {
        assertEquals(null to "", resolveOption("", options))
        assertEquals(null to "", resolveOption(null, options))
        assertEquals(null to "", resolveOption("   ", options))
    }

    @Test
    fun chosenTextUsesTypedTextOnlyForOthers() {
        assertEquals("Fever", chosenText("Fever", "ignored", options))
        assertEquals("Dengue", chosenText("Others", "  Dengue ", options))
        assertNull(chosenText("Others", "  ", options))
        assertNull(chosenText(null, "x", options))
    }

    @Test
    fun categoryCodeFollowsListOrderAndOthersIsOther() {
        assertEquals("FEVER", categoryCode("Fever", options, codes))
        assertEquals("COUGH_FLU", categoryCode("Cough", options, codes))
        assertEquals("OTHER", categoryCode("Others", options, codes))
        assertEquals("OTHER", categoryCode("Not listed", options, codes))
        assertNull(categoryCode(null, options, codes))
    }

    @Test
    fun mcOptionFromSavedDays() {
        assertEquals(0 to null, resolveMcOption(0))
        assertEquals(5 to null, resolveMcOption(5))
        assertEquals(7 to null, resolveMcOption(7))
        assertEquals(MC_OTHER_INDEX to 8, resolveMcOption(8))
        assertEquals(MC_OTHER_INDEX to 12, resolveMcOption(12))
    }

    @Test
    fun mcDaysFromDropdown() {
        assertEquals(McDays.Valid(0), parseMcDays(0, ""))
        assertEquals(McDays.Valid(7), parseMcDays(7, "99"))
        assertEquals(McDays.Valid(8), parseMcDays(MC_OTHER_INDEX, "8"))
        assertEquals(McDays.Valid(30), parseMcDays(MC_OTHER_INDEX, " 30 "))
        assertEquals(McDays.Missing, parseMcDays(MC_OTHER_INDEX, ""))
        assertEquals(McDays.Invalid, parseMcDays(MC_OTHER_INDEX, "7"))
        assertEquals(McDays.Invalid, parseMcDays(MC_OTHER_INDEX, "8.5"))
        assertEquals(McDays.TooLong, parseMcDays(MC_OTHER_INDEX, "31"))
        assertEquals(McDays.TooLong, parseMcDays(MC_OTHER_INDEX, "100000"))
    }
}
