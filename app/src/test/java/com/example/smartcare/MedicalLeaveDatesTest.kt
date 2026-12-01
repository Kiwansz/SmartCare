package com.example.smartcare

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MedicalLeaveDatesTest {
    @Test
    fun inclusiveLeaveCrossesMonthAndYearBoundaries() {
        assertDates("2026-11-29", "2", "2026-11-30", "2026-12-01")
        assertDates("2026-12-31", "2", "2027-01-01", "2027-01-02")
        assertDates("2028-02-28", "2", "2028-02-29", "2028-03-01")
        assertDates("2026-11-29", "1", "2026-11-29", "2026-11-30")
    }

    @Test
    fun invalidOrOutOfRangeDaysAreRejected() {
        val start = LocalDate.of(2026, 11, 29)
        for (value in listOf("", "0", "-1", "1.5", "+1", "1e2", " 2", "2147483648", "2147483647")) {
            assertNull(value, calculateMedicalLeave(start, value))
        }
        assertNull(calculateMedicalLeave(LocalDate.of(9999, 12, 31), "1"))
    }

    private fun assertDates(start: String, days: String, end: String, returnDate: String) {
        assertEquals(
            MedicalLeaveDates(days.toInt(), LocalDate.parse(end), LocalDate.parse(returnDate)),
            calculateMedicalLeave(LocalDate.parse(start), days),
        )
    }
}
