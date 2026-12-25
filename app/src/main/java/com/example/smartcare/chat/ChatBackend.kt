package com.example.smartcare.chat

import java.time.LocalDate

/**
 * Everything the chat needs from outside: [SupabaseChatBackend] in the app, a stand-in in the
 * unit tests. Network problems are thrown as java.io.IOException;
 * a refused book / cancel is thrown with the database sentence (mapped by [ChatErrors]).
 */
interface ChatBackend {
    suspend fun understand(text: String): Understanding
    suspend fun clinicInfo(): ClinicInfo
    suspend fun faq(): List<FaqEntry>

    /** Days from [from] (up to [days] days) that still have at least one free future slot. */
    suspend fun freeDays(from: LocalDate, days: Int): List<LocalDate>

    /** Doctors with future slots on [date]; [DoctorOption.freeSlots] counts the free ones. */
    suspend fun doctorsOn(date: LocalDate): List<DoctorOption>

    /** Future open slots of [doctorId] on [date], full ones included with free = false. */
    suspend fun slots(date: LocalDate, doctorId: Int): List<SlotOption>

    /** The patient's own active appointments that have not started yet. */
    suspend fun myActiveAppointments(): List<ApptOption>

    /** book_appointment; [reason] is the visit reason shown to the clinic (may be null). */
    suspend fun book(slotId: Int, reason: String?): Booked
    suspend fun cancel(appointmentId: Int)

    /** get_reschedule_slots for one of the patient's own appointments. */
    suspend fun rescheduleOptions(appointmentId: Int): ReschedOptions

    /** reschedule_appointment. Returns the new appointment and its check-in code. */
    suspend fun reschedule(appointmentId: Int, newSlotId: Int): Booked

    /** The patient's name for the greeting; null when it cannot be read. */
    suspend fun patientName(): String? = null

    /** The patient's open follow-ups, soonest due first. */
    suspend fun openFollowUps(): List<FollowUpNote> = emptyList()

    /** The patient's own finished visits, newest first. */
    suspend fun myVisits(): List<VisitNote> = emptyList()
}
