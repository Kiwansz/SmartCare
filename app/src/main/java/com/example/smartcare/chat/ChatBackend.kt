package com.example.smartcare.chat

import java.time.LocalDate

/**
 * Everything the chat needs from outside. Step 4 uses [FakeChatBackend] (no network, no
 * real data). The next step adds a Supabase version that calls the chat-intent Edge Function
 * and the existing appointment functions. Network problems are thrown as java.io.IOException;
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

    suspend fun book(slotId: Int): Booked
    suspend fun cancel(appointmentId: Int)
}
