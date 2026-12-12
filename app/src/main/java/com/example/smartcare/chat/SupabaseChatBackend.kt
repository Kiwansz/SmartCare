package com.example.smartcare.chat

import com.example.smartcare.BuildConfig
import com.example.smartcare.data.AppointmentRepository
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.SupabaseProvider
import com.example.smartcare.data.optInt
import com.example.smartcare.data.optStr
import com.example.smartcare.data.rpcCall
import com.example.smartcare.ui.ApptKit
import io.github.jan.supabase.auth.auth
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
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
 * are used. Booking and cancelling are added in the next step.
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
        val response = http.post("${BuildConfig.SUPABASE_URL}/functions/v1/chat-intent") {
            header("Authorization", "Bearer $token")
            header("apikey", BuildConfig.SUPABASE_ANON_KEY)
            setBody(TextContent(body.toString(), ContentType.Application.Json))
        }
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

    // Step 6 (book and cancel by chat). The engine does not call these while actions are off.
    override suspend fun freeDays(from: LocalDate, days: Int): List<LocalDate> = notYet()
    override suspend fun doctorsOn(date: LocalDate): List<DoctorOption> = notYet()
    override suspend fun slots(date: LocalDate, doctorId: Int): List<SlotOption> = notYet()
    override suspend fun book(slotId: Int): Booked = notYet()
    override suspend fun cancel(appointmentId: Int): Unit = notYet()

    private fun notYet(): Nothing = throw UnsupportedOperationException("Booking by chat is not switched on yet")

    companion object {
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
