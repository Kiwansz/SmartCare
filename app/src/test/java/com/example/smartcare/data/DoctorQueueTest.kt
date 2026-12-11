package com.example.smartcare.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class DoctorQueueTest {

    private fun parse(s: String) = DoctorQueueRepository.parseSchedule(Json.parseToJsonElement(s))

    @Test
    fun `rows are read, sorted by time, and statuses work out`() {
        val visits = parse("""[
          {"appointment_id": 2, "patient_name": "B", "slot_start": "2026-12-11T10:20:00",
           "booking_status": "BOOKED", "checked_in": true, "recorded": false},
          {"appointment_id": 1, "patient_name": "A", "slot_start": "2026-12-11 09:00:00.000",
           "booking_status": "BOOKED", "checked_in": false, "recorded": false},
          {"appointment_id": 3, "patient_name": "C", "slot_start": "2026-12-11T11:00:00",
           "booking_status": "COMPLETED", "checked_in": true, "recorded": true}
        ]""")
        assertEquals(listOf(1, 2, 3), visits.map { it.appointmentId })
        assertEquals(LocalDateTime.of(2026, 12, 11, 9, 0), visits[0].start)
        assertFalse(visits[0].waiting)   // not checked in
        assertTrue(visits[1].waiting)    // checked in, not seen
        assertTrue(visits[2].done)
        assertFalse(visits[2].waiting)
    }

    @Test
    fun `bad rows are skipped and an empty answer is an empty list`() {
        assertTrue(parse("[]").isEmpty())
        assertTrue(parse("null").isEmpty())
        val visits = parse("""[{"patient_name": "No id", "slot_start": "2026-12-11T09:00:00"},
                               {"appointment_id": 5, "slot_start": "not a time"},
                               {"appointment_id": 6, "slot_start": "2026-12-11T09:00:00"}]""")
        assertEquals(listOf(6), visits.map { it.appointmentId })
        assertEquals("Patient", visits[0].patientName)
    }
}
