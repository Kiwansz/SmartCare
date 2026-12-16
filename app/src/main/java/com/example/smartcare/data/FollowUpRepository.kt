package com.example.smartcare.data

import com.example.smartcare.util.DateText
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One follow-up on the list. */
data class FollowUpItem(
    val followUpId: Int,
    val appointmentId: Int?,
    val patientId: Int?,
    val patientName: String,
    val type: String,               // CALL, SMS, REVISIT
    val status: String,             // PENDING, COMPLETED, UNSUCCESSFUL
    val dueDate: String?,           // yyyy-MM-dd
    val assignedStaffId: Int? = null,
    val assignedStaffName: String? = null,
    val resultNote: String? = null,
    val newAppointmentId: Int? = null,
    val patientPhone: String? = null,
    val visitLabel: String? = null  // "12 Nov 2026, 10:00 - Dr Lee", for the edit form
) {
    /** Still waiting for a result. */
    val isOpen: Boolean get() = status !in FollowUpRepository.RESULT_STATUSES
}

/** The follow-up list plus who is looking at it (for the "Mine" filter). */
data class FollowUpBoard(
    val items: List<FollowUpItem>,
    /** staff_id of the signed-in user, or null when they are not in the staff table (e.g. a doctor). */
    val myStaffId: Int?
)

/** The filter chips on the staff Follow-ups screen, in display order. */
enum class FollowUpFilter { OPEN, MINE, DONE, ALL }

/** A staff member a follow-up can be assigned to. Shown by name in a spinner. */
data class StaffOption(val staffId: Int, val fullName: String, val userId: Int? = null) {
    override fun toString(): String = fullName
}

/** A finished or missed visit a follow-up can be created for. Shown by label in a spinner. */
data class VisitOption(val appointmentId: Int, val label: String) {
    override fun toString(): String = label
}

/** An appointment a revisit can be linked to. */
data class AppointmentOption(val appointmentId: Int, val label: String) {
    override fun toString(): String = label
}

/** Follow-up. */
object FollowUpRepository {

    const val PENDING = "PENDING"
    const val COMPLETED = "COMPLETED"
    const val UNSUCCESSFUL = "UNSUCCESSFUL"
    val RESULT_STATUSES = setOf(COMPLETED, UNSUCCESSFUL)

    val TYPES = listOf("CALL", "SMS", "REVISIT")

    private val db get() = SupabaseProvider.client.postgrest

    /** Staff and doctors: all follow-ups, open ones first (earliest due date first). */
    suspend fun load(): Result<FollowUpBoard> = runCatching {
        val appointments = AppointmentRepository.getAllAppointments().getOrThrow()
            .associateBy { it.appointmentId }
        val staffList = loadStaff().getOrThrow()
        val staff = staffList.associateBy { it.staffId }

        val rows = db.from(ClinicDb.FOLLOW_UP).select().decodeList<JsonObject>()
        val patientIds = rows.mapNotNull { row ->
            row.optInt(ClinicDb.FU_APPOINTMENT)?.let { appointments[it]?.patientId }
        }.toSet()
        // A missing phone number must never hide the list, so this one may fail quietly.
        val phones = runCatching { loadPatientPhones(patientIds) }.getOrDefault(emptyMap())

        val items = rows.mapNotNull { row ->
            val id = row.optInt(ClinicDb.FU_ID) ?: return@mapNotNull null
            val appointmentId = row.optInt(ClinicDb.FU_APPOINTMENT)
            val appointment = appointmentId?.let { appointments[it] }
            val staffId = row.optInt(ClinicDb.FU_STAFF)
            FollowUpItem(
                followUpId = id,
                appointmentId = appointmentId,
                patientId = appointment?.patientId,
                patientName = appointment?.patientName ?: "Follow-up $id",
                type = row.optStr(ClinicDb.FU_TYPE) ?: "CALL",
                status = row.optStr(ClinicDb.FU_STATUS) ?: PENDING,
                dueDate = row.optStr(ClinicDb.FU_DUE),
                assignedStaffId = staffId,
                assignedStaffName = staffId?.let { staff[it]?.fullName },
                resultNote = row.optStr(ClinicDb.FU_NOTE)?.takeIf { it.isNotBlank() },
                newAppointmentId = row.optInt(ClinicDb.FU_NEW_APPOINTMENT),
                patientPhone = appointment?.patientId?.let { phones[it] },
                visitLabel = appointment?.let {
                    "${DateText.dateTime(it.slotStart)} - ${it.doctorName}"
                }
            )
        }.sortedWith(compareBy({ !it.isOpen }, { it.dueDate ?: "9999-12-31" }))

        val myUserId = AuthRepository.currentAccount()?.userId
        val myStaffId = staffList.firstOrNull { myUserId != null && it.userId == myUserId }?.staffId
        FollowUpBoard(items, myStaffId)
    }

