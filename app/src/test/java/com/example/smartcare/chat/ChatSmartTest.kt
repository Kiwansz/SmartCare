package com.example.smartcare.chat

import com.example.smartcare.chat.ChatEngine.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime

/** The bot speaks first, symptom -> booking offer, and answers from the patient's own record. */
class ChatSmartTest {

    /** Monday 14 Dec 2026, 10:00 clinic time. */
    private val now = LocalDateTime.of(2026, 12, 14, 10, 0)
    private val today: LocalDate = now.toLocalDate()

    private inner class Backend : ChatBackend {
        var name: String? = "Wong Kar Hoe"
        var appointments = mutableListOf<ApptOption>()
        var followUps = mutableListOf<FollowUpNote>()
        var visits = mutableListOf<VisitNote>()
        var failReads = false
        var maxActive: Int? = 2
        val understood = mutableListOf<String>()
        val bookCalls = mutableListOf<Pair<Int, String?>>()

        var next = Understanding("FALLBACK", 0.2)
        override suspend fun understand(text: String): Understanding { understood += text; return next }
        override suspend fun clinicInfo() = ClinicInfo("SmartCare Clinic", "Melaka", "05-1234567", "Mon to Fri", 24, maxActive)
        override suspend fun faq() = listOf(
            FaqEntry(7, "MEDICAL_CERT", "How do I get or view my MC (medical certificate)? / Macam mana nak dapat dan tengok MC (sijil cuti sakit)?", "Open My records."),
            FaqEntry(8, "WHAT_TO_BRING", "What should I bring to my appointment? / Apa yang perlu dibawa?", "Bring your IC."),
        )
        override suspend fun freeDays(from: LocalDate, days: Int) = listOf(today.plusDays(2), today.plusDays(1))
        override suspend fun doctorsOn(date: LocalDate) = listOf(
            DoctorOption(1, "Dr. Aminah Yusof", "General", 1),
            DoctorOption(2, "Dr. Farid Hassan", "General", 2),
            DoctorOption(3, "Dr. Full", "General", 0),
        )
        override suspend fun slots(date: LocalDate, doctorId: Int) = when (doctorId) {
            1 -> listOf(
                SlotOption(100 + date.dayOfMonth, 1, "Dr. Aminah Yusof", date.atTime(8, 30), free = false),
                SlotOption(200 + date.dayOfMonth, 1, "Dr. Aminah Yusof", date.atTime(11, 0), free = true),
            )
            2 -> listOf(SlotOption(300 + date.dayOfMonth, 2, "Dr. Farid Hassan", date.atTime(9, 0), free = true))
            else -> emptyList()
        }
        override suspend fun myActiveAppointments(): List<ApptOption> { if (failReads) throw IOException(); return appointments }
        override suspend fun book(slotId: Int, reason: String?): Booked { bookCalls += slotId to reason; return Booked(9, "AB12CD34EF") }
        override suspend fun cancel(appointmentId: Int) = error("not used")
        override suspend fun rescheduleOptions(appointmentId: Int): ReschedOptions = error("not used")
        override suspend fun reschedule(appointmentId: Int, newSlotId: Int): Booked = error("not used")
        override suspend fun patientName(): String? { if (failReads) throw IOException(); return name }
        override suspend fun openFollowUps(): List<FollowUpNote> { if (failReads) throw IOException(); return followUps }
        override suspend fun myVisits(): List<VisitNote> = visits
    }

    private val backend = Backend()
    private val engine = ChatEngine(backend, now = { now })

    private fun List<ChatItem>.texts() = filterIsInstance<BotItem>().joinToString("\n") { it.text }
    private fun List<ChatItem>.chipLabels() = filterIsInstance<ChipsItem>().flatMap { c -> c.chips.map { it.label } }
    private fun ChatEngine.Turn.texts() = items.texts()
    private fun ChatEngine.Turn.chipLabels() = items.chipLabels()

