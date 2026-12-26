package com.example.smartcare.data

import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.Period
import java.time.format.DateTimeParseException

/**
 * One patient on the staff (receptionist) Patients screen.
 * Contact details only: nothing medical is read for this screen.
 */
data class StaffPatient(
    val patientId: Int,
    val userId: Int?,
    val fullName: String,
    val dateOfBirth: String?,   // yyyy-MM-dd
    val gender: String?,
    val icNumber: String?,      // only ever shown masked
    val phone: String?,
    val email: String?,
    val photoVersion: String? = null, // patient.photo_updated_at; null = no profile photo
)

/** Booking counts for one patient, from the appointment status. */
data class AttendanceCount(val attended: Int, val noShow: Int, val cancelled: Int)

/**
 * What a receptionist sees about one patient: contact details, bookings and follow-ups.
 * Diagnosis, doctor's notes, medicine and MCs stay with the doctor (role-based access).
 */
data class StaffPatientFile(
    val patient: StaffPatient,
    val upcoming: List<StaffAppointment>,   // soonest first
    val past: List<StaffAppointment>,       // newest first
    val attendance: AttendanceCount,
    /** Open follow-ups, or null when they could not be loaded. */
    val openFollowUps: List<FollowUpItem>?,
)

/** Plain rules behind the Patients screens (no network), so they can be unit tested. */
object StaffPatients {

    /** Digits to look up in the IC and phone columns, when the query is a number (4+ digits, no letters). */
    fun numberQuery(query: String): String? {
        val q = query.trim()
        if (q.any { it.isLetter() }) return null
        val digits = q.filter { it.isDigit() }
        return digits.takeIf { it.length >= 4 }
    }

    /** Text to look up in the name column (2+ characters), with the SQL wildcard characters removed. */
    fun nameQuery(query: String): String? {
        val text = query.trim().replace("%", "").replace("_", " ").replace(",", " ")
            .replace(Regex("\\s+"), " ").trim()
        return text.takeIf { it.length >= 2 && it.any { c -> c.isLetter() } }
    }

    /** Age in whole years on [today], or null when the date of birth is missing or bad. */
    fun age(dateOfBirth: String?, today: LocalDate): Int? {
        val dob = try {
            LocalDate.parse(dateOfBirth?.take(10) ?: return null)
        } catch (_: DateTimeParseException) {
            return null
        }
        if (dob.isAfter(today)) return null
        return Period.between(dob, today).years
    }

    fun count(appointments: List<StaffAppointment>) = AttendanceCount(
        attended = appointments.count { it.bookingStatus == "COMPLETED" },
        noShow = appointments.count { it.bookingStatus == "NO_SHOW" },
        cancelled = appointments.count { it.bookingStatus == "CANCELLED" },
    )

    /** Upcoming (still to happen, soonest first) and past (everything else, newest first). */
    fun split(appointments: List<StaffAppointment>): Pair<List<StaffAppointment>, List<StaffAppointment>> {
        val (upcoming, past) = appointments.partition { it.bookingStatus in AttendanceRepository.ACTIVE_BOOKING }
        return upcoming.sortedBy { it.slotStart } to past.sortedByDescending { it.slotStart }
    }
}

/** Reads for the staff Patients screens. Staff may read patient and user_account (phase 2 RLS). */
object StaffPatientRepository {

    private const val LIST_LIMIT = 50
    private const val PT_NAME = "full_name"
    private const val PT_DOB = "date_of_birth"
    private const val PT_GENDER = "gender"
    private const val PT_PHOTO = "photo_updated_at"
    private const val AC_IC = "ic_number"
    private const val AC_EMAIL = "email"
    private const val AC_ROLE = "role"

    private val db get() = SupabaseProvider.client.postgrest

