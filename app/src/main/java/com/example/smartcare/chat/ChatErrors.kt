package com.example.smartcare.chat

import java.util.Locale

/**
 * The one place that turns a failed book / cancel / reschedule call into a chat message.
 *
 * The appointment database functions raise plain English sentences (no codes). Each known
 * sentence (read from the live database with supabase/chatbot_preflight.sql and
 * chatbot_preflight_2.sql) maps to a [Code]; anything else, including raw Supabase or network
 * text, becomes [Code.UNKNOWN] and the generic message. Raw error text is never shown.
 */
object ChatErrors {

    enum class Action { BOOK, CANCEL, RESCHEDULE }

    enum class Code {
        SLOT_UNAVAILABLE,
        MAX_ACTIVE_REACHED,
        PAST_CUTOFF,
        ALREADY_BOOKED,
        NOT_ACTIVE,
        SAME_SLOT,
        NOT_FOUND,
        NOT_ALLOWED,
        NETWORK,
        UNKNOWN,
    }

    /** A code with the message to show; [cutoffHours] is set for [Code.PAST_CUTOFF] when known. */
    data class ChatError(val code: Code, val message: String, val cutoffHours: Int? = null)

    const val GENERIC = "Something went wrong. Please try again or contact the clinic."
    const val NO_INTERNET = "No internet connection. Please check it and try again."

    /**
     * Known sentences, matched case-insensitively anywhere in the error text (Supabase adds
     * hints, codes and the URL after it). Order matters: longer, more specific phrases first.
     * [bookCode] overrides [code] for a booking ("slot not found" means the slot is gone).
     */
    private data class Rule(val phrase: String, val code: Code, val bookCode: Code? = null)

    private val RULES = listOf(
        // book_appointment and reschedule_appointment
        Rule("you have reached the maximum number of active appointments", Code.MAX_ACTIVE_REACHED),
        Rule("you have already booked this appointment slot", Code.ALREADY_BOOKED),
        Rule("you already have an active booking for this slot", Code.ALREADY_BOOKED),
        Rule("this appointment slot is no longer available", Code.SLOT_UNAVAILABLE),
        Rule("this appointment slot has expired", Code.SLOT_UNAVAILABLE),
        Rule("this appointment slot is fully booked", Code.SLOT_UNAVAILABLE),
        Rule("the selected new slot is not available", Code.SLOT_UNAVAILABLE),
        Rule("the selected new slot is fully booked", Code.SLOT_UNAVAILABLE),
        Rule("please select a future appointment slot", Code.SLOT_UNAVAILABLE),
        Rule("please select a different appointment slot", Code.SAME_SLOT),
        Rule("new appointment slot not found", Code.SLOT_UNAVAILABLE),
        Rule("original appointment slot not found", Code.NOT_FOUND),
        Rule("appointment slot not found", Code.NOT_FOUND, bookCode = Code.SLOT_UNAVAILABLE),
        // cancel_appointment and reschedule_appointment
        Rule("cancellation is only allowed at least", Code.PAST_CUTOFF),
        Rule("rescheduling is only allowed at least", Code.PAST_CUTOFF),
        Rule("this appointment is no longer active", Code.NOT_ACTIVE),
        Rule("cannot cancel another patient", Code.NOT_ALLOWED),
        Rule("cannot reschedule another patient", Code.NOT_ALLOWED),
        Rule("appointment not found", Code.NOT_FOUND),
        // all three
        Rule("patient profile not found", Code.NOT_FOUND),
        Rule("only patients can", Code.NOT_ALLOWED),
        Rule("please log in again", Code.NOT_ALLOWED),
    )

    private val CUTOFF_HOURS = Regex("""at least (\d{1,3}) hours""", RegexOption.IGNORE_CASE)

    /** The code for an error text from [action]. Null or unknown text gives [Code.UNKNOWN]. */
    fun codeOf(action: Action, errorText: String?): Code {
        val text = errorText?.lowercase(Locale.ROOT) ?: return Code.UNKNOWN
        val rule = RULES.firstOrNull { text.contains(it.phrase) } ?: return Code.UNKNOWN
        return if (action == Action.BOOK && rule.bookCode != null) rule.bookCode else rule.code
    }

    /** The hours in "...only allowed at least 24 hours before the appointment." */
    fun cutoffHoursIn(errorText: String?): Int? =
        errorText?.let { CUTOFF_HOURS.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /** The message for [code]. [cutoffHours] comes from the error text or clinic_setting. */
    fun messageFor(code: Code, action: Action, cutoffHours: Int? = null): String = when (code) {
        Code.SLOT_UNAVAILABLE -> "That slot was just taken. Pick another time?"
        Code.MAX_ACTIVE_REACHED -> "You already have the maximum active appointments. Cancel one first?"
        Code.PAST_CUTOFF -> {
            val what = if (action == Action.RESCHEDULE) "Changes close" else "Cancellation closes"
            if (cutoffHours != null) "$what $cutoffHours hours before the appointment. Please contact the clinic."
            else "$what before the appointment. Please contact the clinic."
        }
        Code.ALREADY_BOOKED -> "You already have this time booked. You can see it in My appointments."
        Code.NOT_ACTIVE -> "This appointment is no longer active, so it can't be changed."
        Code.SAME_SLOT -> "That is already your current time. Pick a different time?"
        Code.NETWORK -> NO_INTERNET
        Code.NOT_FOUND, Code.NOT_ALLOWED, Code.UNKNOWN -> GENERIC
    }

    /**
     * Everything in one call: what went wrong with [action] and what to say.
     * [settingsCutoffHours] (clinic_setting.cancel_cutoff_hours) is used when the error text
     * has no number.
     */
    fun from(action: Action, error: Throwable, settingsCutoffHours: Int? = null): ChatError {
        if (error is java.io.IOException) return ChatError(Code.NETWORK, NO_INTERNET)
        val text = error.message
        val code = codeOf(action, text)
        val hours = if (code == Code.PAST_CUTOFF) cutoffHoursIn(text) ?: settingsCutoffHours else null
        return ChatError(code, messageFor(code, action, hours), hours)
    }
}