    private fun visit(day: Int, mc: Pair<LocalDate, LocalDate>? = null, medicines: List<String> = emptyList()) = VisitNote(
        start = LocalDateTime.of(2026, 12, day, 9, 30),
        doctorName = "Dr. Aminah Yusof",
        complaint = "Fever",
        diagnosis = "Viral fever",
        mcStart = mc?.first,
        mcEnd = mc?.second,
        medicines = medicines,
    )

    // ---------- 1. The bot speaks first ----------

    @Test fun welcome_namesThePatient_nextAppointment_andRevisit() = runBlocking {
        backend.appointments += ApptOption(5, "Dr. Hanani", LocalDateTime.of(2026, 12, 18, 16, 20))
        backend.followUps += FollowUpNote("REVISIT", today.plusDays(6), "Dr. Aminah Yusof", linked = false)
        val items = engine.welcome()
        val text = items.texts()
        assertTrue(text.startsWith("Hi Wong Kar Hoe!"))
        assertTrue(text.contains("Your next appointment is Fri, 18 Dec, 4:20 PM with Dr. Hanani."))
        assertTrue(text.contains("come back for a follow-up visit after your visit with Dr. Aminah Yusof by Sun, 20 Dec"))
        val chips = items.chipLabels()
        assertEquals("Book follow-up visit", chips.first())
        assertTrue(chips.containsAll(listOf("Reschedule", "Cancel appointment", "Book appointment")))
        assertEquals("menu chips are not repeated", chips.size, chips.toSet().size)
    }

    @Test fun welcome_followUpChip_startsBookingWithTheReason() = runBlocking {
        backend.followUps += FollowUpNote("REVISIT", today.plusDays(6), "", linked = false)
        engine.welcome()
        var t = engine.onAction(ChatAction.BookFor(ChatEngine.FOLLOW_UP_REASON))
        assertEquals("BOOK", t.intent)
        assertEquals("Follow-up", (engine.state as State.CollectingBook).reason)
        t = engine.onAction(ChatAction.PickDate(today.plusDays(1)))
        t = engine.onAction(ChatAction.PickDoctor(2))
        t = engine.onAction(ChatAction.PickSlot(315))
        val card = t.items.filterIsInstance<ConfirmItem>().single()
        assertEquals("Follow-up", card.rows.single { it.kind == ConfirmRow.Kind.REASON }.value)
        engine.onAction(ChatAction.Confirm)
        assertEquals(listOf(315 to "Follow-up"), backend.bookCalls)
    }

    @Test fun welcome_linkedRevisitAndCalls() = runBlocking {
        backend.followUps += FollowUpNote("REVISIT", today.plusDays(3), "Dr. A", linked = true)
        backend.followUps += FollowUpNote("SMS", today.plusDays(2), "Dr. A", linked = false)
        val items = engine.welcome()
        assertFalse("a revisit already booked is not offered again", items.chipLabels().contains("Book follow-up visit"))
        assertTrue(items.texts().contains("The clinic will send you an SMS about your recent visit by Wed, 16 Dec."))
    }

    @Test fun welcome_nothingToSay_orOffline_justAsks() = runBlocking {
        val plain = engine.welcome()
        assertEquals("Hi Wong Kar Hoe! What would you like to do?", plain.texts())
        backend.failReads = true
        val offline = engine.welcome()
        assertEquals("Hi! What would you like to do?", offline.texts())
        assertEquals(ChatEngine.menuChips().map { it.label }, offline.chipLabels())
    }

    // ---------- 2. Symptom -> earliest time ----------