    /** The follow-ups one filter chip shows. "Mine" is everything assigned to [myStaffId]. */
    fun filter(items: List<FollowUpItem>, filter: FollowUpFilter, myStaffId: Int?): List<FollowUpItem> =
        when (filter) {
            FollowUpFilter.OPEN -> items.filter { it.isOpen }
            FollowUpFilter.MINE -> if (myStaffId == null) emptyList()
                                   else items.filter { it.assignedStaffId == myStaffId }
            FollowUpFilter.DONE -> items.filter { !it.isOpen }
            FollowUpFilter.ALL -> items
        }

    /** Everyone a follow-up can be assigned to. */
    suspend fun loadStaff(): Result<List<StaffOption>> = runCatching {
        db.from(ClinicDb.STAFF).select().decodeList<JsonObject>().mapNotNull { row ->
            val id = row.optInt(ClinicDb.ST_ID) ?: return@mapNotNull null
            StaffOption(id, row.optStr(ClinicDb.ST_NAME) ?: "Staff $id", row.optInt(ClinicDb.ST_USER))
        }.sortedBy { it.fullName.lowercase() }
    }

    /** patient_id -> phone number (user_account.phone_number), for the Call and SMS buttons. */
    private suspend fun loadPatientPhones(patientIds: Set<Int>): Map<Int, String> {
        if (patientIds.isEmpty()) return emptyMap()
        val userByPatient = db.from(ClinicDb.PATIENT)
            .select(Columns.raw("${ClinicDb.PT_ID}, ${ClinicDb.PT_USER}")) {
                filter { isIn(ClinicDb.PT_ID, patientIds.toList()) }
            }
            .decodeList<JsonObject>()
            .mapNotNull { row ->
                val patientId = row.optInt(ClinicDb.PT_ID) ?: return@mapNotNull null
                val userId = row.optInt(ClinicDb.PT_USER) ?: return@mapNotNull null
                patientId to userId
            }.toMap()
        if (userByPatient.isEmpty()) return emptyMap()

        val phoneByUser = db.from(ClinicDb.ACCOUNT)
            .select(Columns.raw("${ClinicDb.AC_ID}, ${ClinicDb.AC_PHONE}")) {
                filter { isIn(ClinicDb.AC_ID, userByPatient.values.distinct()) }
            }
            .decodeList<JsonObject>()
            .mapNotNull { row ->
                val userId = row.optInt(ClinicDb.AC_ID) ?: return@mapNotNull null
                val phone = row.optStr(ClinicDb.AC_PHONE)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                userId to phone
            }.toMap()

        return userByPatient.mapNotNull { (patientId, userId) ->
            phoneByUser[userId]?.let { patientId to it }
        }.toMap()
    }

    /** Visits a follow-up can be created for: completed visits and no-shows, newest first. */
    suspend fun loadVisitOptions(): Result<List<VisitOption>> = runCatching {
        AppointmentRepository.getAllAppointments().getOrThrow()
            .filter { it.bookingStatus == "COMPLETED" || it.bookingStatus == "NO_SHOW" }
            .sortedByDescending { it.slotStart }
            .map {
                VisitOption(
                    it.appointmentId,
                    "${it.patientName} - ${DateText.dateTime(it.slotStart)} (${DateText.pretty(it.bookingStatus)})"
                )
            }
    }

