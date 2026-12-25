package com.example.smartcare.chat

import com.example.smartcare.chat.ChatEngine.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** The dialogue (task section 5 and 12): collect, confirm, cancel the flow, interrupt, safety. */
class ChatEngineTest {

    /** Monday 14 Dec 2026, 10:00 clinic time. */
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0)
    private val tomorrow: LocalDate = now.toLocalDate().plusDays(1)

    private class TestBackend(private val today: LocalDate) : ChatBackend {
        var next = Understanding("FALLBACK", 0.3)
        val understood = mutableListOf<String>()
        val bookCalls = mutableListOf<Int>()
        val bookReasons = mutableListOf<String?>()
        val cancelCalls = mutableListOf<Int>()
        var bookError: Exception? = null
        var cancelError: Exception? = null
        var appointments = mutableListOf<ApptOption>()

        override suspend fun understand(text: String): Understanding { understood += text; return next }
        var maxActive: Int? = 2
        override suspend fun clinicInfo() = ClinicInfo("SmartCare Clinic", "Melaka", "05-1234567", "Mon to Fri", 24, maxActive)
        override suspend fun faq() = listOf(
            FaqEntry(1, "BOOKING", "How do I book an appointment? / Macam mana nak buat temujanji?", "Tap Book."),
            FaqEntry(2, "WHAT_TO_BRING", "What should I bring to my appointment? / Apa yang perlu dibawa?", "Bring your IC."),
        )
        override suspend fun freeDays(from: LocalDate, days: Int) = listOf(today.plusDays(1), today.plusDays(2))
        override suspend fun doctorsOn(date: LocalDate) = listOf(
            DoctorOption(1, "Dr. Aminah Yusof", "General", 2),
            DoctorOption(2, "Dr. Farid Hassan", "General", 0),
        )
        override suspend fun slots(date: LocalDate, doctorId: Int) = listOf(
            SlotOption(date.dayOfMonth * 100 + 1, doctorId, "Dr. Aminah Yusof", date.atTime(9, 0), free = true),
            SlotOption(date.dayOfMonth * 100 + 2, doctorId, "Dr. Aminah Yusof", date.atTime(10, 30), free = true),
            SlotOption(date.dayOfMonth * 100 + 3, doctorId, "Dr. Aminah Yusof", date.atTime(14, 0), free = false),
        )
        override suspend fun myActiveAppointments() = appointments.toList()
        override suspend fun book(slotId: Int, reason: String?): Booked { bookCalls += slotId; bookReasons += reason; bookError?.let { throw it }; return Booked(77, "K7M2QX") }
        override suspend fun cancel(appointmentId: Int) { cancelCalls += appointmentId; cancelError?.let { throw it } }
        override suspend fun rescheduleOptions(appointmentId: Int): ReschedOptions = error("not used here")
        override suspend fun reschedule(appointmentId: Int, newSlotId: Int): Booked = error("not used here")
    }

    private val backend = TestBackend(now.toLocalDate())
    private val engine = ChatEngine(backend, now = { now })

    private fun ChatEngine.Turn.texts() = items.filterIsInstance<BotItem>().joinToString("\n") { it.text }
    private fun ChatEngine.Turn.chipLabels() = items.filterIsInstance<ChipsItem>().flatMap { c -> c.chips.map { it.label } }

    // ---------- booking ----------

    @Test fun book_collectThenConfirm_booksOnlyAfterConfirm() = runBlocking {
        backend.next = Understanding("BOOK", 0.93, date = tomorrow)
        var t = engine.onText("nak buat appointment esok")
        assertEquals("ASKED_DETAIL", t.outcome)
        assertEquals("BOOK", t.intent)
        val doctors = t.items.filterIsInstance<DoctorsItem>().single().doctors
        assertEquals(listOf(1), doctors.map { it.doctorId }) // the doctor with no free slot is left out

        t = engine.onAction(ChatAction.PickDoctor(1))
        assertTrue(t.texts().contains("Free slots for Tue, 15 Dec"))
        val slotChips = t.items.filterIsInstance<ChipsItem>().first().chips
        assertEquals(listOf("9:00 AM", "10:30 AM", "2:00 PM"), slotChips.map { it.label })
        assertFalse("full slot cannot be picked", slotChips[2].enabled)

        t = engine.onAction(ChatAction.PickSlot(1502))
        assertEquals("CONFIRM_SHOWN", t.outcome)
        val card = t.items.filterIsInstance<ConfirmItem>().single()
        assertEquals(listOf("Dr. Aminah Yusof", "Tue, 15 Dec 2026", "10:30 AM"), card.rows.map { it.value })
        assertTrue(engine.state is State.ConfirmingBook)
        assertTrue("nothing booked before Confirm", backend.bookCalls.isEmpty())

        t = engine.onAction(ChatAction.Confirm)
        assertEquals("BOOKED", t.outcome)
        assertEquals(listOf(1502), backend.bookCalls)
        assertEquals("K7M2QX", t.items.filterIsInstance<SuccessItem>().single().code)
        assertEquals(State.Idle, engine.state)
    }

    @Test fun book_atLimit_saysSoBeforeAskingAnything() = runBlocking {
        backend.appointments += ApptOption(5, "Dr. Aminah Yusof", now.plusDays(3))
        backend.appointments += ApptOption(6, "Dr. Farid Hassan", now.plusDays(4))
        backend.next = Understanding("BOOK", 0.95, date = tomorrow)
        val t = engine.onText("nak book esok")
        assertEquals("ERROR_MAX_ACTIVE_REACHED", t.outcome)
        assertTrue(t.items.none { it is DoctorsItem })
        assertEquals(listOf("My appointments", "Cancel appointment"), t.chipLabels())
        assertEquals(State.Idle, engine.state)
        assertTrue(backend.bookCalls.isEmpty())
    }

    @Test fun book_belowLimitOrLimitUnknown_carriesOn() = runBlocking {
        backend.appointments += ApptOption(5, "Dr. Aminah Yusof", now.plusDays(3))
        assertEquals("ASKED_DETAIL", engine.onAction(ChatAction.Menu("BOOK")).outcome)
        // Limit not known: carry on, book_appointment checks it again.
        backend.maxActive = null
        backend.appointments += ApptOption(6, "Dr. Farid Hassan", now.plusDays(4))
        val fresh = ChatEngine(backend, now = { now }) // clinic info is cached per chat
        assertEquals("ASKED_DETAIL", fresh.onAction(ChatAction.Menu("BOOK")).outcome)
    }

    @Test fun book_allDetailsTyped_goesStraightToConfirm() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "10:30", doctorId = 1)
        val t = engine.onText("book dr aminah esok 10.30 pagi")
        assertEquals("CONFIRM_SHOWN", t.outcome)
        assertTrue(backend.bookCalls.isEmpty())
    }

    @Test fun book_timeNotFree_showsFreeTimes() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "14:00", doctorId = 1)
        val t = engine.onText("book dr aminah esok 2 petang")
        assertTrue(t.texts().contains("2:00 PM is not free."))
        assertTrue(engine.state is State.CollectingBook)
    }

    @Test fun book_noDate_asksDay() = runBlocking {
        backend.next = Understanding("BOOK", 0.9)
        val t = engine.onText("nak book doktor")
        assertTrue(t.texts().contains("Which day"))
        assertEquals(listOf("Tomorrow", "Wed, 16 Dec"), t.chipLabels())
    }

    @Test fun book_pastDate_isRefusedAndAsksAgain() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, pastDate = true)
        val t = engine.onText("book semalam")
        assertTrue(t.texts().contains("already passed"))
        assertTrue(t.texts().contains("Which day"))
    }

    @Test fun book_typedYesAndNo() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "09:00", doctorId = 1)
        engine.onText("book esok 9 pagi dr aminah")
        assertEquals("DECLINED", engine.onText("tak").outcome)
        assertTrue(backend.bookCalls.isEmpty())

        engine.onText("book esok 9 pagi dr aminah")
        assertEquals("BOOKED", engine.onText("ya").outcome)
        assertEquals(listOf(1501), backend.bookCalls)
    }

    @Test fun book_declineButton_booksNothing() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "09:00", doctorId = 1)
        engine.onText("book")
        val t = engine.onAction(ChatAction.Decline)
        assertTrue(t.texts().contains("didn't book anything"))
        assertTrue(backend.bookCalls.isEmpty())
        assertEquals(State.Idle, engine.state)
    }

    @Test fun book_slotTaken_saysSoAndShowsTimesAgain() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "09:00", doctorId = 1)
        engine.onText("book")
        backend.bookError = RuntimeException("This appointment slot is fully booked.")
        val t = engine.onAction(ChatAction.Confirm)
        assertEquals("ERROR_SLOT_UNAVAILABLE", t.outcome)
        assertTrue(t.texts().startsWith("That slot was just taken. Pick another time?"))
        assertTrue(t.texts().contains("Free slots for"))
        assertTrue(engine.state is State.CollectingBook)
    }

    @Test fun book_limitReached_friendlyMessage() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "09:00", doctorId = 1)
        engine.onText("book")
        backend.bookError = RuntimeException("You have reached the maximum number of active appointments.")
        val t = engine.onAction(ChatAction.Confirm)
        assertEquals("You already have the maximum active appointments. Cancel one first?", t.texts())
        assertEquals(State.Idle, engine.state)
    }

    @Test fun networkError_isPassedUp_andStateKeptForRetry() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "09:00", doctorId = 1)
        engine.onText("book")
        backend.bookError = IOException("timeout")
        try {
            engine.onAction(ChatAction.Confirm)
            throw AssertionError("expected IOException")
        } catch (_: IOException) {
        }
        assertTrue(engine.state is State.ConfirmingBook)
        backend.bookError = null
        assertEquals("BOOKED", engine.onAction(ChatAction.Confirm).outcome)
    }

    // ---------- interrupt, stop, low confidence ----------

    @Test fun interrupt_newIntentStopsTheBooking() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow)
        engine.onText("book esok")
        backend.next = Understanding("CLINIC_INFO", 0.95)
        val t = engine.onText("klinik buka pukul berapa")
        assertTrue(t.texts().startsWith("Okay, I've stopped the booking."))
        assertTrue(t.texts().contains("SmartCare Clinic"))
        assertEquals(State.Idle, engine.state)
    }

    @Test fun collecting_typedDetailIsUsed() = runBlocking {
        backend.next = Understanding("BOOK", 0.9)
        engine.onText("nak book")
        backend.next = Understanding("FALLBACK", 0.4, date = tomorrow)
        val t = engine.onText("esok")
        assertTrue(t.items.any { it is DoctorsItem })
    }

    @Test fun collecting_stopWord_endsFlow() = runBlocking {
        backend.next = Understanding("BOOK", 0.9)
        engine.onText("nak book")
        val t = engine.onText("tak jadi")
        assertEquals("STOPPED", t.outcome)
        assertEquals(State.Idle, engine.state)
    }

    @Test fun lowConfidenceWriteIntent_neverStartsAFlow() = runBlocking {
        backend.next = Understanding("CANCEL", 0.55)
        val t = engine.onText("hmm appointment")
        assertEquals("FALLBACK", t.outcome)
        assertEquals(listOf("Book", "My appointments", "Clinic info", "FAQ"), t.chipLabels())
        assertEquals(State.Idle, engine.state)
        assertTrue(backend.cancelCalls.isEmpty())
    }

    @Test fun staleTap_doesNothing() = runBlocking {
        val t = engine.onAction(ChatAction.PickSlot(1501))
        assertEquals("EXPIRED", t.outcome)
        assertEquals("EXPIRED", engine.onAction(ChatAction.Confirm).outcome)
        assertTrue(backend.bookCalls.isEmpty())
    }

    @Test fun emptyText_noReply_noModelCall() = runBlocking {
        assertTrue(engine.onText("   ").items.isEmpty())
        assertTrue(backend.understood.isEmpty())
    }

    // ---------- safety ----------

    @Test fun symptom_neverAdvice_noModelCall() = runBlocking {
        engine.preload()
        val t = engine.onText("saya demam dan sakit kepala")
        assertEquals("SAFETY_SYMPTOM", t.outcome)
        val card = t.items.filterIsInstance<SafetyItem>().single()
        assertEquals("I can't give medical advice", card.title)
        assertTrue(card.text.startsWith("Please see a doctor or call the clinic."))
        assertEquals("05-1234567", card.clinicPhone)
        assertFalse(card.emergency)
        assertTrue(backend.understood.isEmpty())
    }

    @Test fun emergency_showsCall999_andDropsPendingConfirm() = runBlocking {
        backend.next = Understanding("BOOK", 0.9, date = tomorrow, time = "09:00", doctorId = 1)
        engine.onText("book")
        val t = engine.onText("sakit dada teruk")
        assertEquals("SAFETY_EMERGENCY", t.outcome)
        assertTrue(t.items.filterIsInstance<SafetyItem>().single().emergency)
        assertEquals(State.Idle, engine.state)
        assertEquals("EXPIRED", engine.onAction(ChatAction.Confirm).outcome)
        assertTrue(backend.bookCalls.isEmpty())
    }

    // ---------- cancelling ----------

    private fun appt(id: Int, start: LocalDateTime) = ApptOption(id, "Dr. Tan Mei Ling", start)

    @Test fun cancel_insideCutoff_notOfferedAndNothingCancelled() = runBlocking {
        backend.appointments = mutableListOf(appt(5, tomorrow.atTime(9, 0))) // 23 hours away
        backend.next = Understanding("CANCEL", 0.9, date = tomorrow)
        val t = engine.onText("batalkan temujanji esok")
        assertEquals("PAST_CUTOFF", t.outcome)
        assertEquals("Cancellation closes 24 hours before the appointment. Please contact the clinic.",
            t.items.filterIsInstance<NoticeItem>().single().text)
        assertTrue(backend.cancelCalls.isEmpty())
    }

    @Test fun cancel_exactlyAtCutoff_isAllowed() = runBlocking {
        backend.appointments = mutableListOf(appt(5, now.plusHours(24)))
        backend.next = Understanding("CANCEL", 0.9)
        assertEquals("CONFIRM_SHOWN", engine.onText("cancel").outcome)
    }

    @Test fun cancel_pickConfirm_cancelsOnlyAfterConfirm() = runBlocking {
        backend.appointments = mutableListOf(appt(5, now.plusDays(3)), appt(6, now.plusDays(5)))
        backend.next = Understanding("CANCEL", 0.9)
        var t = engine.onText("cancel my appointment")
        assertEquals(2, t.items.filterIsInstance<AppointmentsItem>().single().appointments.size)
        t = engine.onAction(ChatAction.PickAppointment(6))
        assertEquals("Cancel this appointment?", t.items.filterIsInstance<ConfirmItem>().single().title)
        assertTrue(backend.cancelCalls.isEmpty())

        // "batal" on a cancel card is unclear: it must not cancel.
        backend.next = Understanding("CANCEL", 0.9)
        t = engine.onText("batal")
        assertEquals("ASKED_CONFIRM", t.outcome)
        assertTrue(backend.cancelCalls.isEmpty())

        t = engine.onAction(ChatAction.Confirm)
        assertEquals("CANCELLED", t.outcome)
        assertEquals(listOf(6), backend.cancelCalls)
    }

    @Test fun cancel_refusedByDatabase_showsCutoffNotice() = runBlocking {
        backend.appointments = mutableListOf(appt(5, now.plusDays(3)))
        backend.next = Understanding("CANCEL", 0.9)
        engine.onText("cancel")
        backend.cancelError = RuntimeException("Cancellation is only allowed at least 48 hours before the appointment.")
        val t = engine.onAction(ChatAction.Confirm)
        assertEquals("ERROR_PAST_CUTOFF", t.outcome)
        assertTrue(t.items.filterIsInstance<NoticeItem>().single().text.startsWith("Cancellation closes 48 hours"))
    }

    @Test fun cancel_nothingToCancel() = runBlocking {
        backend.next = Understanding("CANCEL", 0.9)
        assertEquals("NO_APPOINTMENTS", engine.onText("cancel").outcome)
    }

    // ---------- answers from tables ----------

    @Test fun faq_matchingQuestionIsAnswered_otherwiseListed() = runBlocking {
        backend.next = Understanding("FAQ", 0.9)
        assertEquals("Bring your IC.", engine.onText("what should I bring to the appointment").texts())
        val t = engine.onText("soalan lazim")
        assertEquals(listOf("How do I book an appointment?", "What should I bring to my appointment?"), t.chipLabels())
        assertNotNull(engine.onAction(ChatAction.ShowFaq(1)).texts())
    }

    @Test fun viewAppointments_listsThem() = runBlocking {
        backend.appointments = mutableListOf(appt(5, LocalDateTime.of(tomorrow, LocalTime.of(10, 30))))
        backend.next = Understanding("VIEW_APPOINTMENTS", 0.9)
        val t = engine.onText("bila appointment saya")
        assertTrue(t.texts().contains("Tue, 15 Dec, 10:30 AM with Dr. Tan Mei Ling"))
    }

    @Test fun menuChip_worksWithoutModel() = runBlocking {
        val t = engine.onAction(ChatAction.Menu("CLINIC_INFO"))
        assertEquals("CLINIC_INFO", t.intent)
        assertTrue(t.texts().contains("Phone: 05-1234567"))
        assertTrue(backend.understood.isEmpty())
    }
}
