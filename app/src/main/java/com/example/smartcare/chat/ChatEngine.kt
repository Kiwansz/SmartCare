package com.example.smartcare.chat

import com.example.smartcare.chat.ChatAction.BookFor
import com.example.smartcare.chat.ChatAction.ChangeDay
import com.example.smartcare.chat.ChatAction.ChangeDoctor
import com.example.smartcare.chat.ChatAction.ChangeTime
import com.example.smartcare.chat.ChatAction.Confirm
import com.example.smartcare.chat.ChatAction.Decline
import com.example.smartcare.chat.ChatAction.Menu
import com.example.smartcare.chat.ChatAction.PickAppointment
import com.example.smartcare.chat.ChatAction.PickDate
import com.example.smartcare.chat.ChatAction.PickDoctor
import com.example.smartcare.chat.ChatAction.PickSlot
import com.example.smartcare.chat.ChatAction.ShowFaq
import java.io.IOException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

/**
 * The conversation: what the bot says and asks next. No Android code, so it is unit tested.
 *
 * State (task section 5): IDLE, COLLECTING (booking details, which appointment to cancel, or
 * the new time for a reschedule), CONFIRMING (waiting for the patient's Confirm).
 * Nothing is booked, cancelled or changed unless the state is CONFIRMING and the patient confirms.
 * Network errors (IOException) are passed up so the screen can offer Retry; the state is kept.
 *
 * [now] is the clinic's local time (Asia/Kuala_Lumpur).
 */
