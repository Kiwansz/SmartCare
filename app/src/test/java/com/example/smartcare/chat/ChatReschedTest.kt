package com.example.smartcare.chat

import com.example.smartcare.chat.ChatEngine.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Changing an appointment in the chat, and the "talk to staff" answer. */
class ChatReschedTest {

    /** Monday 14 Dec 2026, 10:00 clinic time. */
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0)
    private val fri: LocalDate = LocalDate.of(2026, 12, 18)
    private val mon: LocalDate = LocalDate.of(2026, 12, 21)

    /** The patient's appointment: Dr. Aminah (id 1), Fri 18 Dec 4:20 PM, slot 500. */
    private val appt = ApptOption(41, "Dr. Aminah Yusof", fri.atTime(16, 20))

    private fun slot(id: Int, doctorId: Int, name: String, start: LocalDateTime, free: Boolean = true) =
        ReschedSlot(SlotOption(id, doctorId, name, start, free), "General")

    private inner class Backend : ChatBackend {
        var appointments = mutableListOf(appt)
        var changeUntil: LocalDateTime? = fri.atTime(16, 20).minusHours(24)
        var slots = mutableListOf(
            slot(500, 1, "Dr. Aminah Yusof", fri.atTime(16, 20)),          // the current one
            slot(501, 1, "Dr. Aminah Yusof", mon.atTime(9, 0)),
            slot(502, 1, "Dr. Aminah Yusof", mon.atTime(10, 30), free = false),
            slot(503, 2, "Dr. Farid Hassan", mon.atTime(11, 0)),
            slot(504, 2, "Dr. Farid Hassan", LocalDate.of(2026, 12, 22).atTime(9, 0)),
        )
        var next = Understanding("RESCHEDULE", 0.95)
        var error: Exception? = null
        val optionCalls = mutableListOf<Int>()
        val reschedCalls = mutableListOf<Pair<Int, Int>>()

        override suspend fun understand(text: String) = next
        override suspend fun clinicInfo() = ClinicInfo("SmartCare Clinic", "Melaka", "05-1234567", "Mon to Fri 9 am to 5 pm", 24, 2)
        override suspend fun faq() = emptyList<FaqEntry>()
        override suspend fun freeDays(from: LocalDate, days: Int) = emptyList<LocalDate>()
        override suspend fun doctorsOn(date: LocalDate) = emptyList<DoctorOption>()
        override suspend fun slots(date: LocalDate, doctorId: Int) = emptyList<SlotOption>()
        override suspend fun myActiveAppointments() = appointments.toList()
        override suspend fun book(slotId: Int, reason: String?): Booked = error("must not be called")
        override suspend fun cancel(appointmentId: Int) = error("must not be called")
        override suspend fun rescheduleOptions(appointmentId: Int): ReschedOptions {
            optionCalls += appointmentId
            return ReschedOptions(500, 1, "Dr. Aminah Yusof", changeUntil, 24, slots.toList())
        }
        override suspend fun reschedule(appointmentId: Int, newSlotId: Int): Booked {
            reschedCalls += appointmentId to newSlotId
            error?.let { throw it }
            return Booked(90, "A1B2C3D4E5")
        }
    }

    private val backend = Backend()
    private val engine = ChatEngine(backend, now = { now })

    private fun ChatEngine.Turn.texts() = items.filterIsInstance<BotItem>().joinToString("\n") { it.text }
    private fun ChatEngine.Turn.chipLabels() = items.filterIsInstance<ChipsItem>().flatMap { c -> c.chips.map { it.label } }

    @Test fun typedNewDay_sameDoctorTimes_thenConfirm_changesOnlyAfterConfirm() = runBlocking {
        backend.next = Understanding("RESCHEDULE", 0.93, date = mon)
        var t = engine.onText("tukar ke hari isnin")
        assertEquals("RESCHEDULE", t.intent)
        assertTrue(t.texts().contains("Your appointment: Dr. Aminah Yusof, Fri, 18 Dec at 4:20 PM."))
        assertTrue(t.texts().contains("Free times with Dr. Aminah Yusof on Mon, 21 Dec"))
        val times = t.items.filterIsInstance<ChipsItem>().first().chips
        assertEquals(listOf("9:00 AM", "10:30 AM"), times.map { it.label })
        assertFalse("full time cannot be picked", times[1].enabled)
        assertTrue("another doctor is free that day", t.chipLabels().contains("Other doctors"))

        t = engine.onAction(ChatAction.PickSlot(501))
        assertEquals("CONFIRM_SHOWN", t.outcome)
        val card = t.items.filterIsInstance<ConfirmItem>().single()
        assertEquals(listOf("Dr. Aminah Yusof", "Mon, 21 Dec 2026", "9:00 AM"), card.rows.map { it.value })
        assertEquals("Yes, change it", card.confirmLabel)
        assertTrue("nothing changed before Confirm", backend.reschedCalls.isEmpty())

        t = engine.onAction(ChatAction.Confirm)
        assertEquals("RESCHEDULED", t.outcome)
        assertEquals(listOf(41 to 501), backend.reschedCalls)
        assertEquals("A1B2C3D4E5", t.items.filterIsInstance<SuccessItem>().single().code)
        assertEquals(State.Idle, engine.state)
    }

    @Test fun noDay_asksDay_doctorsDaysFirst_currentSlotLeftOut() = runBlocking {
        val t = engine.onAction(ChatAction.Menu("RESCHEDULE"))
        assertEquals("Which day would you like instead?", t.texts().lines().last())
        val days = t.items.filterIsInstance<ChipsItem>().single().chips.map { (it.action as ChatAction.PickDate).date }
        assertEquals("only Dr. Aminah's free days, not her current Friday slot", listOf(mon), days)
    }

    @Test fun doctorHasNoOtherDays_saysSoBeforeOtherDoctorsDays() = runBlocking {
        backend.slots.removeAll { it.slot.doctorId == 1 && it.slot.slotId != 500 }
        val t = engine.onAction(ChatAction.Menu("RESCHEDULE"))
        assertTrue(t.texts().contains("Dr. Aminah Yusof has no other free times in the next 2 weeks."))
        val days = t.items.filterIsInstance<ChipsItem>().single().chips.map { (it.action as ChatAction.PickDate).date }
        assertEquals(listOf(mon, LocalDate.of(2026, 12, 22)), days)
    }

    @Test fun twoAppointments_asksWhichOne() = runBlocking {
        backend.appointments += ApptOption(42, "Dr. Farid Hassan", LocalDate.of(2026, 12, 23).atTime(9, 0))
        var t = engine.onAction(ChatAction.Menu("RESCHEDULE"))
        assertEquals("Which appointment do you want to change?", t.texts())
        assertEquals(2, t.items.filterIsInstance<AppointmentsItem>().single().appointments.size)
        assertTrue(backend.optionCalls.isEmpty())
        t = engine.onAction(ChatAction.PickAppointment(41))
        assertEquals(listOf(41), backend.optionCalls)
        assertEquals("ASKED_DETAIL", t.outcome)
    }

    @Test fun pastCutoff_noticeAndCallClinic_noPicker() = runBlocking {
        backend.changeUntil = now.minusHours(1)
        val t = engine.onAction(ChatAction.Menu("RESCHEDULE"))
        assertEquals("PAST_CUTOFF", t.outcome)
        assertTrue(t.items.filterIsInstance<NoticeItem>().single().text.contains("24 hours"))
        assertEquals(listOf("Call clinic"), t.chipLabels())
        assertEquals(State.Idle, engine.state)
    }

    @Test fun doctorBusyThatDay_offersOtherDoctors() = runBlocking {
        backend.next = Understanding("RESCHEDULE", 0.9, date = LocalDate.of(2026, 12, 22))
        var t = engine.onText("tukar ke selasa")
        assertTrue(t.texts().contains("Dr. Aminah Yusof has no free time on Tue, 22 Dec."))
        val doctors = t.items.filterIsInstance<DoctorsItem>().single().doctors
        assertEquals(listOf(2), doctors.map { it.doctorId })

        t = engine.onAction(ChatAction.PickDoctor(2))
        assertEquals(listOf("9:00 AM"), t.items.filterIsInstance<ChipsItem>().first().chips.map { it.label })
        t = engine.onAction(ChatAction.PickSlot(504))
        assertEquals("Dr. Farid Hassan", t.items.filterIsInstance<ConfirmItem>().single().rows[0].value)
    }

    @Test fun keepCurrent_changesNothing() = runBlocking {
        backend.next = Understanding("RESCHEDULE", 0.93, date = mon, time = "09:00")
        val t0 = engine.onText("tukar ke isnin pukul 9")
        assertEquals("CONFIRM_SHOWN", t0.outcome)
        val t = engine.onAction(ChatAction.Decline)
        assertEquals("Okay, your appointment stays as it is.", t.texts())
        assertTrue(backend.reschedCalls.isEmpty())
    }

    @Test fun typedBatalOnChangeCard_isUnclear() = runBlocking {
        backend.next = Understanding("RESCHEDULE", 0.93, date = mon, time = "09:00")
        engine.onText("tukar ke isnin pukul 9")
        backend.next = Understanding("FALLBACK", 0.2)
        val t = engine.onText("batal")
        assertEquals("ASKED_CONFIRM", t.outcome)
        assertTrue(backend.reschedCalls.isEmpty())
        assertTrue(engine.state is State.ConfirmingResched)
    }

    @Test fun slotTakenMeanwhile_readsTimesAgain() = runBlocking {
        backend.next = Understanding("RESCHEDULE", 0.93, date = mon, time = "09:00")
        engine.onText("tukar ke isnin pukul 9")
        backend.error = Exception("[SC] The selected new slot is fully booked.")
        backend.slots.replaceAll { if (it.slot.slotId == 501) it.copy(slot = it.slot.copy(free = false)) else it }
        val t = engine.onAction(ChatAction.Confirm)
        assertEquals("ERROR_SLOT_UNAVAILABLE", t.outcome)
        assertEquals("times read again", 2, backend.optionCalls.size)
        assertTrue(engine.state is State.CollectingResched)
    }

    @Test fun otherIntentWhileChanging_leavesItAsItIs() = runBlocking {
        engine.onAction(ChatAction.Menu("RESCHEDULE"))
        backend.next = Understanding("CLINIC_INFO", 0.95)
        val t = engine.onText("klinik kat mana")
        assertTrue(t.texts().startsWith("Okay, I've left your appointment as it is."))
        assertEquals(State.Idle, engine.state)
    }

    @Test fun noAppointments() = runBlocking {
        backend.appointments.clear()
        val t = engine.onAction(ChatAction.Menu("RESCHEDULE"))
        assertEquals("NO_APPOINTMENTS", t.outcome)
        assertEquals(listOf("Book appointment"), t.chipLabels())
    }

    @Test fun humanHelp_givesPhoneAndHours() = runBlocking {
        backend.next = Understanding("HUMAN_HELP", 0.9)
        val t = engine.onText("nak cakap dengan staff")
        assertTrue(t.texts().contains("call the clinic at 05-1234567"))
        assertTrue(t.texts().contains("Hours: Mon to Fri 9 am to 5 pm"))
        assertEquals(listOf("Call clinic", "Clinic info"), t.chipLabels())
        assertNull(t.items.filterIsInstance<ConfirmItem>().firstOrNull())
    }
}
