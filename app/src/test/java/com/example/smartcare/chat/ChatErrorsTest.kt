package com.example.smartcare.chat

import com.example.smartcare.chat.ChatErrors.Action
import com.example.smartcare.chat.ChatErrors.Code
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Every sentence the live appointment functions raise (supabase/chatbot_preflight.sql and
 * chatbot_preflight_2.sql, 13 Dec 2026), with the code and message the chat must show.
 */
class ChatErrorsTest {

    private fun code(action: Action, sentence: String) = ChatErrors.codeOf(action, sentence)

    // ---------- book_appointment ----------

    @Test fun book_allSentences() {
        val expected = listOf(
            "Please log in again." to Code.NOT_ALLOWED,
            "Only patients can book appointments." to Code.NOT_ALLOWED,
            "Patient profile not found." to Code.NOT_FOUND,
            "Appointment slot not found." to Code.SLOT_UNAVAILABLE,
            "This appointment slot is no longer available." to Code.SLOT_UNAVAILABLE,
            "This appointment slot has expired." to Code.SLOT_UNAVAILABLE,
            "Visit reason must not exceed 255 characters." to Code.UNKNOWN,
            "Clinic appointment settings are unavailable." to Code.UNKNOWN,
            "You have reached the maximum number of active appointments." to Code.MAX_ACTIVE_REACHED,
            "You have already booked this appointment slot." to Code.ALREADY_BOOKED,
            "This appointment slot is fully booked." to Code.SLOT_UNAVAILABLE,
        )
        expected.forEach { (sentence, c) -> assertEquals(sentence, c, code(Action.BOOK, sentence)) }
    }

    // ---------- cancel_appointment ----------

    @Test fun cancel_allSentences() {
        val expected = listOf(
            "Please log in again." to Code.NOT_ALLOWED,
            "Only patients can cancel appointments." to Code.NOT_ALLOWED,
            "Patient profile not found." to Code.NOT_FOUND,
            "Appointment not found." to Code.NOT_FOUND,
            "You cannot cancel another patient's appointment." to Code.NOT_ALLOWED,
            "This appointment is no longer active." to Code.NOT_ACTIVE,
            "Appointment slot not found." to Code.NOT_FOUND,
            "Clinic cancellation settings are unavailable." to Code.UNKNOWN,
            "Cancellation is only allowed at least 24 hours before the appointment." to Code.PAST_CUTOFF,
            "Cancellation reason must not exceed 255 characters." to Code.UNKNOWN,
        )
        expected.forEach { (sentence, c) -> assertEquals(sentence, c, code(Action.CANCEL, sentence)) }
    }

    // ---------- reschedule_appointment ----------

    @Test fun reschedule_allSentences() {
        val expected = listOf(
            "Please log in again." to Code.NOT_ALLOWED,
            "Only patients can reschedule appointments." to Code.NOT_ALLOWED,
            "Patient profile not found." to Code.NOT_FOUND,
            "Appointment not found." to Code.NOT_FOUND,
            "You cannot reschedule another patient's appointment." to Code.NOT_ALLOWED,
            "This appointment is no longer active." to Code.NOT_ACTIVE,
            "Please select a different appointment slot." to Code.SAME_SLOT,
            "Original appointment slot not found." to Code.NOT_FOUND,
            "New appointment slot not found." to Code.SLOT_UNAVAILABLE,
            "The selected new slot is not available." to Code.SLOT_UNAVAILABLE,
            "Please select a future appointment slot." to Code.SLOT_UNAVAILABLE,
            "Clinic appointment settings are unavailable." to Code.UNKNOWN,
            "Rescheduling is only allowed at least 24 hours before the appointment." to Code.PAST_CUTOFF,
            "You have reached the maximum number of active appointments." to Code.MAX_ACTIVE_REACHED,
            "You already have an active booking for this slot." to Code.ALREADY_BOOKED,
            "The selected new slot is fully booked." to Code.SLOT_UNAVAILABLE,
        )
        expected.forEach { (sentence, c) -> assertEquals(sentence, c, code(Action.RESCHEDULE, sentence)) }
    }

    // ---------- messages (task section 6) ----------

