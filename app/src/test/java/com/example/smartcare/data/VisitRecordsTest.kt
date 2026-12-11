package com.example.smartcare.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class VisitRecordsTest {

    private fun parse(s: String) = VisitRecordsRepository.parse(Json.parseToJsonElement(s))

    @Test
    fun `doctor patient list is read`() {
        val r = parse("""{"mode": "patients", "patients": [
            {"patient_id": 7, "patient_name": "Farah", "visits": 3, "last_visit": "2026-12-11T11:27:00"},
            {"patient_name": "No id"}]}""") as VisitRecords.Patients
        assertEquals(1, r.patients.size)
        assertEquals(3, r.patients[0].visits)
        assertEquals(11, r.patients[0].lastVisit?.dayOfMonth)
    }

    @Test
    fun `visits are read newest first with MC and medicines`() {
        val r = parse("""{"mode": "visits", "patient_name": "Farah", "visits": [
            {"appointment_id": 1, "slot_start": "2026-10-01T09:00:00", "doctor_name": "A", "complaint": "Cough",
             "diagnosis": "URTI", "notes": "", "mc_start": null, "mc_end": null, "medicines": []},
            {"appointment_id": 2, "slot_start": "2026-12-11 11:27:00", "doctor_name": "B", "complaint": "Fever",
             "diagnosis": "ILI", "notes": "Rest", "mc_start": "2026-12-11", "mc_end": "2026-12-12",
             "medicines": [{"name": "Paracetamol", "dose": "1000 mg", "frequency": "Four times daily", "days": 3,
                            "instructions": null}, {"name": ""}]}
        ]}""") as VisitRecords.Visits
        assertEquals("Farah", r.patientName)
        assertEquals(listOf(2, 1), r.visits.map { it.appointmentId })
        val newest = r.visits[0]
        assertEquals(LocalDate.of(2026, 12, 12), newest.mcEnd)
        assertEquals(1, newest.medicines.size)
        assertEquals(3, newest.medicines[0].days)
        assertNull(r.visits[1].notes)
        assertTrue(r.visits[1].medicines.isEmpty())
    }

    @Test
    fun `unexpected answer gives no visits`() {
        assertTrue((parse("null") as VisitRecords.Visits).visits.isEmpty())
    }
}
