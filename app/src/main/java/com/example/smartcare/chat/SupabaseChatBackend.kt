package com.example.smartcare.chat

import com.example.smartcare.BuildConfig
import com.example.smartcare.data.AppointmentRepository
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.PatientFollowUpRepository
import com.example.smartcare.data.VisitRecords
import com.example.smartcare.data.VisitRecordsRepository
import com.example.smartcare.data.RescheduleRepository
import com.example.smartcare.data.SupabaseProvider
import com.example.smartcare.data.optInt
import com.example.smartcare.data.optStr
import com.example.smartcare.data.rpcCall
import com.example.smartcare.ui.ApptKit
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.LocalDateTime

/** The chat-intent Edge Function said no. [code] is its error code (task section 8), never shown. */
class ChatServiceException(val code: String) : Exception(code)

/**
 * The real chat backend: the chat-intent Edge Function for the intent, and the existing
 * tables and functions for the answers. Only the anon key and the patient's own login token
 * are used. Book and cancel run only through book_appointment / cancel_appointment, and only
 * after the patient presses Confirm (the engine makes sure of that).
 */
class SupabaseChatBackend(
    private val sessionId: suspend () -> Int,
    private val now: () -> LocalDateTime,
) : ChatBackend {

    private val http = HttpClient(Android) {
        install(HttpTimeout) {
            requestTimeoutMillis = 10_000
            connectTimeoutMillis = 6_000
        }
        expectSuccess = false
    }

    override suspend fun understand(text: String): Understanding {
        val token = SupabaseProvider.client.auth.currentSessionOrNull()?.accessToken
            ?: throw ChatServiceException("UNAUTHORIZED")
        val body = buildJsonObject {
            put("session_id", sessionId())
            put("text", text.take(300))
        }
        suspend fun call() = http.post("${BuildConfig.SUPABASE_URL}/functions/v1/chat-intent") {
            header("Authorization", "Bearer $token")
            header("apikey", BuildConfig.SUPABASE_ANON_KEY)
            setBody(TextContent(body.toString(), ContentType.Application.Json))
        }
        // A function that has been idle can fail its first start (5xx): try once more.
        val response = call().let { if (it.status.value >= 500) call() else it }
        val json = runCatching { Json.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull()
        if (response.status.value != 200 || json == null) {
            throw ChatServiceException(json?.optStr("error") ?: "HTTP_${response.status.value}")
        }
        return parseUnderstanding(json)
    }

    override suspend fun clinicInfo(): ClinicInfo {
        val s = AuthRepository.loadClinicSettings().getOrThrow()
        // Opening hours live in the FAQ table (OPENING_HOURS), English line only.
        val hours = runCatching { faq() }.getOrNull()
            ?.firstOrNull { it.category == "OPENING_HOURS" }?.answer?.lineSequence()?.firstOrNull()
        return ClinicInfo(
            name = s?.clinicName?.takeIf { it.isNotBlank() } ?: "SmartCare Clinic",
            address = s?.address,
            phone = s?.phone,
            hours = hours,
            cancelCutoffHours = s?.cancelCutoffHours ?: 24,
            maxActive = s?.maxActiveAppointments,
        )
    }

    override suspend fun faq(): List<FaqEntry> {
        val rows = rpcCall("get_chat_faq") as? JsonArray ?: return emptyList()
        return rows.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            FaqEntry(
                faqId = o.optInt("faq_id") ?: return@mapNotNull null,
                category = o.optStr("category").orEmpty(),
                question = o.optStr("question") ?: return@mapNotNull null,
                answer = o.optStr("answer") ?: return@mapNotNull null,
            )
        }
    }

    override suspend fun myActiveAppointments(): List<ApptOption> =
        AppointmentRepository.getMyAppointments().getOrThrow()
            .filter { it.bookingStatus in ApptKit.ACTIVE_BOOKING }
            .mapNotNull { a ->
                val start = parseClinicTime(a.slotStart) ?: return@mapNotNull null
                ApptOption(a.appointmentId, a.doctorName, start)
            }
            .filter { it.start.isAfter(now()) }
            .sortedBy { it.start }

    // ---------- booking ----------

    /** One open slot with how many places are left. */
    private data class OpenSlot(
        val slotId: Int, val doctorId: Int, val doctorName: String, val specialty: String?,
        val start: LocalDateTime, val placesLeft: Int,
    )

    private val slotLock = Mutex()
    private var slotCache: List<OpenSlot>? = null
    private var slotCacheAt = 0L

    /**
     * Open future slots for the next [DAYS_AHEAD] days, read the same way as the booking
     * screen (appointment_slot + get_slot_booked_counts). Kept for 30 seconds so one
     * booking chat does not reload at every step; cleared after every book or cancel.
     */
    private suspend fun openSlots(): List<OpenSlot> = slotLock.withLock {
        val fresh = slotCache?.takeIf { System.currentTimeMillis() - slotCacheAt < CACHE_MS }
        if (fresh != null) return@withLock fresh
        val nowKl = now()
        val today = nowKl.toLocalDate()
        val rows = SupabaseProvider.client.postgrest.from("appointment_slot")
            .select(Columns.raw("slot_id, doctor_id, slot_start, capacity, slot_status, doctor(full_name, specialization)")) {
                filter {
                    eq("slot_status", "OPEN")
                    gte("slot_start", today.atStartOfDay().toString())
                }
            }
            .decodeList<JsonObject>()
        val booked = AppointmentRepository.getSlotBookedCounts().getOrThrow()
        val list = rows.mapNotNull { row ->
            val slotId = row.optInt("slot_id") ?: return@mapNotNull null
            val doctorId = row.optInt("doctor_id") ?: return@mapNotNull null
            val start = parseClinicTime(row.optStr("slot_start")) ?: return@mapNotNull null
            if (!start.isAfter(nowKl) || !start.toLocalDate().isBefore(today.plusDays(DAYS_AHEAD))) return@mapNotNull null
            val doctor = row["doctor"] as? JsonObject
            OpenSlot(
                slotId = slotId,
                doctorId = doctorId,
                doctorName = doctor?.optStr("full_name") ?: return@mapNotNull null,
                specialty = doctor.optStr("specialization"),
                start = start,
                placesLeft = (row.optInt("capacity") ?: 1) - (booked[slotId] ?: 0),
            )
        }.sortedBy { it.start }
        slotCache = list
        slotCacheAt = System.currentTimeMillis()
        list
    }

    private suspend fun forgetSlots() = slotLock.withLock { slotCache = null }

    override suspend fun freeDays(from: LocalDate, days: Int): List<LocalDate> {
        val last = from.plusDays(days.toLong())
        return openSlots().filter { it.placesLeft > 0 }
            .map { it.start.toLocalDate() }
            .filter { !it.isBefore(from) && it.isBefore(last) }
            .distinct()
    }

    override suspend fun doctorsOn(date: LocalDate): List<DoctorOption> =
        openSlots().filter { it.start.toLocalDate() == date }
            .groupBy { it.doctorId }
            .map { (id, list) ->
                DoctorOption(id, list.first().doctorName, list.first().specialty, list.count { it.placesLeft > 0 })
            }
            .sortedBy { it.name }

    override suspend fun slots(date: LocalDate, doctorId: Int): List<SlotOption> =
        openSlots().filter { it.start.toLocalDate() == date && it.doctorId == doctorId }
            .map { SlotOption(it.slotId, it.doctorId, it.doctorName, it.start, it.placesLeft > 0) }

    /** Runs only after the patient pressed Confirm. book_appointment checks everything again. */
    override suspend fun book(slotId: Int, reason: String?): Booked = try {
        val done = AppointmentRepository.bookAppointment(slotId, visitReason = reason).getOrThrow()
        Booked(done.appointmentId, done.checkinCode)
    } finally {
        forgetSlots()
    }

    /** Runs only after the patient pressed Confirm. cancel_appointment checks the cut-off again. */
    override suspend fun cancel(appointmentId: Int) = try {
        AppointmentRepository.cancelAppointment(appointmentId, reason = "Cancelled in the SmartCare Assistant").getOrThrow()
    } finally {
        forgetSlots()
    }

    // ---------- reschedule ----------

    /** The same data as the Reschedule screen (get_reschedule_slots), read only. */
    override suspend fun rescheduleOptions(appointmentId: Int): ReschedOptions {
        val o = RescheduleRepository.getOptions(appointmentId).getOrThrow()
        return ReschedOptions(
            currentSlotId = o.slotId,
            doctorId = o.doctorId,
            doctorName = o.doctorName,
            changeUntil = parseClinicTime(o.changeUntil),
            cutoffHours = o.cutoffHours,
            slots = o.slots.mapNotNull { s ->
                val start = parseClinicTime(s.slotStart) ?: return@mapNotNull null
                ReschedSlot(SlotOption(s.slotId, s.doctorId, s.doctorName, start, free = !s.full), s.specialization)
            },
        )
    }

    /** Runs only after the patient pressed Confirm. reschedule_appointment checks everything again. */
    override suspend fun reschedule(appointmentId: Int, newSlotId: Int): Booked = try {
        val done = AppointmentRepository.rescheduleAppointment(appointmentId, newSlotId).getOrThrow()
        Booked(done.newAppointmentId, done.checkinCode)
    } finally {
        forgetSlots()
    }

    // ---------- the patient's own details (read only) ----------

    override suspend fun patientName(): String? =
        AuthRepository.currentAccount()?.takeIf { it.role == "PATIENT" }?.fullName

    /** my_follow_ups: the patient's own follow-ups that are still open. */
    override suspend fun openFollowUps(): List<FollowUpNote> =
        PatientFollowUpRepository.loadMine().getOrThrow()
            .filter { it.isOpen }
            .map { f ->
                FollowUpNote(
                    type = f.type,
                    dueDate = f.dueDate?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() },
                    doctorName = f.doctorName,
                    linked = f.newAppointmentId != null,
                )
            }
            .sortedBy { it.dueDate ?: LocalDate.MAX }

    /** get_visit_records: for a patient it returns only their own finished visits. */
    override suspend fun myVisits(): List<VisitNote> {
        val records = VisitRecordsRepository.load().getOrThrow() as? VisitRecords.Visits ?: return emptyList()
        return records.visits.map { v ->
            VisitNote(
                start = v.start,
                doctorName = v.doctorName,
                complaint = v.complaint,
                diagnosis = v.diagnosis,
                mcStart = v.mcStart,
                mcEnd = v.mcEnd,
                medicines = v.medicines.map { m -> ChatEngine.medicineLine(m.name, m.dose, m.frequency, m.days, m.instructions) },
            )
        }.sortedByDescending { it.start }
    }

    companion object {
        private const val DAYS_AHEAD = 15L
        private const val CACHE_MS = 30_000L

        /** The Edge Function reply (README of chat-intent) as an [Understanding]. */
        fun parseUnderstanding(json: JsonObject): Understanding {
            val slots = json["slots"] as? JsonObject
            fun slot(key: String) = slots?.optStr(key)
            return Understanding(
                intent = json.optStr("intent") ?: "FALLBACK",
                confidence = (json["confidence"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
                source = json.optStr("source") ?: "OWN_MODEL",
                date = slot("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                time = slot("time")?.takeIf { Regex("""\d{2}:\d{2}""").matches(it) },
                doctorId = slots?.optInt("doctor_id"),
                pastDate = (slots?.get("past_date") as? JsonPrimitive)?.booleanOrNull == true,
            )
        }

        /** "2026-12-14T10:30:00" (clinic wall-clock time, any offset after the seconds ignored). */
        fun parseClinicTime(value: String?): LocalDateTime? =
            value?.takeIf { it.length >= 19 }?.let {
                runCatching { LocalDateTime.parse(it.substring(0, 19).replace(' ', 'T')) }.getOrNull()
            }
    }
}
