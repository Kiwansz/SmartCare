package com.example.smartcare.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDateTime

/** One of the logged-in doctor's appointments (slot time is Malaysia wall time). */
data class QueueVisit(
    val appointmentId: Int,
    val patientName: String,
    val start: LocalDateTime,
    val bookingStatus: String,
    val checkedIn: Boolean,
    val recorded: Boolean,
) {
    /** Seen already: recorded or marked completed. */
    val done: Boolean get() = recorded || bookingStatus == "COMPLETED"
    /** Ready for the doctor: checked in and not seen yet. */
    val waiting: Boolean get() = checkedIn && !done
}

/**
 * The doctor's real queue through get_doctor_schedule (supabase/doctor_queue.sql),
 * and finishing a visit: save_consultation, then complete_visit.
 */
object DoctorQueueRepository {

    /** Today up to [days] ahead, oldest first. */
    suspend fun schedule(days: Int = 7): Result<List<QueueVisit>> = runCatching {
        parseSchedule(rpcCall("get_doctor_schedule", buildJsonObject { put("p_days", days) }))
    }

    /** Marks the checked-in visit as seen. An already completed visit counts as success. */
    suspend fun complete(appointmentId: Int): Result<Unit> = runCatching {
        rpcCall("complete_visit", buildJsonObject { put("p_appointment_id", appointmentId) })
        Unit
    }

    internal fun parseSchedule(json: JsonElement): List<QueueVisit> =
        (json as? JsonArray).orEmpty().mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val id = row.optInt("appointment_id") ?: return@mapNotNull null
            val start = row.optStr("slot_start")?.let { parseTime(it) } ?: return@mapNotNull null
            QueueVisit(
                appointmentId = id,
                patientName = row.optStr("patient_name")?.takeIf { it.isNotBlank() } ?: "Patient",
                start = start,
                bookingStatus = row.optStr("booking_status") ?: "BOOKED",
                checkedIn = (row["checked_in"] as? JsonPrimitive)?.booleanOrNull == true,
                recorded = (row["recorded"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }.sortedBy { it.start }

    /** "2026-12-23T10:20:00", also with seconds fraction or a space instead of T. */
    private fun parseTime(raw: String): LocalDateTime? =
        runCatching { LocalDateTime.parse(raw.trim().replace(' ', 'T').take(19)) }.getOrNull()
}
