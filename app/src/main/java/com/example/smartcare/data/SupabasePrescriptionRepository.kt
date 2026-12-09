package com.example.smartcare.data

import com.example.smartcare.BuildConfig
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal data class PrescriptionRegimen(
    val medicine: String,
    val dose: String,
    val unit: String,
    val frequency: String,
    val custom: String? = null,
    val duration: String,
    val days: Int? = null,
    val instructions: String? = null,
    val indication: String? = null,
    val interval: Int? = null,
    val maximum: String? = null,
    val limit: String? = null
)

internal data class PrescriptionVisit(
    val id: Int?,
    val patient: String,
    val doctor: String,
    val date: LocalDate,
    val hasPrescription: Boolean
)

internal data class IssuedPrescription(val id: Int, val visitId: Int, val items: List<JsonObject>)

internal fun prescriptionIssueParameters(appointmentId: Int, items: List<PrescriptionRegimen>): JsonObject {
    require(appointmentId > 0 && items.size in 1..50)
    return buildJsonObject {
        put("p_appointment_id", appointmentId)
        put("p_items", buildJsonArray {
            items.forEach { item ->
                add(buildJsonObject {
                    put("medicine_name", item.medicine)
                    put("dose_value", item.dose)
                    put("dose_unit", item.unit)
                    put("frequency_code", item.frequency)
                    put("duration_type", item.duration)
                    item.custom?.let { put("custom_frequency", it) }
                    item.days?.let { put("duration_days", it) }
                    item.instructions?.let { put("instructions", it) }
                    item.indication?.let { put("prn_indication", it) }
                    item.interval?.let { put("prn_interval_minutes", it) }
                    item.maximum?.let { put("prn_max_daily_dose", it) }
                    item.limit?.let { put("prn_limit", it) }
                })
            }
        })
    }
}

internal object SupabasePrescriptionRepository {
    val enabled: Boolean get() = BuildConfig.LIVE_PRESCRIPTIONS

    suspend fun visits(): Result<List<PrescriptionVisit>> = request {
        rpcCall("list_prescription_appointments").jsonArray.map {
            val row = it.jsonObject
            PrescriptionVisit(
                requireNotNull(row.optInt("appointment_id")),
                requireNotNull(row.optStr("patient_name")),
                requireNotNull(row.optStr("doctor_name")),
                LocalDate.parse(requireNotNull(row.optStr("consultation_date"))),
                requireNotNull(row.optStr("has_prescription")).toBooleanStrict()
            )
        }
    }

    suspend fun get(appointmentId: Int): Result<IssuedPrescription?> = request {
        require(appointmentId > 0)
        val value = rpcCall("get_visit_prescription", buildJsonObject { put("p_appointment_id", appointmentId) })
        if (value == JsonNull) null else parseIssued(value.jsonObject, appointmentId)
    }

    suspend fun issue(appointmentId: Int, items: List<PrescriptionRegimen>): Result<IssuedPrescription> = request {
        parseIssued(rpcCall("issue_visit_prescription", prescriptionIssueParameters(appointmentId, items)).jsonObject, appointmentId)
    }

    private fun parseIssued(row: JsonObject, expectedId: Int): IssuedPrescription {
        val visitId = requireNotNull(row.optInt("appointment_id"))
        check(visitId == expectedId)
        return IssuedPrescription(
            requireNotNull(row.optInt("prescription_id")), visitId,
            row.getValue("items").jsonArray.map { it.jsonObject }
        )
    }

    private suspend fun <T> request(block: suspend () -> T): Result<T> {
        if (!enabled) return Result.failure(IllegalStateException("Live prescription access is unavailable."))
        return try {
            Result.success(block())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
