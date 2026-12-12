package com.example.smartcare.chat

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Step 5: reading the Edge Function reply, what is saved in the log, actions still off. */
class ChatConnectTest {

    private fun parse(text: String) = SupabaseChatBackend.parseUnderstanding(Json.parseToJsonElement(text).jsonObject)

    @Test fun edgeReply_fullSlots() {
        val u = parse("""{ "intent": "BOOK", "confidence": 0.912, "source": "OWN_MODEL",
            "slots": { "date": "2026-12-14", "time": "15:00", "doctor_name": "Dr Aminah", "doctor_id": 3,
                       "part_of_day": "PM", "week": null, "past_date": false } }""")
        assertEquals("BOOK", u.intent)
        assertEquals(0.912, u.confidence, 1e-9)
        assertEquals(LocalDate.of(2026, 12, 14), u.date)
        assertEquals("15:00", u.time)
        assertEquals(3, u.doctorId)
        assertFalse(u.pastDate)
    }

    @Test fun edgeReply_ruleFallbackAndPastDate() {
        val u = parse("""{ "intent": "FALLBACK", "confidence": 0, "source": "RULE_FALLBACK",
            "slots": { "date": null, "time": null, "doctor_id": null, "past_date": true } }""")
        assertEquals("FALLBACK", u.intent)
        assertEquals("RULE_FALLBACK", u.source)
        assertNull(u.date)
        assertTrue(u.pastDate)
    }

    @Test fun edgeReply_missingOrOddFields_safeDefaults() {
        val u = parse("""{ "slots": { "date": "not a date", "time": "3pm" } }""")
        assertEquals("FALLBACK", u.intent)
        assertEquals(0.0, u.confidence, 0.0)
        assertNull(u.date)
        assertNull(u.time)
    }

    @Test fun clinicTime() {
        assertEquals(LocalDateTime.of(2026, 12, 14, 10, 30), SupabaseChatBackend.parseClinicTime("2026-12-14T10:30:00"))
        assertEquals(LocalDateTime.of(2026, 12, 14, 10, 30), SupabaseChatBackend.parseClinicTime("2026-12-14 10:30:00+00"))
        assertNull(SupabaseChatBackend.parseClinicTime("2026-12-14"))
        assertNull(SupabaseChatBackend.parseClinicTime(null))
    }

    @Test fun logText_neverContainsCheckInCode() {
        val text = ChatLog.botText(listOf(
            BotItem("Done!"),
            SuccessItem("Appointment booked", "Dr. Aminah Yusof · Mon, 14 Dec 2026 · 10:30 AM", "K7M2QX"),
            ChipsItem(ChatEngine.menuChips()),
        ))!!
        assertTrue(text.startsWith("Done!\nAppointment booked: Dr. Aminah Yusof"))
        assertFalse(text.contains("K7M2QX"))
        assertFalse("chip labels are not bot words", text.contains("FAQ"))
    }

    @Test fun logText_emptyTurn_isNull() {
        assertNull(ChatLog.botText(emptyList()))
        assertNull(ChatLog.botText(listOf(ChipsItem(ChatEngine.menuChips()))))
        assertEquals(2000, ChatLog.botText(listOf(BotItem("x".repeat(3000))))!!.length)
    }

    private class NoActionsBackend : ChatBackend {
        var next = Understanding("BOOK", 0.95, date = LocalDate.of(2026, 12, 14))
        override suspend fun understand(text: String) = next
        override suspend fun clinicInfo() = ClinicInfo("SmartCare Clinic", null, "05-1234567", null, 24)
        override suspend fun faq() = emptyList<FaqEntry>()
        override suspend fun freeDays(from: LocalDate, days: Int): List<LocalDate> = error("must not be called")
        override suspend fun doctorsOn(date: LocalDate): List<DoctorOption> = error("must not be called")
        override suspend fun slots(date: LocalDate, doctorId: Int): List<SlotOption> = error("must not be called")
        override suspend fun myActiveAppointments() = emptyList<ApptOption>()
        override suspend fun book(slotId: Int): Booked = error("must not be called")
        override suspend fun cancel(appointmentId: Int) = error("must not be called")
        override suspend fun rescheduleOptions(appointmentId: Int): ReschedOptions = error("must not be called")
        override suspend fun reschedule(appointmentId: Int, newSlotId: Int): Booked = error("must not be called")
    }

    @Test fun actionsOff_bookAndCancelPointToScreens() = runBlocking {
        val backend = NoActionsBackend()
        val engine = ChatEngine(backend, now = { LocalDateTime.of(2026, 12, 13, 9, 0) }, actions = false)
        var t = engine.onText("nak book esok")
        assertEquals("REDIRECTED", t.outcome)
        assertEquals(ChatAction.OpenBooking, t.items.filterIsInstance<ChipsItem>().single().chips.single().action)
        assertEquals(ChatEngine.State.Idle, engine.state)

        backend.next = Understanding("CANCEL", 0.95)
        t = engine.onText("cancel appointment")
        assertEquals("REDIRECTED", t.outcome)
        assertEquals(ChatAction.OpenMyAppointments, t.items.filterIsInstance<ChipsItem>().single().chips.single().action)

        assertEquals("REDIRECTED", engine.onAction(ChatAction.Menu("BOOK")).outcome)
    }
}
