package com.example.smartcare.data

import com.example.smartcare.StaffPatientsActivity
import com.example.smartcare.staff.StaffFeature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StaffPatientsTest {

    private fun appt(id: Int, start: String, status: String) = StaffAppointment(
        appointmentId = id, patientId = 7, patientName = "Aisyah", doctorName = "Dr Lee",
        specialization = null, slotStart = start, slotEnd = start, bookingStatus = status,
        visitReason = null, checkinCode = "",
    )

    @Test fun numberQuery_digitsOfIcOrPhone() {
        assertEquals("040520", StaffPatients.numberQuery("040520"))
        assertEquals("0405201207", StaffPatients.numberQuery("040520-12-07"))
        assertEquals("0123456", StaffPatients.numberQuery(" 012-345 6 "))
        assertNull(StaffPatients.numberQuery("123"))          // too short
        assertNull(StaffPatients.numberQuery("Ali 0123"))     // has letters: a name search
        assertNull(StaffPatients.numberQuery(""))
    }

    @Test fun nameQuery_needsTwoLettersAndDropsWildcards() {
        assertEquals("Aisyah", StaffPatients.nameQuery("  Aisyah "))
        assertEquals("Siti Nur", StaffPatients.nameQuery("Siti   Nur"))
        assertEquals("ali", StaffPatients.nameQuery("%ali%"))
        assertEquals("a b", StaffPatients.nameQuery("a_b"))
        assertNull(StaffPatients.nameQuery("A"))
        assertNull(StaffPatients.nameQuery("12"))
        assertNull(StaffPatients.nameQuery(""))
    }

    @Test fun age_inWholeYears() {
        val today = LocalDate.of(2026, 12, 15)
        assertEquals(22, StaffPatients.age("2004-05-20", today))
        assertEquals(21, StaffPatients.age("2004-12-16", today))   // birthday tomorrow
        assertEquals(22, StaffPatients.age("2004-12-15", today))   // birthday today
        assertEquals(22, StaffPatients.age("2004-05-20T00:00:00", today))
        assertNull(StaffPatients.age(null, today))
        assertNull(StaffPatients.age("not a date", today))
        assertNull(StaffPatients.age("2030-01-01", today))
    }

    @Test fun count_fromBookingStatus() {
        val list = listOf(
            appt(1, "2026-11-01T09:00:00", "COMPLETED"),
            appt(2, "2026-11-08T09:00:00", "COMPLETED"),
            appt(3, "2026-11-15T09:00:00", "NO_SHOW"),
            appt(4, "2026-11-22T09:00:00", "CANCELLED"),
            appt(5, "2026-12-20T09:00:00", "BOOKED"),
        )
        assertEquals(AttendanceCount(attended = 2, noShow = 1, cancelled = 1), StaffPatients.count(list))
        assertEquals(AttendanceCount(0, 0, 0), StaffPatients.count(emptyList()))
    }

    @Test fun split_upcomingSoonestFirst_pastNewestFirst() {
        val list = listOf(
            appt(1, "2026-11-01T09:00:00", "COMPLETED"),
            appt(2, "2026-12-30T09:00:00", "CONFIRMED"),
            appt(3, "2026-12-20T09:00:00", "BOOKED"),
            appt(4, "2026-11-22T09:00:00", "NO_SHOW"),
        )
        val (upcoming, past) = StaffPatients.split(list)
        assertEquals(listOf(3, 2), upcoming.map { it.appointmentId })
        assertEquals(listOf(4, 1), past.map { it.appointmentId })
    }

    @Test fun patientsTile_opensTheRealScreen() {
        assertEquals(StaffPatientsActivity::class.java, StaffFeature.PATIENTS.screen)
    }
}
