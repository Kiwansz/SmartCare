package com.example.smartcare.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class SlotDoctorsTest {

    @Test
    fun `doctors without the ready flag are not ready`() {
        val r = SlotDoctorsRepository.parse(Json.parseToJsonElement("""[
            {"doctor_id": 1, "full_name": "Ikhwan", "specialization": "Neurologist", "ready": true},
            {"doctor_id": 2, "full_name": "New Doctor", "specialization": null, "ready": false},
            {"doctor_id": 3, "full_name": "Unknown"}]"""))
        assertEquals(listOf(1, 2, 3), r.doctors.map { it.doctorId })
        assertEquals(setOf(2, 3), r.notReady)
    }
}