    @Test fun messages_section6() {
        assertEquals("That slot was just taken. Pick another time?",
            ChatErrors.messageFor(Code.SLOT_UNAVAILABLE, Action.BOOK))
        assertEquals("You already have the maximum active appointments. Cancel one first?",
            ChatErrors.messageFor(Code.MAX_ACTIVE_REACHED, Action.BOOK))
        assertEquals("Cancellation closes 24 hours before the appointment. Please contact the clinic.",
            ChatErrors.messageFor(Code.PAST_CUTOFF, Action.CANCEL, 24))
        for (c in listOf(Code.NOT_FOUND, Code.NOT_ALLOWED, Code.UNKNOWN)) {
            assertEquals(ChatErrors.GENERIC, ChatErrors.messageFor(c, Action.CANCEL))
        }
    }

    @Test fun pastCutoff_hoursFromErrorText() {
        val e = ChatErrors.from(Action.CANCEL,
            RuntimeException("Cancellation is only allowed at least 48 hours before the appointment."), 24)
        assertEquals(Code.PAST_CUTOFF, e.code)
        assertEquals(48, e.cutoffHours)
        assertEquals("Cancellation closes 48 hours before the appointment. Please contact the clinic.", e.message)
    }

    @Test fun pastCutoff_hoursFromSettingsWhenTextHasNone() {
        val e = ChatErrors.from(Action.RESCHEDULE,
            RuntimeException("Rescheduling is only allowed at least hours before the appointment."), 12)
        assertEquals(Code.PAST_CUTOFF, e.code)
        assertEquals("Changes close 12 hours before the appointment. Please contact the clinic.", e.message)
    }

    @Test fun pastCutoff_noNumberAnywhere() {
        val e = ChatErrors.from(Action.CANCEL,
            RuntimeException("Cancellation is only allowed at least hours before the appointment."))
        assertEquals("Cancellation closes before the appointment. Please contact the clinic.", e.message)
    }

    // ---------- raw text never leaks ----------

    @Test fun supabaseDetailsAfterTheSentence_stillMatch() {
        val raw = "This appointment slot is fully booked.\nHint: null\nDetails: null\nCode: P0001\n" +
            "URL: https://example.supabase.co/rest/v1/rpc/book_appointment\nHeaders: [apikey=..., Authorization=...]"
        val e = ChatErrors.from(Action.BOOK, RuntimeException(raw))
        assertEquals(Code.SLOT_UNAVAILABLE, e.code)
        assertEquals("That slot was just taken. Pick another time?", e.message)
    }

    @Test fun unknownAndRawText_generic() {
        val raw = "permission denied for function book_appointment\nURL: https://example.supabase.co/rest/v1/rpc"
        for (text in listOf(raw, "Something odd", "", "[SC] Chat not found. Please open the assistant again.")) {
            val e = ChatErrors.from(Action.BOOK, RuntimeException(text))
            assertEquals(text, Code.UNKNOWN, e.code)
            assertEquals(ChatErrors.GENERIC, e.message)
            assertFalse(e.message.contains("supabase"))
        }
        assertEquals(Code.UNKNOWN, ChatErrors.codeOf(Action.CANCEL, null))
        assertEquals(ChatErrors.GENERIC, ChatErrors.from(Action.CANCEL, RuntimeException()).message)
    }

    @Test fun network_noInternetMessage() {
        val e = ChatErrors.from(Action.BOOK, java.io.IOException("Unable to resolve host"))
        assertEquals(Code.NETWORK, e.code)
        assertEquals(ChatErrors.NO_INTERNET, e.message)
    }

    @Test fun caseDoesNotMatter() {
        assertEquals(Code.MAX_ACTIVE_REACHED,
            code(Action.BOOK, "YOU HAVE REACHED THE MAXIMUM NUMBER OF ACTIVE APPOINTMENTS."))
    }

    @Test fun cutoffHoursIn() {
        assertEquals(24, ChatErrors.cutoffHoursIn("Cancellation is only allowed at least 24 hours before the appointment."))
        assertNull(ChatErrors.cutoffHoursIn("Appointment not found."))
        assertNull(ChatErrors.cutoffHoursIn(null))
    }
}
