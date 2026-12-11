package com.example.smartcare.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Active doctors for Manage slots, and the ids of those not ready for slots yet. */
data class SlotDoctors(val doctors: List<AppointmentDoctor>, val notReady: Set<Int>)

/**
 * list_slot_doctors (supabase/doctor_slot_rule.sql): a doctor is ready once they have
 * logged in and set their own password. If that function is not installed, falls back
 * to every active doctor (the database still refuses slots for doctors not ready).
 */
object SlotDoctorsRepository {

    suspend fun load(): Result<SlotDoctors> =
        runCatching { parse(rpcCall("list_slot_doctors")) }
            .recoverCatching { SlotDoctors(AppointmentRepository.getActiveDoctors().getOrThrow(), emptySet()) }

    internal fun parse(json: JsonElement): SlotDoctors {
        val rows = (json as JsonArray).mapNotNull { it as? JsonObject }
        val doctors = rows.mapNotNull { row ->
            val id = row.optInt("doctor_id") ?: return@mapNotNull null
            AppointmentDoctor(id, row.optStr("full_name")?.takeIf { it.isNotBlank() } ?: "Doctor $id",
                row.optStr("specialization"))
        }
        val notReady = rows.filter { (it["ready"] as? JsonPrimitive)?.booleanOrNull != true }
            .mapNotNull { it.optInt("doctor_id") }.toSet()
        return SlotDoctors(doctors, notReady)
    }
}