class ChatEngine(
    private val backend: ChatBackend,
    private val now: () -> LocalDateTime,
    private val threshold: Double = 0.70,
) {

    sealed interface State {
        data object Idle : State
        /** [reason] is the visit reason sent with the booking ("Fever", "Follow-up"), or null. */
        data class CollectingBook(
            val date: LocalDate? = null,
            val doctorId: Int? = null,
            val time: String? = null,
            val reason: String? = null,
        ) : State
        data object CollectingCancel : State
        data class ConfirmingBook(val slot: SlotOption, val reason: String? = null) : State
        data class ConfirmingCancel(val appointment: ApptOption) : State

        /**
         * Changing an appointment. [appointment] is null while the patient picks which one;
         * [date] / [time] / [doctorId] are the wanted new day, time and doctor.
         */
        data class CollectingResched(
            val appointment: ApptOption? = null,
            val date: LocalDate? = null,
            val doctorId: Int? = null,
            val time: String? = null,
        ) : State

        data class ConfirmingResched(val appointment: ApptOption, val slot: SlotOption) : State
    }

    /** One bot answer. intent / confidence / source / outcome are saved with the message later. */
    data class Turn(
        val items: List<ChatItem>,
        val outcome: String,
        val intent: String? = null,
        val confidence: Double? = null,
        val source: String? = null,
    )

    var state: State = State.Idle
        private set

    private var clinic: ClinicInfo? = null
    private var faqs: List<FaqEntry>? = null
    private var lastSlots: List<SlotOption> = emptyList()
    private var lastAppointments: List<ApptOption> = emptyList()
    private var resched: ReschedOptions? = null

    private val today: LocalDate get() = now().toLocalDate()

    // ---------------------------------------------------------------------------------------
    // Start
    // ---------------------------------------------------------------------------------------

    /** Shown at once, while [welcome] loads. */
    fun opening(): List<ChatItem> = listOf(
        DayItem("Today"),
        BotItem("Assalamualaikum! I'm the SmartCare Assistant.\nSaya boleh bantu anda tempah, tukar atau batalkan temujanji."),
    )

    /**
     * The bot speaks first: the patient's name, their next appointment, and what the clinic
     * asked them to do (an open follow-up). Each part that cannot be read is left out, so
     * this never fails; with nothing to say it just asks what the patient would like to do.
     */
    suspend fun welcome(): List<ChatItem> {
        val name = quietly { backend.patientName() }?.trim()?.takeIf { it.isNotEmpty() }
        val next = quietly { backend.myActiveAppointments() }?.minByOrNull { it.start }
        val followUps = quietly { backend.openFollowUps() }.orEmpty()
        val revisit = followUps.firstOrNull { it.type == "REVISIT" && !it.linked }
        val contact = followUps.firstOrNull { it.type == "CALL" || it.type == "SMS" }

        val lines = mutableListOf<String>()
        var bold: String? = null
        val chips = mutableListOf<ChipOption>()
        if (next != null) {
            val whenText = "${dayChip(next.start.toLocalDate())}, ${time(next.start)}"
            lines += "Your next appointment is $whenText with ${next.doctorName}."
            bold = whenText
        }
        if (revisit != null) {
            val due = revisit.dueDate?.let { d ->
                if (d.isBefore(today)) " (it was due on ${dayShort(d)})" else " by ${dayShort(d)}"
            }.orEmpty()
            val who = revisit.doctorName.takeIf { it.isNotBlank() }?.let { " after your visit with $it" }.orEmpty()
            lines += "The clinic asked you to come back for a follow-up visit$who$due. I can book it for you."
            chips += ChipOption("Book follow-up visit", BookFor(FOLLOW_UP_REASON))
        }
        if (contact != null) {
            val how = if (contact.type == "SMS") "send you an SMS" else "call you"
            val due = contact.dueDate?.takeIf { !it.isBefore(today) }?.let { " by ${dayShort(it)}" }.orEmpty()
            lines += "The clinic will $how about your recent visit$due."
        }
        if (next != null) {
            chips += ChipOption("Reschedule", Menu("RESCHEDULE"))
            chips += ChipOption("Cancel appointment", Menu("CANCEL"))
        }
        val menu = menuChips().filter { m -> chips.none { it.label == m.label } }

        val hello = if (name != null) "Hi $name!" else "Hi!"
        return if (lines.isEmpty()) {
            listOf(BotItem("$hello What would you like to do?"), ChipsItem(menu))
        } else {
            listOf(
                BotItem(hello + "\n" + lines.joinToString("\n"), bold = bold),
                BotItem("What would you like to do?"),
                ChipsItem(chips + menu),
            )
        }
    }

    /** Runs [block]; null when it fails for any reason other than being cancelled. */
    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Loads the clinic phone early so the safety card can show it even if the network drops later. */
    suspend fun preload() {
        runCatching { clinicInfo() }.onFailure { if (it is CancellationException) throw it }
    }

    // ---------------------------------------------------------------------------------------
    // Typed messages
    // ---------------------------------------------------------------------------------------

    suspend fun onText(raw: String): Turn {
        val text = raw.trim()
        if (text.isEmpty()) return Turn(emptyList(), "EMPTY")

        // Safety first, on the phone: no model, no network, never medical advice.
        val safety = ChatWords.safety(text)
        if (safety == ChatWords.Safety.EMERGENCY) { state = State.Idle; return emergency() }

        // "ubat apa doktor bagi hari tu" asks for the patient's own record, not for advice:
        // answer it from their visits before the symptom check sees "ubat apa".
        if (state == State.Idle) ChatWords.record(text)?.let { return records(it) }

        if (safety == ChatWords.Safety.SYMPTOM) return symptom(text)

        // Typed yes / no on a confirm card, or "stop" while collecting.
        when (val s = state) {
            is State.ConfirmingBook, is State.ConfirmingCancel, is State.ConfirmingResched ->
                // "cancel" is unclear on a cancel or change card (cancel what?), so it asks again.
                when (ChatWords.answer(text, cancelCard = s !is State.ConfirmingBook)) {
                    ChatWords.Answer.YES -> return confirm()
                    ChatWords.Answer.NO -> return decline()
                    ChatWords.Answer.UNCLEAR -> Unit
                }
            is State.CollectingBook, State.CollectingCancel, is State.CollectingResched ->
                if (ChatWords.answer(text, cancelCard = false) == ChatWords.Answer.NO) return stopFlow()
            State.Idle -> Unit
        }

        // "terima kasih", "bye", "siapa awak": a short reply, no model call.
        if (state == State.Idle) ChatWords.smallTalk(text)?.let { return smallTalk(it) }

        val u = backend.understand(text)
        val strong = u.confidence >= threshold && u.intent != "FALLBACK"
        val hasDetail = u.date != null || u.time != null || u.doctorId != null || u.pastDate

        val turn = when (val s = state) {
            State.Idle -> handle(u, text)
            is State.CollectingBook -> when {
                strong && u.intent != "BOOK" -> interrupt(u, text)
                hasDetail -> continueBooking(s.merge(u), u.pastDate)
                strong -> continueBooking(s)
                else -> notUnderstood(continueBooking(s))
            }
            State.CollectingCancel -> when {
                strong && u.intent != "CANCEL" -> interrupt(u, text)
                u.date != null -> startCancel(u.date)
                else -> notUnderstood(startCancel(null))
            }
            is State.ConfirmingBook -> when {
                strong && u.intent != "BOOK" -> interrupt(u, text)
                hasDetail -> continueBooking(
                    State.CollectingBook(s.slot.start.toLocalDate(), s.slot.doctorId, reason = s.reason).merge(u), u.pastDate)
                else -> Turn(listOf(BotItem("Sorry, I didn't get that. Please tap Confirm or Cancel.")) + confirmBookItems(s.slot, s.reason), "ASKED_CONFIRM")
            }
            is State.ConfirmingCancel -> when {
                strong && u.intent != "CANCEL" -> interrupt(u, text)
                else -> Turn(listOf(BotItem("Sorry, I didn't get that. Please tap one of the buttons.")) + confirmCancelItems(s.appointment), "ASKED_CONFIRM")
            }
            is State.CollectingResched -> when {
                strong && u.intent != "RESCHEDULE" -> interrupt(u, text)
                hasDetail -> continueResched(s.merge(u), u.pastDate)
                strong -> continueResched(s)
                else -> notUnderstood(continueResched(s))
            }
            is State.ConfirmingResched -> when {
                strong && u.intent != "RESCHEDULE" -> interrupt(u, text)
                hasDetail -> continueResched(
                    State.CollectingResched(s.appointment, s.slot.start.toLocalDate(), s.slot.doctorId).merge(u), u.pastDate)
                else -> Turn(listOf(BotItem("Sorry, I didn't get that. Please tap one of the buttons.")) + confirmReschedItems(s), "ASKED_CONFIRM")
            }
        }
        return turn.copy(intent = u.intent, confidence = u.confidence, source = u.source)
    }

    // ---------------------------------------------------------------------------------------
    // Taps
    // ---------------------------------------------------------------------------------------

    suspend fun onAction(action: ChatAction): Turn {
        val s = state
        return when (action) {
            is Menu -> {
                state = State.Idle
                handle(Understanding(action.intent, 1.0), null).copy(intent = action.intent, source = null)
            }
            is PickDate -> when (s) {
                is State.CollectingBook -> continueBooking(s.copy(date = action.date, time = null))
                is State.CollectingResched -> if (s.appointment != null) continueResched(s.copy(date = action.date, time = null)) else expired()
                else -> expired()
            }
            is PickDoctor -> when (s) {
                is State.CollectingBook -> continueBooking(s.copy(doctorId = action.doctorId, time = null))
                is State.CollectingResched -> if (s.appointment != null) continueResched(s.copy(doctorId = action.doctorId, time = null)) else expired()
                else -> expired()
            }
            is PickSlot -> {
                val slot = lastSlots.firstOrNull { it.slotId == action.slotId && it.free }
                when {
                    slot == null -> expired()
                    s is State.CollectingBook -> showConfirmBook(emptyList(), slot, s.reason)
                    s is State.CollectingResched && s.appointment != null -> showConfirmResched(emptyList(), s.appointment, slot)
                    else -> expired()
                }
            }
            is PickAppointment -> {
                val appointment = lastAppointments.firstOrNull { it.appointmentId == action.appointmentId }
                when {
                    appointment == null -> expired()
                    s == State.CollectingCancel -> checkCancel(appointment)
                    s is State.CollectingResched && s.appointment == null -> openResched(appointment, s)
                    else -> expired()
                }
            }
            is ChatAction.RescheduleTo -> {
                state = State.Idle
                startResched(Understanding("RESCHEDULE", 1.0, date = action.date)).copy(intent = "RESCHEDULE", source = null)
            }
            is BookFor -> {
                state = State.Idle
                startBooking(Understanding("BOOK", 1.0), action.reason).copy(intent = "BOOK", source = null)
            }
            is ShowFaq -> {
                val entry = faqList().firstOrNull { it.faqId == action.faqId }
                if (entry != null) answerFaq(entry) else expired()
            }
            Confirm -> confirm()
            Decline -> decline()
            ChangeTime -> when (s) {
                is State.ConfirmingBook -> continueBooking(State.CollectingBook(s.slot.start.toLocalDate(), s.slot.doctorId, reason = s.reason))
                is State.CollectingBook -> continueBooking(s.copy(time = null))
                is State.ConfirmingResched -> continueResched(State.CollectingResched(s.appointment, s.slot.start.toLocalDate(), s.slot.doctorId))
                is State.CollectingResched -> continueResched(s.copy(time = null))
                else -> expired()
            }
            ChangeDoctor -> when (s) {
                is State.ConfirmingBook -> continueBooking(State.CollectingBook(s.slot.start.toLocalDate(), reason = s.reason))
                is State.CollectingBook -> continueBooking(s.copy(doctorId = null, time = null))
                is State.ConfirmingResched -> otherDoctors(State.CollectingResched(s.appointment, s.slot.start.toLocalDate()))
                is State.CollectingResched -> if (s.date != null) otherDoctors(s.copy(time = null)) else continueResched(s)
                else -> expired()
            }
            ChangeDay -> when (s) {
                is State.ConfirmingBook -> continueBooking(State.CollectingBook(doctorId = s.slot.doctorId, reason = s.reason))
                is State.CollectingBook -> continueBooking(s.copy(date = null, time = null))
                is State.ConfirmingResched -> continueResched(State.CollectingResched(s.appointment, doctorId = s.slot.doctorId))
                is State.CollectingResched -> continueResched(s.copy(date = null, time = null))
                else -> expired()
            }
            ChatAction.OpenMyAppointments, ChatAction.OpenMyRecords, is ChatAction.Call -> Turn(emptyList(), "NONE")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Intents
    // ---------------------------------------------------------------------------------------

    private suspend fun handle(u: Understanding, text: String?): Turn {
        if (u.confidence < threshold) return fallback()
        return when (u.intent) {
            "GREETING" -> Turn(listOf(BotItem("Hi! What would you like to do?"), ChipsItem(menuChips())), "GREETED")
            "CLINIC_INFO" -> clinicAnswer()
            "FAQ" -> faqAnswer(text)
            "VIEW_APPOINTMENTS" -> viewAppointments()
            "BOOK" -> startBooking(u)
            "CANCEL" -> startCancel(u.date)
            "RESCHEDULE" -> startResched(u)
            "HUMAN_HELP" -> humanHelp()
            else -> fallback()
        }
    }

    private suspend fun interrupt(u: Understanding, text: String): Turn {
        val stopped = when (state) {
            is State.CollectingBook, is State.ConfirmingBook -> "Okay, I've stopped the booking."
            is State.CollectingResched, is State.ConfirmingResched -> "Okay, I've left your appointment as it is."
            else -> "Okay, I've left the cancellation."
        }
        state = State.Idle
        val next = handle(u, text)
        return next.copy(items = listOf(BotItem(stopped)) + next.items)
    }

    private fun smallTalk(kind: ChatWords.SmallTalk) = when (kind) {
        ChatWords.SmallTalk.THANKS -> Turn(listOf(
            BotItem("You're welcome! Anything else I can help with?"),
            ChipsItem(menuChips()),
        ), "SMALL_TALK")
        ChatWords.SmallTalk.BYE -> Turn(listOf(
            BotItem("Take care! If you feel unwell, you can book a visit here any time."),
        ), "SMALL_TALK")
        ChatWords.SmallTalk.WHO -> Turn(listOf(
            BotItem(
                "I'm the SmartCare Assistant, the clinic's chat helper. I can book, change or cancel " +
                    "your appointment, show your appointments, medicine and MC, and answer questions " +
                    "about the clinic. I can't give medical advice.",
            ),
            ChipsItem(menuChips()),
        ), "SMALL_TALK")
    }

    private fun fallback() = Turn(listOf(BotItem("Sorry, I didn't get that. Pick one:"), ChipsItem(fallbackChips())), "FALLBACK")

    private fun notUnderstood(next: Turn) = next.copy(items = listOf(BotItem("Sorry, I didn't get that.")) + next.items)

    private fun expired() = Turn(
        listOf(BotItem("That option is no longer available. What would you like to do?"), ChipsItem(menuChips())),
        "EXPIRED",
    ).also { state = State.Idle }

    private fun stopFlow(): Turn {
        state = State.Idle
        return Turn(listOf(BotItem("Okay, I've stopped. Nothing was changed."), ChipsItem(menuChips())), "STOPPED")
    }

    // ---------------------------------------------------------------------------------------
    // Safety
    // ---------------------------------------------------------------------------------------

    /**
     * Still no medical advice. When the chat is free (not in the middle of something), it then
     * offers the earliest free time, with the visit reason taken from the message, so seeing a
     * doctor is one tap away. Any problem reading the slots (offline too) leaves just the
     * safety card and the Book chip, as before.
     */
    private suspend fun symptom(text: String): Turn {
        val safety = listOf(
            BotItem("I'm sorry you're unwell."),
            SafetyItem(
                title = "I can't give medical advice",
                text = "Please see a doctor or call the clinic. In an emergency, call 999.",
                clinicPhone = clinic?.phone,
                emergency = false,
            ),
        )
        val reason = ChatWords.reason(text)
        val offer = if (state == State.Idle) quietly { earliestOffer(reason) } else null
        return Turn(
            safety + (offer ?: listOf(ChipsItem(listOf(ChipOption("Book appointment", reason?.let(::BookFor) ?: Menu("BOOK")))))),
            "SAFETY_SYMPTOM",
        )
    }

    /**
     * The earliest free time over the next 2 weeks, as a one-tap offer. When the patient already
     * holds the most appointments allowed, it offers to move their next one to an earlier free
     * day instead, and says so honestly when there is none. Null when there is nothing to offer.
     */
    private suspend fun earliestOffer(reason: String?): List<ChatItem>? {
        val c = clinicInfo()
        val mine = backend.myActiveAppointments()
        if (c.maxActive != null && mine.size >= c.maxActive) {
            val next = mine.minByOrNull { it.start } ?: return null
            val whenText = "${dayChip(next.start.toLocalDate())}, ${time(next.start)}"
            val earlier = backend.freeDays(today, 14).filter { it.isBefore(next.start.toLocalDate()) }.minOrNull()
            val call = c.phone?.let { ChipOption("Call clinic", ChatAction.Call(it)) }
            if (earlier == null) {
                return listOf(
                    BotItem(
                        "You already have an appointment on $whenText with ${next.doctorName}. " +
                            "There are no earlier free times right now. If you feel worse, please call the clinic.",
                        bold = whenText,
                    ),
                    ChipsItem(listOfNotNull(call, ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")))),
                )
            }
            return listOf(
                BotItem(
                    "You already have an appointment on $whenText with ${next.doctorName}. " +
                        "If you'd like to be seen sooner, ${dayChip(earlier)} has free times. I can move it for you.",
                    bold = whenText,
                ),
                ChipsItem(listOfNotNull(ChipOption("Move it to ${dayChip(earlier)}", ChatAction.RescheduleTo(earlier)), call)),
            )
        }
        val day = backend.freeDays(today, 14).minOrNull() ?: return null
        val slot = backend.doctorsOn(day).filter { it.freeSlots > 0 }
            .mapNotNull { d -> backend.slots(day, d.doctorId).filter { it.free }.minByOrNull { it.start } }
            .minWithOrNull(compareBy({ it.start }, { it.doctorName }))
            ?: return null
        state = State.CollectingBook(day, slot.doctorId, reason = reason)
        lastSlots = listOf(slot)
        val whenText = "${dayChip(day)}, ${time(slot.start)}"
        return listOf(
            BotItem("If you'd like to see a doctor, the earliest free time is $whenText with ${slot.doctorName}.", bold = whenText),
            ChipsItem(listOf(
                ChipOption("Book ${time(slot.start)}", PickSlot(slot.slotId)),
                ChipOption("Other times", ChangeTime),
                ChipOption("Other day", ChangeDay),
            )),
        )
    }

    private fun emergency() = Turn(listOf(
        BotItem("This may be an emergency."),
        SafetyItem(
            title = "Call emergency services now",
            text = "Call 999 for an ambulance, or call the clinic. I can't give medical advice.",
            clinicPhone = clinic?.phone,
            emergency = true,
        ),
    ), "SAFETY_EMERGENCY")

    // ---------------------------------------------------------------------------------------
    // Clinic info and FAQ (answers come from the tables, never made up)
    // ---------------------------------------------------------------------------------------

    private suspend fun clinicInfo(): ClinicInfo = clinic ?: backend.clinicInfo().also { clinic = it }

    private suspend fun faqList(): List<FaqEntry> = faqs ?: backend.faq().also { faqs = it }

    private suspend fun clinicAnswer(): Turn {
        val c = clinicInfo()
        val lines = listOfNotNull(
            c.name,
            c.address,
            c.phone?.let { "Phone: $it" },
            c.hours?.let { "Hours: $it" },
        )
        return Turn(listOfNotNull(
            BotItem(lines.joinToString("\n")),
            c.phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)), ChipOption("FAQ", Menu("FAQ")))) },
        ), "ANSWERED")
    }

    private suspend fun faqAnswer(text: String?): Turn {
        val entries = faqList()
        if (entries.isEmpty()) return Turn(listOf(BotItem("There are no questions saved yet. Please contact the clinic.")), "NO_FAQ")
        bestFaq(text, entries)?.let { entry ->
            // "Where can I see my MC?" is best answered with the MC itself.
            RECORD_FAQ[entry.category]?.let { return records(it, howTo = entry) }
            return answerFaq(entry)
        }
        return Turn(listOf(
            BotItem("Here are some common questions. Tap one:"),
            ChipsItem(entries.take(10).map { ChipOption(englishPart(it.question), ShowFaq(it.faqId)) }),
        ), "ASKED_DETAIL")
    }

    private fun answerFaq(entry: FaqEntry) = Turn(listOf(
        BotItem(entry.answer),
        ChipsItem(listOf(ChipOption("More questions", Menu("FAQ")), ChipOption("Book appointment", Menu("BOOK")))),
    ), "ANSWERED")

    // ---------------------------------------------------------------------------------------
    // The patient's own record: last visit, medicine, MC (get_visit_records, own rows only).
    // Details go in a RecordItem, which the chat log never stores.
    // ---------------------------------------------------------------------------------------

    private suspend fun records(kind: ChatWords.Record, howTo: FaqEntry? = null): Turn {
        val visits = backend.myVisits()
        val chips = listOfNotNull(
            ChipOption("Open My records", ChatAction.OpenMyRecords),
            howTo?.let { ChipOption("How it works", ShowFaq(it.faqId)) },
            ChipOption("Book appointment", Menu("BOOK")),
        )
        if (visits.isEmpty()) {
            return Turn(listOf(
                BotItem("I can't find any finished visits in your records yet. After a visit, the doctor's notes, medicine and MC show up here."),
                ChipsItem(chips),
            ), "NO_RECORDS")
        }
        val latest = visits.maxBy { it.start }
        return when (kind) {
            ChatWords.Record.LAST_VISIT -> {
                val ago = Duration.between(latest.start.toLocalDate().atStartOfDay(), today.atStartOfDay()).toDays()
                val agoText = when {
                    ago <= 0L -> "today"
                    ago == 1L -> "yesterday"
                    else -> "$ago days ago"
                }
                Turn(listOf(
                    BotItem("Your last visit was $agoText."),
                    RecordItem(
                        title = "Your last visit",
                        rows = visitRows(latest) + listOfNotNull(
                            latest.complaint.takeIf { it.isNotBlank() }?.let { ConfirmRow(ConfirmRow.Kind.REASON, "Reason", it) },
                            latest.diagnosis.takeIf { it.isNotBlank() }?.let { ConfirmRow(ConfirmRow.Kind.DIAGNOSIS, "Diagnosis", it) },
                        ),
                        note = if (visits.size > 1) "You have ${visits.size} visits in your records." else null,
                    ),
                    ChipsItem(chips),
                ), "RECORD_SHOWN")
            }
            ChatWords.Record.MEDICINE -> {
                val v = visits.filter { it.medicines.isNotEmpty() }.maxByOrNull { it.start }
                    ?: return Turn(listOf(BotItem("There is no medicine recorded for your visits."), ChipsItem(chips)), "NO_RECORDS")
                Turn(listOf(
                    BotItem("Here is the medicine from your visit on ${dayShort(v.start.toLocalDate())}."),
                    RecordItem(
                        title = "Your medicine",
                        rows = visitRows(v) + v.medicines.map { ConfirmRow(ConfirmRow.Kind.MEDICINE, "Medicine", it) },
                        note = "Take it as the label says. If you are not sure, ask the doctor or pharmacist.",
                    ),
                    ChipsItem(chips),
                ), "RECORD_SHOWN")
            }
            ChatWords.Record.MC -> {
                val v = visits.filter { it.mcStart != null }.maxByOrNull { it.start }
                    ?: return Turn(listOf(BotItem("You have no MC in your records."), ChipsItem(chips)), "NO_RECORDS")
                val start = v.mcStart!!
                val end = v.mcEnd ?: start
                val days = Duration.between(start.atStartOfDay(), end.atStartOfDay()).toDays() + 1
                val range = if (end == start) dayLong(start) else "${dayShort(start)} to ${dayLong(end)}"
                Turn(listOf(
                    BotItem("Here is your latest MC. You can view or download it in My records."),
                    RecordItem(
                        title = "Your latest MC",
                        rows = listOf(
                            ConfirmRow(ConfirmRow.Kind.MC, "MC", "$range (${if (days == 1L) "1 day" else "$days days"})"),
                        ) + visitRows(v),
                    ),
                    ChipsItem(chips),
                ), "RECORD_SHOWN")
            }
        }
    }

    private fun visitRows(v: VisitNote) = listOfNotNull(
        ConfirmRow(ConfirmRow.Kind.DATE, "Visit", "${dayLong(v.start.toLocalDate())}, ${time(v.start)}"),
        v.doctorName.takeIf { it.isNotBlank() }?.let { ConfirmRow(ConfirmRow.Kind.DOCTOR, "Doctor", it) },
    )

    // ---------------------------------------------------------------------------------------
    // Appointments
    // ---------------------------------------------------------------------------------------

    private suspend fun viewAppointments(): Turn {
        val list = backend.myActiveAppointments()
        if (list.isEmpty()) {
            return Turn(listOf(
                BotItem("You have no upcoming appointments."),
                ChipsItem(listOf(ChipOption("Book appointment", Menu("BOOK")))),
            ), "NO_APPOINTMENTS")
        }
        val lines = list.joinToString("\n") { "• ${dayShort(it.start.toLocalDate())}, ${time(it.start)} with ${it.doctorName}" }
        return Turn(listOf(
            BotItem("Your upcoming appointments:\n$lines"),
            ChipsItem(listOf(
                ChipOption("Open My appointments", ChatAction.OpenMyAppointments),
                ChipOption("Cancel appointment", Menu("CANCEL")),
            )),
        ), "ANSWERED")
    }

    // ---------------------------------------------------------------------------------------
    // Booking: day, then doctor, then time, then the confirm card
    // ---------------------------------------------------------------------------------------

    private fun State.CollectingBook.merge(u: Understanding) = copy(
        date = u.date ?: date,
        doctorId = u.doctorId ?: doctorId,
        time = u.time ?: time,
    )

    /**
     * Says straight away when the patient already holds the most active appointments, instead
     * of asking for a day, doctor and time first. If the count cannot be read the booking goes
     * on: book_appointment checks the limit again anyway.
     */
    private suspend fun startBooking(u: Understanding, reason: String? = null): Turn {
        val full = try {
            val max = clinicInfo().maxActive
            max != null && backend.myActiveAppointments().size >= max
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (full) {
            state = State.Idle
            return Turn(listOf(
                BotItem(ChatErrors.messageFor(ChatErrors.Code.MAX_ACTIVE_REACHED, ChatErrors.Action.BOOK, null)),
                ChipsItem(listOf(
                    ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")),
                    ChipOption("Cancel appointment", Menu("CANCEL")),
                )),
            ), "ERROR_MAX_ACTIVE_REACHED")
        }
        return continueBooking(State.CollectingBook(u.date, u.doctorId, u.time, reason), u.pastDate)
    }

    private suspend fun continueBooking(start: State.CollectingBook, pastDate: Boolean = false): Turn {
        var s = start
        val out = mutableListOf<ChatItem>()
        if (pastDate || (s.date != null && s.date!!.isBefore(today))) {
            out += BotItem("That day has already passed.")
            s = s.copy(date = null, time = null)
        }
        state = s
        val date = s.date ?: return askDay(out, "Which day would you like to come?")

        val doctors = backend.doctorsOn(date)
        val free = doctors.filter { it.freeSlots > 0 }
        if (free.isEmpty()) {
            state = s.copy(date = null, time = null)
            return askDay(out, "There are no free slots on ${dayShort(date)}. Pick another day:")
        }

        val doctorId = s.doctorId
        if (doctorId == null || free.none { it.doctorId == doctorId }) {
            if (doctorId != null) {
                val name = doctors.firstOrNull { it.doctorId == doctorId }?.name ?: "That doctor"
                out += BotItem("$name has no free slots on ${dayShort(date)}.")
            }
            state = s.copy(doctorId = null, time = null)
            out += BotItem("Sure. Which doctor would you like to see on ${dayShort(date)}?", bold = dayShort(date))
            out += DoctorsItem(free)
            out += ChipsItem(listOf(ChipOption("Change day", ChangeDay)))
            return Turn(out, "ASKED_DETAIL")
        }

        val slots = backend.slots(date, doctorId)
        lastSlots = slots
        s.time?.let { wanted ->
            val match = slots.firstOrNull { it.free && it.start.toLocalTime() == LocalTime.parse(wanted) }
            if (match != null) return showConfirmBook(out, match, s.reason)
            out += BotItem("${time(LocalTime.parse(wanted))} is not free.")
            state = s.copy(time = null)
        }
        if (slots.none { it.free }) {
            state = s.copy(doctorId = null, time = null)
            return continueBooking(s.copy(doctorId = null, time = null)).let { it.copy(items = out + it.items) }
        }
        out += BotItem("Free slots for ${dayShort(date)}:", bold = dayShort(date))
        out += ChipsItem(slots.map { ChipOption(time(it.start), PickSlot(it.slotId), enabled = it.free) })
        out += ChipsItem(listOf(ChipOption("Change doctor", ChangeDoctor), ChipOption("Change day", ChangeDay)))
        return Turn(out, "ASKED_DETAIL")
    }

    private suspend fun askDay(before: List<ChatItem>, question: String): Turn {
        val days = backend.freeDays(today, 14).take(6)
        if (days.isEmpty()) {
            state = State.Idle
            val phone = clinicInfo().phone
            return Turn(before + listOfNotNull(
                BotItem("There are no free slots in the next 2 weeks. Please contact the clinic."),
                phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)))) },
            ), "NO_SLOTS")
        }
        return Turn(before + listOf(
            BotItem(question),
            ChipsItem(days.map { ChipOption(dayChip(it), PickDate(it)) }),
        ), "ASKED_DETAIL")
    }

    private fun confirmBookItems(slot: SlotOption, reason: String?): List<ChatItem> = listOf(
        ConfirmItem(
            title = "Confirm booking",
            rows = listOfNotNull(
                ConfirmRow(ConfirmRow.Kind.DOCTOR, "Doctor", slot.doctorName),
                ConfirmRow(ConfirmRow.Kind.DATE, "Date", dayLong(slot.start.toLocalDate())),
                ConfirmRow(ConfirmRow.Kind.TIME, "Time", time(slot.start)),
                reason?.let { ConfirmRow(ConfirmRow.Kind.REASON, "Reason", it) },
            ),
            confirmLabel = "Confirm",
            declineLabel = "Cancel",
        ),
        ChipsItem(listOf(ChipOption("Change time", ChangeTime), ChipOption("Change doctor", ChangeDoctor))),
    )

    private fun showConfirmBook(before: List<ChatItem>, slot: SlotOption, reason: String?): Turn {
        state = State.ConfirmingBook(slot, reason)
        return Turn(
            before + BotItem("Please check the details. I'll only book it after you confirm.") + confirmBookItems(slot, reason),
            "CONFIRM_SHOWN",
        )
    }

    // ---------------------------------------------------------------------------------------
    // Cancelling: which appointment, cut-off check, then the confirm card
    // ---------------------------------------------------------------------------------------

    private suspend fun startCancel(date: LocalDate?): Turn {
        val all = backend.myActiveAppointments()
        lastAppointments = all
        if (all.isEmpty()) {
            state = State.Idle
            return Turn(listOf(
                BotItem("You have no active appointments to cancel."),
                ChipsItem(listOf(ChipOption("Book appointment", Menu("BOOK")))),
            ), "NO_APPOINTMENTS")
        }
        val out = mutableListOf<ChatItem>()
        val onDay = if (date != null) all.filter { it.start.toLocalDate() == date } else all
        if (date != null && onDay.isEmpty()) out += BotItem("You have no appointment on ${dayShort(date)}.")
        val choices = onDay.ifEmpty { all }
        if (choices.size == 1) return checkCancel(choices[0]).let { it.copy(items = out + it.items) }
        state = State.CollectingCancel
        out += BotItem("Which appointment do you want to cancel?")
        out += AppointmentsItem(choices)
        return Turn(out, "ASKED_DETAIL")
    }

    private suspend fun checkCancel(appointment: ApptOption): Turn {
        val c = clinicInfo()
        val cutoff = c.cancelCutoffHours
        if (Duration.between(now(), appointment.start) < Duration.ofHours(cutoff.toLong())) {
            state = State.Idle
            return Turn(listOfNotNull(
                BotItem("I can't cancel that one in the app."),
                NoticeItem(ChatErrors.messageFor(ChatErrors.Code.PAST_CUTOFF, ChatErrors.Action.CANCEL, cutoff)),
                c.phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)))) },
            ), "PAST_CUTOFF")
        }
        state = State.ConfirmingCancel(appointment)
        return Turn(
            listOf(BotItem("Please check. I'll only cancel it after you confirm.")) + confirmCancelItems(appointment),
            "CONFIRM_SHOWN",
        )
    }

    private fun confirmCancelItems(a: ApptOption): List<ChatItem> = listOf(
        ConfirmItem(
            title = "Cancel this appointment?",
            rows = listOf(
                ConfirmRow(ConfirmRow.Kind.DOCTOR, "Doctor", a.doctorName),
                ConfirmRow(ConfirmRow.Kind.DATE, "Date", dayLong(a.start.toLocalDate())),
                ConfirmRow(ConfirmRow.Kind.TIME, "Time", time(a.start)),
            ),
            confirmLabel = "Yes, cancel it",
            declineLabel = "Keep it",
        ),
    )

    // ---------------------------------------------------------------------------------------
    // Confirm / decline: the only place that books or cancels
    // ---------------------------------------------------------------------------------------

    private suspend fun confirm(): Turn = when (val s = state) {
        is State.ConfirmingBook -> book(s.slot, s.reason)
        is State.ConfirmingCancel -> cancel(s.appointment)
        is State.ConfirmingResched -> reschedule(s)
        else -> expired()
    }

    private fun decline(): Turn {
        val text = when (state) {
            is State.ConfirmingBook -> "Okay, I didn't book anything."
            is State.ConfirmingCancel -> "Okay, your appointment is kept."
            is State.ConfirmingResched -> "Okay, your appointment stays as it is."
            else -> "Okay."
        }
        state = State.Idle
        return Turn(listOf(BotItem(text), ChipsItem(menuChips())), "DECLINED")
    }

    private suspend fun book(slot: SlotOption, reason: String?): Turn {
        val booked = try {
            backend.book(slot.slotId, reason)
        } catch (e: Exception) {
            if (e is IOException || e is CancellationException) throw e
            return bookFailed(slot, reason, e)
        }
        state = State.Idle
        return Turn(listOf(
            BotItem("Done! Show this code at the clinic when you arrive.\nTunjukkan kod ini semasa tiba di klinik."),
            SuccessItem(
                title = "Appointment booked",
                detail = "${slot.doctorName} · ${dayLong(slot.start.toLocalDate())} · ${time(slot.start)}",
                code = booked.checkinCode,
            ),
            ChipsItem(listOf(ChipOption("Book another", Menu("BOOK")), ChipOption("Clinic info", Menu("CLINIC_INFO")))),
        ), "BOOKED")
    }

    private suspend fun bookFailed(slot: SlotOption, reason: String?, e: Exception): Turn {
        val err = ChatErrors.from(ChatErrors.Action.BOOK, e, clinic?.cancelCutoffHours)
        val outcome = "ERROR_${err.code.name}"
        return when (err.code) {
            ChatErrors.Code.SLOT_UNAVAILABLE -> {
                val again = continueBooking(State.CollectingBook(slot.start.toLocalDate(), slot.doctorId, reason = reason))
                Turn(listOf(BotItem(err.message)) + again.items, outcome)
            }
            ChatErrors.Code.MAX_ACTIVE_REACHED, ChatErrors.Code.ALREADY_BOOKED -> {
                state = State.Idle
                Turn(listOf(BotItem(err.message), ChipsItem(listOf(
                    ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")),
                    ChipOption("Cancel appointment", Menu("CANCEL")),
                ))), outcome)
            }
            else -> {
                state = State.Idle
                Turn(listOf(BotItem(err.message), ChipsItem(menuChips())), outcome)
            }
        }
    }

    private suspend fun cancel(a: ApptOption): Turn {
        try {
            backend.cancel(a.appointmentId)
        } catch (e: Exception) {
            if (e is IOException || e is CancellationException) throw e
            state = State.Idle
            val err = ChatErrors.from(ChatErrors.Action.CANCEL, e, clinic?.cancelCutoffHours)
            val items = if (err.code == ChatErrors.Code.PAST_CUTOFF) {
                listOfNotNull(
                    BotItem("I can't cancel that one in the app."),
                    NoticeItem(err.message),
                    clinic?.phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)))) },
                )
            } else listOf(BotItem(err.message), ChipsItem(menuChips()))
            return Turn(items, "ERROR_${err.code.name}")
        }
        state = State.Idle
        return Turn(listOf(
            BotItem("Done. Your appointment with ${a.doctorName} on ${dayLong(a.start.toLocalDate())} at ${time(a.start)} is cancelled."),
            ChipsItem(listOf(ChipOption("Book appointment", Menu("BOOK")), ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")))),
        ), "CANCELLED")
    }

    // ---------------------------------------------------------------------------------------
    // Reschedule: which appointment, cut-off, new day, time (same doctor first), confirm
    // ---------------------------------------------------------------------------------------

    private fun State.CollectingResched.merge(u: Understanding) = copy(
        date = u.date ?: date,
        doctorId = u.doctorId ?: doctorId,
        time = u.time ?: time,
    )

    /** A date typed with the request ("tukar ke hari isnin") is the wanted NEW day. */
    private suspend fun startResched(u: Understanding): Turn {
        val all = backend.myActiveAppointments()
        lastAppointments = all
        val wanted = State.CollectingResched(date = u.date, doctorId = u.doctorId, time = u.time)
        if (all.isEmpty()) {
            state = State.Idle
            return Turn(listOf(
                BotItem("You have no upcoming appointments to change."),
                ChipsItem(listOf(ChipOption("Book appointment", Menu("BOOK")))),
            ), "NO_APPOINTMENTS")
        }
        if (all.size == 1) return openResched(all[0], wanted, u.pastDate)
        state = wanted
        return Turn(listOf(BotItem("Which appointment do you want to change?"), AppointmentsItem(all)), "ASKED_DETAIL")
    }

    /** Loads the reschedule data for [appointment], checks the cut-off, then asks for the new time. */
    private suspend fun openResched(appointment: ApptOption, wanted: State.CollectingResched, pastDate: Boolean = false): Turn {
        val o = backend.rescheduleOptions(appointment.appointmentId)
        resched = o
        val cutoff = o.cutoffHours ?: clinicInfo().cancelCutoffHours
        val until = o.changeUntil ?: appointment.start.minusHours(cutoff.toLong())
        if (!now().isBefore(until)) {
            state = State.Idle
            val phone = clinicInfo().phone
            return Turn(listOfNotNull(
                BotItem("I can't change that one in the app."),
                NoticeItem(ChatErrors.messageFor(ChatErrors.Code.PAST_CUTOFF, ChatErrors.Action.RESCHEDULE, cutoff)),
                phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)))) },
            ), "PAST_CUTOFF")
        }
        val intro = BotItem(
            "Your appointment: ${o.doctorName}, ${dayShort(appointment.start.toLocalDate())} at ${time(appointment.start)}.",
        )
        val next = continueResched(wanted.copy(appointment = appointment, doctorId = wanted.doctorId ?: o.doctorId), pastDate)
        return next.copy(items = listOf(intro) + next.items)
    }

    /** Open times that are not the patient's current one. */
    private fun reschedSlots(): List<ReschedSlot> {
        val o = resched ?: return emptyList()
        return o.slots.filter { it.slot.slotId != o.currentSlotId && it.slot.start.isAfter(now()) }
    }

    private suspend fun continueResched(start: State.CollectingResched, pastDate: Boolean = false): Turn {
        var s = start
        val appointment = s.appointment ?: return startResched(Understanding("RESCHEDULE", 1.0, date = s.date))
        val o = resched ?: return openResched(appointment, s, pastDate)
        val out = mutableListOf<ChatItem>()
        if (pastDate || (s.date != null && s.date!!.isBefore(today))) {
            out += BotItem("That day has already passed.")
            s = s.copy(date = null, time = null)
        }
        val doctorId = s.doctorId ?: o.doctorId
        s = s.copy(doctorId = doctorId)
        state = s
        val all = reschedSlots()
        val date = s.date ?: return askReschedDay(out, all, doctorId)

        val onDay = all.filter { it.slot.start.toLocalDate() == date }
        val mine = onDay.filter { it.slot.doctorId == doctorId }.map { it.slot }
        if (mine.none { it.free }) {
            if (onDay.none { it.slot.free }) {
                state = s.copy(date = null, time = null)
                return askReschedDay(out + BotItem("There are no free times on ${dayShort(date)}."), all, doctorId)
            }
            val name = mine.firstOrNull()?.doctorName ?: if (doctorId == o.doctorId) o.doctorName else "That doctor"
            out += BotItem("$name has no free time on ${dayShort(date)}.")
            return otherDoctors(s.copy(time = null), out)
        }
        lastSlots = mine
        s.time?.let { wanted ->
            val match = mine.firstOrNull { it.free && it.start.toLocalTime() == LocalTime.parse(wanted) }
            if (match != null) return showConfirmResched(out, appointment, match)
            out += BotItem("${time(LocalTime.parse(wanted))} is not free.")
            state = s.copy(time = null)
        }
        val others = onDay.any { it.slot.doctorId != doctorId && it.slot.free }
        out += BotItem("Free times with ${mine.first().doctorName} on ${dayShort(date)}:", bold = dayShort(date))
        out += ChipsItem(mine.map { ChipOption(time(it.start), PickSlot(it.slotId), enabled = it.free) })
        out += ChipsItem(listOfNotNull(
            if (others) ChipOption("Other doctors", ChangeDoctor) else null,
            ChipOption("Change day", ChangeDay),
        ))
        return Turn(out, "ASKED_DETAIL")
    }

    /** Days with a free time; the patient's doctor's days first. */
    private suspend fun askReschedDay(before: List<ChatItem>, all: List<ReschedSlot>, doctorId: Int): Turn {
        val free = all.filter { it.slot.free }
        val doctorDays = free.filter { it.slot.doctorId == doctorId }.map { it.slot.start.toLocalDate() }.distinct()
        val days = doctorDays.ifEmpty { free.map { it.slot.start.toLocalDate() }.distinct() }.sorted().take(6)
        val note = if (doctorDays.isEmpty() && days.isNotEmpty()) {
            val name = resched?.takeIf { it.doctorId == doctorId }?.doctorName ?: "Your doctor"
            BotItem("$name has no other free times in the next 2 weeks. Other doctors are free on these days:")
        } else null
        if (days.isEmpty()) {
            state = State.Idle
            val phone = clinicInfo().phone
            return Turn(before + listOfNotNull(
                BotItem("There are no free times in the next 2 weeks. Please contact the clinic."),
                phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)))) },
            ), "NO_SLOTS")
        }
        return Turn(before + listOfNotNull(
            note ?: BotItem("Which day would you like instead?"),
            ChipsItem(days.map { ChipOption(dayChip(it), PickDate(it)) }),
        ), "ASKED_DETAIL")
    }

    /** Other doctors with free times on the chosen day. */
    private suspend fun otherDoctors(s: State.CollectingResched, before: List<ChatItem> = emptyList()): Turn {
        val date = s.date ?: return continueResched(s)
        val o = resched ?: return continueResched(s)
        val onDay = reschedSlots().filter { it.slot.start.toLocalDate() == date }
        val doctors = onDay.filter { it.slot.doctorId != s.doctorId }
            .groupBy { it.slot.doctorId }
            .map { (id, list) -> DoctorOption(id, list.first().slot.doctorName, list.first().specialty, list.count { it.slot.free }) }
            .filter { it.freeSlots > 0 }
            .sortedBy { it.name }
        if (doctors.isEmpty()) {
            return askReschedDay(before + BotItem("No other doctor has free times on ${dayShort(date)}."), reschedSlots(), s.doctorId ?: o.doctorId)
        }
        state = s
        return Turn(before + listOf(
            BotItem("These doctors have free times on ${dayShort(date)}:", bold = dayShort(date)),
            DoctorsItem(doctors),
            ChipsItem(listOf(ChipOption("Change day", ChangeDay))),
        ), "ASKED_DETAIL")
    }

    private fun confirmReschedItems(s: State.ConfirmingResched): List<ChatItem> = listOf(
        ConfirmItem(
            title = "Change to this time?",
            rows = listOf(
                ConfirmRow(ConfirmRow.Kind.DOCTOR, "Doctor", s.slot.doctorName),
                ConfirmRow(ConfirmRow.Kind.DATE, "New date", dayLong(s.slot.start.toLocalDate())),
                ConfirmRow(ConfirmRow.Kind.TIME, "New time", time(s.slot.start)),
            ),
            confirmLabel = "Yes, change it",
            declineLabel = "Keep current",
        ),
        ChipsItem(listOf(ChipOption("Change time", ChangeTime), ChipOption("Change day", ChangeDay))),
    )

    private fun showConfirmResched(before: List<ChatItem>, appointment: ApptOption, slot: SlotOption): Turn {
        val s = State.ConfirmingResched(appointment, slot)
        state = s
        return Turn(
            before + BotItem(
                "Your appointment on ${dayShort(appointment.start.toLocalDate())} at ${time(appointment.start)} " +
                    "will move to the time below. I'll only change it after you confirm.",
            ) + confirmReschedItems(s),
            "CONFIRM_SHOWN",
        )
    }

    private suspend fun reschedule(s: State.ConfirmingResched): Turn {
        val done = try {
            backend.reschedule(s.appointment.appointmentId, s.slot.slotId)
        } catch (e: Exception) {
            if (e is IOException || e is CancellationException) throw e
            return reschedFailed(s, e)
        }
        state = State.Idle
        resched = null
        return Turn(listOf(
            BotItem("Done! Your appointment has been changed. Show this code at the clinic.\nTunjukkan kod ini semasa tiba di klinik."),
            SuccessItem(
                title = "Appointment changed",
                detail = "${s.slot.doctorName} · ${dayLong(s.slot.start.toLocalDate())} · ${time(s.slot.start)}",
                code = done.checkinCode,
            ),
            ChipsItem(listOf(ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")), ChipOption("Clinic info", Menu("CLINIC_INFO")))),
        ), "RESCHEDULED")
    }

    private suspend fun reschedFailed(s: State.ConfirmingResched, e: Exception): Turn {
        val err = ChatErrors.from(ChatErrors.Action.RESCHEDULE, e, resched?.cutoffHours ?: clinic?.cancelCutoffHours)
        val outcome = "ERROR_${err.code.name}"
        return when (err.code) {
            ChatErrors.Code.SLOT_UNAVAILABLE, ChatErrors.Code.SAME_SLOT -> {
                // The times changed: read them again, then show the same day.
                resched = null
                val again = openResched(s.appointment, State.CollectingResched(date = s.slot.start.toLocalDate(), doctorId = s.slot.doctorId))
                Turn(listOf(BotItem(err.message)) + again.items, outcome)
            }
            ChatErrors.Code.PAST_CUTOFF -> {
                state = State.Idle
                Turn(listOfNotNull(
                    BotItem("I can't change that one in the app."),
                    NoticeItem(err.message),
                    clinic?.phone?.let { ChipsItem(listOf(ChipOption("Call clinic", ChatAction.Call(it)))) },
                ), outcome)
            }
            else -> {
                state = State.Idle
                Turn(listOf(BotItem(err.message), ChipsItem(menuChips())), outcome)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Talk to the clinic staff: the chat has no live staff, so it gives the clinic phone
    // ---------------------------------------------------------------------------------------

    private suspend fun humanHelp(): Turn {
        val c = clinicInfo()
        val text = when {
            c.phone == null -> "Please contact the clinic. Our staff can't reply in this chat."
            c.hours != null -> "Our staff can't reply in this chat, but you can call the clinic at ${c.phone}.\nHours: ${c.hours}"
            else -> "Our staff can't reply in this chat, but you can call the clinic at ${c.phone}."
        }
        return Turn(listOfNotNull(
            BotItem(text),
            ChipsItem(listOfNotNull(
                c.phone?.let { ChipOption("Call clinic", ChatAction.Call(it)) },
                ChipOption("Clinic info", Menu("CLINIC_INFO")),
            )),
        ), "ANSWERED")
    }

    // ---------------------------------------------------------------------------------------
    // Text helpers
    // ---------------------------------------------------------------------------------------

    companion object {
        /** Visit reason for a follow-up revisit; the same label as the booking screen's chip. */
        const val FOLLOW_UP_REASON = "Follow-up"

        /** FAQ entries that are really about the patient's own record (supabase/chatbot_faq_more.sql). */
        private val RECORD_FAQ = mapOf(
            "MEDICAL_RECORDS" to ChatWords.Record.LAST_VISIT,
            "MEDICINE_LIST" to ChatWords.Record.MEDICINE,
            "MEDICAL_CERT" to ChatWords.Record.MC,
        )

        /** "Paracetamol 500 mg · 3 times a day · 5 days · after food" (empty parts left out). */
        fun medicineLine(name: String, dose: String?, frequency: String?, days: Int?, instructions: String?): String =
            listOfNotNull(
                name.trim(),
                dose?.trim()?.takeIf { it.isNotEmpty() },
                frequency?.trim()?.takeIf { it.isNotEmpty() },
                days?.takeIf { it > 0 }?.let { if (it == 1) "1 day" else "$it days" },
                instructions?.trim()?.takeIf { it.isNotEmpty() },
            ).joinToString(" · ")

        private val DAY_SHORT = DateTimeFormatter.ofPattern("EEE, d MMM", Locale.ENGLISH)
        private val DAY_LONG = DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Locale.ENGLISH)
        private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

        fun menuChips() = listOf(
            ChipOption("Book appointment", Menu("BOOK")),
            ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")),
            ChipOption("Reschedule", Menu("RESCHEDULE")),
            ChipOption("Cancel appointment", Menu("CANCEL")),
            ChipOption("Clinic info", Menu("CLINIC_INFO")),
            ChipOption("FAQ", Menu("FAQ")),
        )

        fun fallbackChips() = listOf(
            ChipOption("Book", Menu("BOOK")),
            ChipOption("My appointments", Menu("VIEW_APPOINTMENTS")),
            ChipOption("Clinic info", Menu("CLINIC_INFO")),
            ChipOption("FAQ", Menu("FAQ")),
        )

        fun dayShort(d: LocalDate): String = DAY_SHORT.format(d)
        fun dayLong(d: LocalDate): String = DAY_LONG.format(d)
        fun time(t: LocalDateTime): String = TIME.format(t).uppercase(Locale.ENGLISH)
        fun time(t: LocalTime): String = TIME.format(t).uppercase(Locale.ENGLISH)

        /** "English? / Malay?" -> "English?" */
        fun englishPart(question: String): String = question.substringBefore(" / ").trim()

        private val FAQ_STOP = setOf(
            "how", "what", "when", "where", "can", "the", "and", "for", "you", "your", "with", "does",
            "nak", "macam", "mana", "apa", "boleh", "saya", "yang", "untuk", "ada", "kalau", "ini", "itu",
            "kena", "perlu", "should", "need", "tak", "tidak", "dan", "dia", "ke", "di",
        )

        /** Short forms people type, to the word used in the FAQ table. */
        private val FAQ_SLANG = mapOf(
            "appt" to "temujanji", "appointment" to "temujanji", "bwk" to "bawa", "bawak" to "bawa",
            "brp" to "berapa", "pkl" to "pukul", "lmbt" to "lambat", "lewat" to "lambat",
            "pass" to "password", "katalaluan" to "password", "no" to "nombor", "num" to "nombor",
            "fon" to "telefon", "phone" to "telefon", "batalkan" to "batal", "cancel" to "batal",
            // For the extra entries in supabase/chatbot_faq_more.sql ("mc" alone is too short to match).
            "mc" to "sijil", "followup" to "follow", "record" to "rekod", "records" to "rekod",
            "emel" to "email", "reminders" to "reminder", "medicines" to "medicine",
        )

        /**
         * The root of a Malay word: dibawa -> bawa, batalkan -> batal, tukarnya -> tukar.
         * Only strips when at least 4 letters are left, so short words stay as they are.
         */
        internal fun root(word: String): String {
            var w = word
            for (prefix in listOf("di", "ber", "ter", "meng", "mem", "men")) {
                if (w.startsWith(prefix) && w.length - prefix.length >= 4) { w = w.removePrefix(prefix); break }
            }
            for (suffix in listOf("kan", "nya", "lah")) {
                if (w.endsWith(suffix) && w.length - suffix.length >= 4) { w = w.removeSuffix(suffix); break }
            }
            return w
        }

        private fun words(text: String) =
            ChatWords.clean(text).trim().split(' ')
                .map { FAQ_SLANG[it] ?: it }
                .filter { it.length >= 3 && it !in FAQ_STOP }
                .map { FAQ_SLANG[root(it)] ?: root(it) }
                .toSet()

        /**
         * The FAQ entry the message is clearly about: it shares at least 2 meaningful words with
         * that entry (more than with any other), or it is the only entry that shares a word no
         * other entry has. So "kalau lambat appointment" finds the late question: "lambat" is
         * only there, and "appointment" (in many questions) does not make it a tie.
         * Null when nothing stands out: the bot then lists the questions to tap.
         */
        fun bestFaq(text: String?, entries: List<FaqEntry>): FaqEntry? {
            if (text.isNullOrBlank()) return null
            val asked = words(text)
            val entryWords = entries.associateWith { words(it.question) }
            val scored = entries.map { it to (entryWords.getValue(it) intersect asked) }.sortedByDescending { it.second.size }
            val (best, shared) = scored.firstOrNull() ?: return null
            val second = scored.getOrNull(1)?.second?.size ?: 0
            if (shared.size >= 2 && shared.size > second) return best
            fun onlyHere(word: String) = entryWords.count { word in it.value } == 1
            return scored.filter { (_, words) -> words.any(::onlyHere) }.singleOrNull()?.first
        }
    }

    private fun dayChip(d: LocalDate) = when (d) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> dayShort(d)
    }
}