    /**
     * Patients matching [query]: a name, or 4+ digits of an IC or phone number.
     * An empty query lists the first patients by name.
     */
    suspend fun search(query: String): Result<List<StaffPatient>> = runCatching {
        val q = query.trim()
        val number = StaffPatients.numberQuery(q)
        val name = StaffPatients.nameQuery(q)
        val rows: List<JsonObject> = when {
            q.isEmpty() -> db.from(ClinicDb.PATIENT).select {
                order(PT_NAME, Order.ASCENDING)
                limit(LIST_LIMIT.toLong())
            }.decodeList()
            number != null -> {
                val userIds = accountsMatching(number)
                if (userIds.isEmpty()) emptyList()
                else db.from(ClinicDb.PATIENT).select {
                    filter { isIn(ClinicDb.PT_USER, userIds) }
                    limit(LIST_LIMIT.toLong())
                }.decodeList()
            }
            name != null -> db.from(ClinicDb.PATIENT).select {
                filter { ilike(PT_NAME, "%$name%") }
                limit(LIST_LIMIT.toLong())
            }.decodeList()
            else -> throw SmartCareUserError("Type at least 2 letters of a name, or 4 digits of an IC or phone number.")
        }
        withAccounts(rows).sortedBy { it.fullName.lowercase() }
    }

    /** One patient's file for the receptionist. */
    suspend fun loadFile(patientId: Int): Result<StaffPatientFile> = runCatching {
        coroutineScope {
            val patientCall = async {
                db.from(ClinicDb.PATIENT).select { filter { eq(ClinicDb.PT_ID, patientId) } }.decodeList<JsonObject>()
            }
            val appointmentsCall = async { AppointmentRepository.getAllAppointments() }
            val followUpsCall = async { FollowUpRepository.load() }

            val patient = withAccounts(patientCall.await()).firstOrNull()
                ?: throw SmartCareUserError("This patient could not be found.")
            val appointments = appointmentsCall.await().getOrThrow().filter { it.patientId == patientId }
            val (upcoming, past) = StaffPatients.split(appointments)
            val followUps = followUpsCall.await().getOrNull()?.items
                ?.filter { it.patientId == patientId && it.isOpen }
                ?.sortedBy { it.dueDate ?: "9999" }

            StaffPatientFile(patient, upcoming, past, StaffPatients.count(appointments), followUps)
        }
    }

    /** user_ids of patient accounts whose IC or phone number contains [digits]. */
    private suspend fun accountsMatching(digits: String): List<Int> = coroutineScope {
        val byIc = async { patientAccounts(AC_IC, digits) }
        val byPhone = async { patientAccounts(ClinicDb.AC_PHONE, digits) }
        (byIc.await() + byPhone.await()).distinct()
    }

    private suspend fun patientAccounts(column: String, digits: String): List<Int> =
        db.from(ClinicDb.ACCOUNT).select {
            filter {
                ilike(column, "%$digits%")
                eq(AC_ROLE, "PATIENT")
            }
            limit(LIST_LIMIT.toLong())
        }.decodeList<JsonObject>().mapNotNull { it.optInt(ClinicDb.AC_ID) }

    /** Patient rows plus IC, phone and email from user_account (one query for all of them). */
    private suspend fun withAccounts(rows: List<JsonObject>): List<StaffPatient> {
        val userIds = rows.mapNotNull { it.optInt(ClinicDb.PT_USER) }.distinct()
        val accounts = if (userIds.isEmpty()) emptyMap() else db.from(ClinicDb.ACCOUNT).select {
            filter { isIn(ClinicDb.AC_ID, userIds) }
        }.decodeList<JsonObject>().associateBy { it.optInt(ClinicDb.AC_ID) }

        return rows.mapNotNull { row ->
            val id = row.optInt(ClinicDb.PT_ID) ?: return@mapNotNull null
            val userId = row.optInt(ClinicDb.PT_USER)
            val account = accounts[userId]
            StaffPatient(
                patientId = id,
                userId = userId,
                fullName = row.optStr(PT_NAME)?.takeIf { it.isNotBlank() } ?: "Patient $id",
                dateOfBirth = row.optStr(PT_DOB),
                gender = row.optStr(PT_GENDER)?.takeIf { it.isNotBlank() },
                icNumber = account?.optStr(AC_IC),
                phone = account?.optStr(ClinicDb.AC_PHONE)?.takeIf { it.isNotBlank() },
                email = account?.optStr(AC_EMAIL)?.takeIf { it.isNotBlank() },
                photoVersion = row.optStr(PT_PHOTO)?.takeIf { it.isNotBlank() },
            )
        }
    }
}