    @Test fun symptom_keepsSafetyCard_thenOffersEarliestFreeTime() = runBlocking {
        engine.preload()
        val t = engine.onText("saya demam dari semalam")
        assertEquals("SAFETY_SYMPTOM", t.outcome)
        assertEquals("I can't give medical advice", t.items.filterIsInstance<SafetyItem>().single().title)
        assertTrue("no model call for symptoms", backend.understood.isEmpty())
        // Tomorrow is the earliest day; Dr. Farid at 9:00 is earlier than Dr. Aminah at 11:00 (8:30 is full).
        assertTrue(t.texts().contains("the earliest free time is Tomorrow, 9:00 AM with Dr. Farid Hassan"))
        assertEquals(listOf("Book 9:00 AM", "Other times", "Other day"), t.chipLabels())
        assertEquals("Fever", (engine.state as State.CollectingBook).reason)
        assertTrue(backend.bookCalls.isEmpty())

        val confirm = engine.onAction(ChatAction.PickSlot(315))
        assertEquals("CONFIRM_SHOWN", confirm.outcome)
        assertTrue("still nothing booked before Confirm", backend.bookCalls.isEmpty())
        engine.onAction(ChatAction.Confirm)
        assertEquals(listOf(315 to "Fever"), backend.bookCalls)
    }

    @Test fun symptom_otherTimes_keepsTheReason() = runBlocking {
        engine.onText("batuk teruk")
        engine.onAction(ChatAction.ChangeDay)
        engine.onAction(ChatAction.PickDate(today.plusDays(2)))
        assertEquals("Cough / flu", (engine.state as State.CollectingBook).reason)
    }

    @Test fun symptom_atLimit_offersAnEarlierFreeDayForTheirAppointment() = runBlocking {
        backend.appointments += ApptOption(2, "Dr. B", now.plusDays(4))
        backend.appointments += ApptOption(1, "Dr. A", now.plusDays(3))
        val t = engine.onText("saya demam")
        assertTrue(t.texts().contains("You already have an appointment on Thu, 17 Dec, 10:00 AM with Dr. A."))
        assertTrue(t.texts().contains("Tomorrow has free times"))
        assertEquals(listOf("Move it to Tomorrow", "Call clinic"), t.chipLabels())
        assertEquals(ChatAction.RescheduleTo(today.plusDays(1)), t.items.filterIsInstance<ChipsItem>().single().chips.first().action)
        assertEquals(State.Idle, engine.state)
        assertTrue(backend.bookCalls.isEmpty())
    }

    @Test fun symptom_atLimit_noEarlierDay_saysSoHonestly() = runBlocking {
        backend.appointments += ApptOption(1, "Dr. A", now.plusHours(3)) // today: no free day is earlier
        backend.appointments += ApptOption(2, "Dr. B", now.plusDays(5))
        val t = engine.onText("saya demam")
        assertTrue(t.texts().contains("There are no earlier free times right now. If you feel worse, please call the clinic."))
        assertEquals(listOf("Call clinic", "My appointments"), t.chipLabels())
        assertFalse(t.chipLabels().any { it.startsWith("Move") })
    }

    @Test fun symptom_offline_fallsBackToBookChip() = runBlocking {
        var t: ChatEngine.Turn

        backend.appointments.clear()
        backend.failReads = true
        t = engine.onText("sakit kepala")
        assertEquals("SAFETY_SYMPTOM", t.outcome)
        assertEquals(listOf("Book appointment"), t.chipLabels())
        assertEquals(State.Idle, engine.state)
    }

    @Test fun reason_isTakenFromTheSymptom() {
        assertEquals("Fever", ChatWords.reason("saya demam"))
        assertEquals("Cough / flu", ChatWords.reason("I have a bad cough"))
        assertEquals("Stomach problems", ChatWords.reason("cirit birit sejak pagi"))
        assertNull(ChatWords.reason("saya sakit"))
    }

    // ---------- 3. Own record ----------

