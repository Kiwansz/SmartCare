package com.example.smartcare.data

import com.example.smartcare.BuildConfig
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

internal data class MedicalCertificateContext(
    val patientName: String,
    val doctorName: String,
    val issueDate: LocalDate,
)

internal data class IssuedMedicalCertificate(
    val id: Int,
    val patientName: String,
    val doctorName: String,
    val issueDate: LocalDate,
    val startDate: LocalDate,
    val endDate: LocalDate,
)

internal data class DoctorCertificateVisit(
    val appointmentId: Int,
    val patientName: String,
    val appointmentTime: LocalDateTime,
    val issued: Boolean,
)

internal object SupabaseMedicalCertificateRepository {
    val enabled: Boolean get() = BuildConfig.LIVE_MEDICAL_CERTIFICATES

    suspend fun listAssignedCompletedVisits(): Result<List<DoctorCertificateVisit>> = request {
        rpcCall("list_doctor_mc_visits").jsonArray.map { element ->
            val row = element.jsonObject
            DoctorCertificateVisit(
                requireNotNull(row.optInt("appointment_id")).also { require(it > 0) },
                name(row, "patient_name"),
                LocalDateTime.parse(requireNotNull(row.optStr("appointment_time"))),
                requireNotNull(row.optStr("mc_issued")).toBooleanStrict(),
            )
        }
    }

    suspend fun context(appointmentId: Int): Result<MedicalCertificateContext?> = request(appointmentId) {
        val row = read("get_mc_issue_context", appointmentId)
        row?.let {
            MedicalCertificateContext(
                name(it, "patient_name"),
                name(it, "doctor_name"),
                date(it, "issue_date"),
            )
        }
    }

    suspend fun get(appointmentId: Int): Result<IssuedMedicalCertificate?> = request(appointmentId) {
        val row = read("get_medical_certificate", appointmentId)
        row?.let {
            check(it.optInt("appointment_id") == appointmentId)
            val start = date(it, "start_date")
            val end = date(it, "end_date")
            check(!end.isBefore(start) && end < LocalDate.of(9999, 12, 31))
            IssuedMedicalCertificate(
                requireNotNull(it.optInt("mc_id")),
                name(it, "patient_name"),
                name(it, "doctor_name"),
                date(it, "issue_date"),
                start,
                end,
            )
        }
    }

    suspend fun issue(appointmentId: Int, days: Int): Result<Unit> = request(appointmentId) {
        require(days > 0)
        rpcCall("issue_medical_certificate", buildJsonObject {
            put("p_appointment_id", appointmentId)
            put("p_leave_days", days)
        })
        Unit
    }

    private suspend fun read(rpc: String, appointmentId: Int): JsonObject? {
        val value = rpcCall(rpc, buildJsonObject { put("p_appointment_id", appointmentId) })
        return if (value == JsonNull) null else value.jsonObject
    }

    private fun name(row: JsonObject, key: String): String =
        requireNotNull(row.optStr(key)?.takeIf { it.isNotBlank() })

    private fun date(row: JsonObject, key: String): LocalDate =
        LocalDate.parse(requireNotNull(row.optStr(key)))

    private suspend fun <T> request(appointmentId: Int? = null, call: suspend () -> T): Result<T> {
        if (!enabled || (appointmentId != null && appointmentId <= 0)) {
            return Result.failure(IllegalStateException("Live MC access is unavailable."))
        }
        return try {
            Result.success(call())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
}
