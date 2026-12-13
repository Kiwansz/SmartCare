package com.example.smartcare.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Saves a finished consultation for a real appointment through the database function
 * save_consultation (supabase/reports_module.sql). It writes medical_history with the
 * text and both report category codes, and a medical_certificate when mcDays > 0.
 * The database checks the caller is the appointment's doctor and that it is not recorded yet.
 */
object ConsultationRepository {

    suspend fun save(
        appointmentId: Int,
        complaint: String,
        complaintCategory: String?,
        diagnosis: String,
        diagnosisCategory: String?,
        notes: String,
        mcDays: Int
    ): Result<Unit> = runCatching {
        rpcCall("save_consultation", buildJsonObject {
            put("p_appointment_id", appointmentId)
            put("p_complaint", complaint)
            put("p_complaint_category", complaintCategory)
            put("p_diagnosis", diagnosis)
            put("p_diagnosis_category", diagnosisCategory)
            put("p_notes", notes)
            put("p_mc_days", mcDays)
        })
        Unit
    }
}
