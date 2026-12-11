package com.example.smartcare.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.LocalDateTime

data class SeenPatient(val patientId: Int, val name: String, val visits: Int, val lastVisit: LocalDateTime?)

data class VisitMedicine(val name: String, val dose: String?, val frequency: String?, val days: Int?, val instructions: String?)

data class VisitRecord(
    val appointmentId: Int,
    val start: LocalDateTime,
    val doctorName: String,
    val complaint: String,
    val diagnosis: String,
    val notes: String?,
    val mcStart: LocalDate?,
    val mcEnd: LocalDate?,
    val medicines: List<VisitMedicine>,
)

/** Either the doctor's list of patients, or one patient's finished visits (newest first). */
sealed class VisitRecords {
    data class Patients(val patients: List<SeenPatient>) : VisitRecords()
    data class Visits(val patientName: String?, val visits: List<VisitRecord>) : VisitRecords()
}

/** Real visit history through get_visit_records (supabase/visit_records.sql). */
object VisitRecordsRepository {

    /** Patient: own visits. Doctor: patients seen, or [patientId]'s visits. */
    suspend fun load(patientId: Int? = null): Result<VisitRecords> = runCatching {
        parse(rpcCall("get_visit_records", buildJsonObject { if (patientId != null) put("p_patient_id", patientId) }))
    }

    internal fun parse(json: JsonElement): VisitRecords {
        val root = json as? JsonObject ?: return VisitRecords.Visits(null, emptyList())
        return if (root.optStr("mode") == "patients") {
            VisitRecords.Patients(root.array("patients").mapNotNull { row ->
                val id = row.optInt("patient_id") ?: return@mapNotNull null
                SeenPatient(id, row.optStr("patient_name").orEmpty().ifBlank { "Patient" },
                    row.optInt("visits") ?: 0, row.optStr("last_visit")?.let(::time))
            })
        } else {
            VisitRecords.Visits(root.optStr("patient_name"), root.array("visits").mapNotNull { row ->
                val id = row.optInt("appointment_id") ?: return@mapNotNull null
                val start = row.optStr("slot_start")?.let(::time) ?: return@mapNotNull null
                VisitRecord(
                    appointmentId = id,
                    start = start,
                    doctorName = row.optStr("doctor_name").orEmpty(),
                    complaint = row.optStr("complaint").orEmpty(),
                    diagnosis = row.optStr("diagnosis").orEmpty(),
                    notes = row.optStr("notes")?.takeIf { it.isNotBlank() },
                    mcStart = row.optStr("mc_start")?.let(::date),
                    mcEnd = row.optStr("mc_end")?.let(::date),
                    medicines = row.array("medicines").mapNotNull { m ->
                        val name = m.optStr("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        VisitMedicine(name, m.optStr("dose"), m.optStr("frequency"), m.optInt("days"),
                            m.optStr("instructions")?.takeIf { it.isNotBlank() })
                    },
                )
            }.sortedByDescending { it.start })
        }
    }

    private fun JsonObject.array(key: String): List<JsonObject> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private fun time(raw: String): LocalDateTime? =
        runCatching { LocalDateTime.parse(raw.trim().replace(' ', 'T').take(19)) }.getOrNull()

    private fun date(raw: String): LocalDate? = runCatching { LocalDate.parse(raw.trim().take(10)) }.getOrNull()
}
