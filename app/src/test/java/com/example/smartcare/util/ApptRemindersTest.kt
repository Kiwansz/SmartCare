package com.example.smartcare.util

import com.example.smartcare.data.PatientAppointment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApptRemindersTest {

    private val day = 24 * 60 * 60 * 1000L
    private val hour = 60 * 60 * 1000L
    private val slot = "2026-12-21T09:30:00"
    private val start = DateText.millis(slot)!!

    private fun appt(id: Int, status: String = "BOOKED", start: String = slot) = PatientAppointment(
        appointmentId = id, slotId = 1, bookingStatus = status, visitReason = null,
        checkinCode = "AB12", doctorName = "Dr Tan", specialization = null,
        slotStart = start, slotEnd = start
    )

    @Test fun twoDaysAhead_dayBeforeAndHourBefore() {
        val list = ApptReminders.reminders(listOf(appt(7)), now = start - 2 * day)
        assertEquals(listOf(start - day, start - hour), list.map { it.at })
        assertEquals(listOf(ApptReminders.KIND_DAY, ApptReminders.KIND_HOUR), list.map { it.kind })
        assertEquals(listOf(14, 15), list.map { it.requestCode })
    }

    @Test fun fiveHoursAhead_onlyTheHourReminder() {
        val list = ApptReminders.reminders(listOf(appt(7)), now = start - 5 * hour)
        assertEquals(listOf(start - hour), list.map { it.at })
    }

    @Test fun lessThanAnHourAhead_noReminder() {
        assertTrue(ApptReminders.reminders(listOf(appt(7)), now = start - 30 * 60 * 1000L).isEmpty())
    }

    @Test fun cancelledOrDone_noReminder() {
        val list = ApptReminders.reminders(
            listOf(appt(1, "CANCELLED"), appt(2, "COMPLETED"), appt(3, "NO_SHOW")),
            now = start - 2 * day
        )
        assertTrue(list.isEmpty())
    }

    @Test fun confirmedCounts_unreadableTimeSkipped() {
        val list = ApptReminders.reminders(
            listOf(appt(4, "CONFIRMED"), appt(5, start = "not a date")),
            now = start - 2 * day
        )
        assertEquals(setOf(4), list.map { it.appointmentId }.toSet())
    }

    @Test fun savedList_readsBackTheSame() {
        val list = ApptReminders.reminders(listOf(appt(7), appt(9, "CONFIRMED")), now = start - 2 * day)
        assertEquals(list, ApptReminders.decode(ApptReminders.encode(list)))
    }

    @Test fun savedList_emptyOrBroken_givesNothing() {
        assertTrue(ApptReminders.decode(null).isEmpty())
        assertTrue(ApptReminders.decode("").isEmpty())
        assertTrue(ApptReminders.decode("{oops").isEmpty())
        assertTrue(ApptReminders.decode("""[{"at":1}]""").isEmpty()) // missing fields
    }
}
