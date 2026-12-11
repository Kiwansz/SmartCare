package com.example.smartcare.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** One time the patient could move to. [full] times are shown but cannot be picked. */
data class RescheduleSlot(
    val slotId: Int,
    val doctorId: Int,
    val doctorName: String,
    val specialization: String?,
    val slotStart: String,
    val slotEnd: String,
    val spotsLeft: Int,
    val full: Boolean
)

/**
 * Everything the Reschedule screen needs, from get_reschedule_slots
 * (supabase/appointment_fix.sql). Times are clinic wall-clock (Asia/Kuala_Lumpur).
 */
data class RescheduleOptions(
    val appointmentId: Int,
    val slotId: Int,
    val bookingStatus: String,
    val visitReason: String?,
    val slotStart: String,
    val slotEnd: String,
    val doctorId: Int,
    val doctorName: String,
    val specialization: String?,
    val cutoffHours: Int?,
    /** Last moment the booking can still be changed; null when the clinic sets no cut-off. */
    val changeUntil: String?,
    /** Clinic time on the server when this was read, so the cut-off check matches the database. */
    val serverNow: String?,
    val slots: List<RescheduleSlot>
)

object RescheduleRepository {

    suspend fun getOptions(appointmentId: Int): Result<RescheduleOptions> = runCatching {
        val root = rpcCall("get_reschedule_slots", buildJsonObject {
            put("p_appointment_id", appointmentId)
        }).jsonObject
        val current = root["current"] as? JsonObject ?: error("Appointment not found.")

        val slots = (root["slots"] as? JsonArray).orEmpty().mapNotNull { element ->
            val s = element as? JsonObject ?: return@mapNotNull null
            val spots = s.optInt("spots_left") ?: 0
            RescheduleSlot(
                slotId = s.optInt("slot_id") ?: return@mapNotNull null,
                doctorId = s.optInt("doctor_id") ?: return@mapNotNull null,
                doctorName = s.optStr("doctor_name").orEmpty(),
                specialization = s.optStr("specialization"),
                slotStart = s.optStr("slot_start") ?: return@mapNotNull null,
                slotEnd = s.optStr("slot_end").orEmpty(),
                spotsLeft = spots,
                full = spots <= 0 || s.optStr("slot_status") == "FULL"
            )
        }

        RescheduleOptions(
            appointmentId = current.optInt("appointment_id") ?: appointmentId,
            slotId = current.optInt("slot_id") ?: 0,
            bookingStatus = current.optStr("booking_status").orEmpty(),
            visitReason = current.optStr("visit_reason"),
            slotStart = current.optStr("slot_start").orEmpty(),
            slotEnd = current.optStr("slot_end").orEmpty(),
            doctorId = current.optInt("doctor_id") ?: 0,
            doctorName = current.optStr("doctor_name").orEmpty(),
            specialization = current.optStr("specialization"),
            cutoffHours = root.optInt("cutoff_hours"),
            changeUntil = root.optStr("change_until"),
            serverNow = root.optStr("now"),
            slots = slots
        )
    }
}