    @Test fun record_questionsAreRecognised_adviceIsNot() {
        assertEquals(ChatWords.Record.MEDICINE, ChatWords.record("ubat apa doktor bagi hari tu"))
        // Phone keyboards turn "doktor" into "doctor"; short forms too.
        assertEquals(ChatWords.Record.MEDICINE, ChatWords.record("Ubat apa doctor bagi hari tu"))
        assertEquals(ChatWords.Record.MEDICINE, ChatWords.record("ubat apa dr bg haritu"))
        assertEquals(ChatWords.Record.MC, ChatWords.record("nak tengok mc saya"))
        assertEquals(ChatWords.Record.LAST_VISIT, ChatWords.record("bila last saya datang klinik"))
        assertEquals(ChatWords.Record.LAST_VISIT, ChatWords.record("when was my last visit?"))
        // Looser questions about the patient's own record.
        assertEquals(ChatWords.Record.MEDICINE, ChatWords.record("saya ada ubat ?"))
        assertEquals(ChatWords.Record.MEDICINE, ChatWords.record("Do I have any medicine?"))
        assertEquals(ChatWords.Record.MEDICINE, ChatWords.record("ubat yang saya dapat"))
        assertEquals(ChatWords.Record.MC, ChatWords.record("saya dapat mc tak?"))
        assertEquals(ChatWords.Record.MC, ChatWords.record("did I get an MC"))
        assertEquals(ChatWords.Record.LAST_VISIT, ChatWords.record("tunjuk rekod lawatan saya"))
        // Asking for advice, or describing a symptom, is never a record question.
        assertNull("asking for advice is not a record question", ChatWords.record("ubat apa untuk demam"))
        assertNull(ChatWords.record("saya boleh makan ubat ni berapa biji?"))
        assertNull(ChatWords.record("saya batuk, ada ubat?"))
        assertNull(ChatWords.record("what medicine should I take"))
        assertNull(ChatWords.record("klinik ada ubat tak"))
        assertNull(ChatWords.record("mc"))
        assertNull("how-to goes to the FAQ", ChatWords.record("macam mana nak dapat sijil cuti sakit"))
        assertEquals(ChatWords.Safety.SYMPTOM, ChatWords.safety("ubat apa untuk demam"))
    }

    @Test fun lastVisit_isAnsweredFromTheRecord_inAPrivateCard() = runBlocking {
        backend.visits += visit(4)
        backend.visits += visit(10)
        val t = engine.onText("bila last saya datang")
        assertEquals("RECORD_SHOWN", t.outcome)
        assertTrue(backend.understood.isEmpty())
        assertEquals("Your last visit was 4 days ago.", t.texts())
        val card = t.items.filterIsInstance<RecordItem>().single()
        assertEquals("Thu, 10 Dec 2026, 9:30 AM", card.rows.first { it.kind == ConfirmRow.Kind.DATE }.value)
        assertEquals("Viral fever", card.rows.first { it.kind == ConfirmRow.Kind.DIAGNOSIS }.value)
        assertEquals("You have 2 visits in your records.", card.note)
        // The chat log keeps the card's title only, never the diagnosis.
        val logged = ChatLog.botText(t.items)!!
        assertFalse(logged.contains("Viral fever"))
        assertTrue(logged.contains("[Your last visit]"))
    }

    @Test fun medicine_usesTheLatestVisitWithMedicine_notAdvice() = runBlocking {
        backend.visits += visit(4, medicines = listOf(ChatEngine.medicineLine("Paracetamol", "500 mg", "3 times a day", 5, null)))
        backend.visits += visit(10)
        val t = engine.onText("ubat apa doktor bagi hari tu")
        assertEquals("RECORD_SHOWN", t.outcome)
        assertTrue(t.items.none { it is SafetyItem })
        val card = t.items.filterIsInstance<RecordItem>().single()
        assertEquals(listOf("Paracetamol · 500 mg · 3 times a day · 5 days"),
            card.rows.filter { it.kind == ConfirmRow.Kind.MEDICINE }.map { it.value })
        assertTrue(card.note!!.contains("ask the doctor or pharmacist"))
        assertFalse(ChatLog.botText(t.items)!!.contains("Paracetamol"))
    }

