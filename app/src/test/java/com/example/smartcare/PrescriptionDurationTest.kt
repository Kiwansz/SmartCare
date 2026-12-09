package com.example.smartcare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrescriptionDurationTest {
    @Test
    fun statRequiresSingleDose() {
        assertTrue(validPrescriptionCombination(PrescriptionFrequency.STAT, PrescriptionDuration.SINGLE))
        assertFalse(validPrescriptionCombination(PrescriptionFrequency.STAT, PrescriptionDuration.FIXED))
        assertFalse(validPrescriptionCombination(PrescriptionFrequency.BD, PrescriptionDuration.SINGLE))
        assertTrue(validPrescriptionCombination(PrescriptionFrequency.CUSTOM, PrescriptionDuration.SINGLE))
    }

    @Test
    fun prnSupportsFixedOrReviewLimitsAndAsNeededDuration() {
        assertTrue(validPrescriptionCombination(PrescriptionFrequency.PRN, PrescriptionDuration.FIXED))
        assertTrue(validPrescriptionCombination(PrescriptionFrequency.PRN, PrescriptionDuration.UNTIL_REVIEW))
        assertTrue(validPrescriptionCombination(PrescriptionFrequency.PRN, PrescriptionDuration.AS_NEEDED))
        assertFalse(validPrescriptionCombination(PrescriptionFrequency.PRN, PrescriptionDuration.SINGLE))
        assertFalse(validPrescriptionCombination(PrescriptionFrequency.OD, PrescriptionDuration.AS_NEEDED))
    }
    @Test
    fun acceptsPositiveWholeDays() {
        assertEquals(2, prescriptionDurationDays(" 2 "))
    }

    @Test
    fun rejectsInvalidOrOverflowingDays() {
        listOf("", " ", "0", "-1", "+1", "1.5", "1e2", "2147483648").forEach {
            assertNull(it, prescriptionDurationDays(it))
        }
    }
}