    /** Upcoming appointments of one patient, for linking a revisit to a new appointment. */
    suspend fun loadLinkableAppointments(patientId: Int): Result<List<AppointmentOption>> = runCatching {
        AppointmentRepository.getAllAppointments().getOrThrow()
            .filter { it.patientId == patientId && it.bookingStatus in AttendanceRepository.ACTIVE_BOOKING }
            .sortedBy { it.slotStart }
            .map {
                AppointmentOption(
                    it.appointmentId,
                    "${DateText.dateTime(it.slotStart)} - ${it.doctorName}"
                )
            }
    }

    /** Creates a follow-up for a visit and assigns it. [dueDate] is yyyy-MM-dd. Returns its id. */
    suspend fun create(
        appointmentId: Int,
        type: String,
        staffId: Int,
        dueDate: String
    ): Result<Int> = runCatching {
        if (type !in TYPES) throw SmartCareUserError("Choose call, SMS or revisit.")
        val result = rpcCall("create_follow_up", buildJsonObject {
            put("p_appointment_id", appointmentId)
            put("p_type", type)
            put("p_staff_id", staffId)
            put("p_due_date", dueDate)
        })
        result.jsonPrimitive.intOrNull ?: 0
    }

    /** Records how the follow-up ended: completed or unsuccessful, with an optional note. */
    suspend fun recordResult(followUpId: Int, completed: Boolean, note: String): Result<Unit> = runCatching {
        rpcCall("record_follow_up_result", buildJsonObject {
            put("p_follow_up_id", followUpId)
            put("p_completed", completed)
            put("p_note", note.trim())
        })
        Unit
    }

    /** Links a revisit follow-up to the appointment that was booked for it. */
    suspend fun linkAppointment(followUpId: Int, newAppointmentId: Int): Result<Unit> = runCatching {
        rpcCall("link_follow_up_appointment", buildJsonObject {
            put("p_follow_up_id", followUpId)
            put("p_new_appointment_id", newAppointmentId)
        })
        Unit
    }

    // ---------- manage (needs supabase/follow_up_manage.sql) ----------

    /** Changes the type, the staff member and the due date (yyyy-MM-dd) of an open follow-up. */
    suspend fun update(followUpId: Int, type: String, staffId: Int, dueDate: String): Result<Unit> =
        runCatching {
            if (type !in TYPES) throw SmartCareUserError("Choose call, SMS or revisit.")
            manageCall("update_follow_up", buildJsonObject {
                put("p_follow_up_id", followUpId)
                put("p_type", type)
                put("p_staff_id", staffId)
                put("p_due_date", dueDate)
            })
        }

    /** Deletes a follow-up (open or finished). */
    suspend fun delete(followUpId: Int): Result<Unit> = runCatching {
        manageCall("delete_follow_up", buildJsonObject { put("p_follow_up_id", followUpId) })
    }

    /**
     * Changes a saved result to [status] (COMPLETED or UNSUCCESSFUL, with [note]),
     * or reopens the follow-up when [status] is PENDING (the note is cleared).
     */
    suspend fun changeResult(followUpId: Int, status: String, note: String): Result<Unit> = runCatching {
        if (status != PENDING && status !in RESULT_STATUSES) {
            throw SmartCareUserError("Choose completed, unsuccessful or reopen.")
        }
        manageCall("change_follow_up_result", buildJsonObject {
            put("p_follow_up_id", followUpId)
            put("p_status", status)
            put("p_note", note.trim())
        })
    }

    /** Same as [rpcCall], but says clearly when the SQL for these actions has not been run yet. */
    private suspend fun manageCall(name: String, params: JsonObject) {
        try {
            rpcCall(name, params)
        } catch (e: Exception) {
            if (isMissingFunction(e)) {
                throw SmartCareUserError(
                    "This action is not set up yet. Run supabase/follow_up_manage.sql in Supabase first."
                )
            }
            throw e
        }
    }

    /** PostgREST answers PGRST202 ("Could not find the function ...") for a function that does not exist. */
    internal fun isMissingFunction(e: Throwable): Boolean {
        val text = e.message.orEmpty()
        return "PGRST202" in text || "Could not find the function" in text
    }
}