    @Test fun mc_showsDatesAndDays_withOpenMyRecords() = runBlocking {
        backend.visits += visit(8, mc = LocalDate.of(2026, 12, 8) to LocalDate.of(2026, 12, 10))
        val t = engine.onText("nak tengok mc saya")
        val card = t.items.filterIsInstance<RecordItem>().single()
        assertEquals("Tue, 8 Dec to Thu, 10 Dec 2026 (3 days)", card.rows.first().value)
        assertTrue(t.items.filterIsInstance<ChipsItem>().single().chips.any { it.action == ChatAction.OpenMyRecords })
    }

    @Test fun records_noneYet_saysSo() = runBlocking {
        val t = engine.onText("my mc")
        assertEquals("NO_RECORDS", t.outcome)
        assertTrue(t.items.none { it is RecordItem })
    }

    @Test fun recordFaq_isAnsweredWithTheRecord_andKeepsTheHowTo() = runBlocking {
        backend.visits += visit(8, mc = LocalDate.of(2026, 12, 8) to LocalDate.of(2026, 12, 8))
        backend.next = Understanding("FAQ", 0.91)
        // No record phrase in the message, so the model decides FAQ and the FAQ match finds MEDICAL_CERT.
        val t = engine.onText("macam mana nak dapat sijil cuti sakit")
        assertEquals("FAQ", t.intent)
        assertEquals("RECORD_SHOWN", t.outcome)
        assertEquals("Tue, 8 Dec 2026 (1 day)", t.items.filterIsInstance<RecordItem>().single().rows.first().value)
        val howTo = t.items.filterIsInstance<ChipsItem>().single().chips.single { it.label == "How it works" }
        assertEquals(ChatAction.ShowFaq(7), howTo.action)
    }

    // ---------- Small talk ----------

    @Test fun smallTalk_onlyWhenItIsTheWholeMessage() {
        assertEquals(ChatWords.SmallTalk.THANKS, ChatWords.smallTalk("Terima kasih!"))
        assertEquals(ChatWords.SmallTalk.THANKS, ChatWords.smallTalk("ok thanks bot"))
        assertEquals(ChatWords.SmallTalk.THANKS, ChatWords.smallTalk("terima kasih banyak ya doktor"))
        assertEquals(ChatWords.SmallTalk.BYE, ChatWords.smallTalk("bye bye"))
        assertEquals(ChatWords.SmallTalk.BYE, ChatWords.smallTalk("ok terima kasih, bye"))
        assertEquals(ChatWords.SmallTalk.WHO, ChatWords.smallTalk("siapa awak?"))
        assertEquals(ChatWords.SmallTalk.WHO, ChatWords.smallTalk("What can you do"))
        assertNull(ChatWords.smallTalk("terima kasih, nak book esok"))
        assertNull(ChatWords.smallTalk("ok"))
        assertNull(ChatWords.smallTalk("siapa doktor saya"))
    }

    @Test fun smallTalk_repliesWithoutTheModel_andOnlyWhenIdle() = runBlocking {
        var t = engine.onText("terima kasih")
        assertEquals("SMALL_TALK", t.outcome)
        assertEquals("You're welcome! Anything else I can help with?", t.texts())
        assertTrue(backend.understood.isEmpty())
        t = engine.onText("siapa awak")
        assertTrue(t.texts().contains("I can't give medical advice."))

        // In the middle of a booking, "thanks" does not end the flow with a goodbye.
        engine.onAction(ChatAction.Menu("BOOK"))
        engine.onText("thank you")
        assertEquals(listOf("thank you"), backend.understood)
    }

    @Test fun medicineLine_leavesOutEmptyParts() {
        assertEquals("Amoxicillin · 1 day", ChatEngine.medicineLine("Amoxicillin", " ", null, 1, ""))
        assertEquals("ORS · after each loose stool", ChatEngine.medicineLine("ORS", null, null, null, "after each loose stool"))
    }
}
