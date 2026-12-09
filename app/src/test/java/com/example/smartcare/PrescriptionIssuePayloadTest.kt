package com.example.smartcare

import com.example.smartcare.data.PrescriptionRegimen
import com.example.smartcare.data.prescriptionIssueParameters
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PrescriptionIssuePayloadTest {
    private val item = PrescriptionRegimen("Fixture medicine", "1", "test unit", "OD",
        duration = "FIXED", days = 2)

    @Test
    fun serializesMultipleRegimensWithoutClientIdentityFields() {
        val payload = prescriptionIssueParameters(1, listOf(
            item,
            item.copy(frequency = "PRN", duration = "AS_NEEDED", days = null,
                indication = "Fixture indication", interval = 60, maximum = "2", limit = "Fixture review"),
            item.copy(frequency = "STAT", duration = "SINGLE", days = null),
            item.copy(duration = "UNTIL_REVIEW", days = null)
        ))
        assertEquals(setOf("p_appointment_id", "p_items"), payload.keys)
        val items = payload.getValue("p_items").jsonArray
        assertEquals(4, items.size)
        assertEquals("2", items[0].jsonObject["duration_days"].toString())
        assertEquals("60", items[1].jsonObject["prn_interval_minutes"].toString())
        for (index in 1..3) assertFalse(items[index].jsonObject.containsKey("duration_days"))
    }

    @Test
    fun validatesDecimalAmountsForSqlPayload() {
        assertEquals("0.5", prescriptionAmount(" 0,5 "))
        listOf("", "0", "-1", "1e2", "0.0000001", "1234567890123").forEach {
            assertNull(it, prescriptionAmount(it))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyMedicationList() {
        prescriptionIssueParameters(1, emptyList())
    }
}
