package com.example.smartcare

import java.time.LocalDate

internal data class MedicalLeaveDates(
    val days: Int,
    val end: LocalDate,
    val returnToWork: LocalDate,
)

internal fun calculateMedicalLeave(start: LocalDate, input: String): MedicalLeaveDates? {
    if (input.isEmpty() || input.any { it !in '0'..'9' }) return null
    val days = input.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val latest = LocalDate.of(9999, 12, 31)
    if (start.year !in 1..9999 || days.toLong() > latest.toEpochDay() - start.toEpochDay()) return null
    val returnDate = start.plusDays(days.toLong())
    return MedicalLeaveDates(days, returnDate.minusDays(1), returnDate)
}
