package com.example.smartcare.chat

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicLong

// ---------------------------------------------------------------------------------------------
// What the bot works with (filled by ChatBackend: a fake one now, Supabase in the next step)
// ---------------------------------------------------------------------------------------------

/** What one message means: the intent from our own model plus the details found in it. */
data class Understanding(
    val intent: String,                 // BOOK, CANCEL, VIEW_APPOINTMENTS, CLINIC_INFO, FAQ, GREETING, FALLBACK
    val confidence: Double,
    val source: String = "OWN_MODEL",   // OWN_MODEL, AI_API, RULE_FALLBACK
    val date: LocalDate? = null,
    val time: String? = null,           // "HH:mm", 24-hour
    val doctorId: Int? = null,
    val pastDate: Boolean = false,
)

data class DoctorOption(val doctorId: Int, val name: String, val specialty: String?, val freeSlots: Int)

/** One appointment slot. [free] is false when it is fully booked (shown crossed out). */
data class SlotOption(
    val slotId: Int,
    val doctorId: Int,
    val doctorName: String,
    val start: LocalDateTime,
    val free: Boolean,
)

/** One of the patient's own active appointments. */
data class ApptOption(val appointmentId: Int, val doctorName: String, val start: LocalDateTime)

data class ClinicInfo(
    val name: String,
    val address: String?,
    val phone: String?,
    val hours: String?,
    val cancelCutoffHours: Int,
    /** Most active appointments a patient may hold (clinic_setting); null = not known. */
    val maxActive: Int? = null,
)

data class FaqEntry(val faqId: Int, val category: String, val question: String, val answer: String)

data class Booked(val appointmentId: Int, val checkinCode: String)

/**
 * What get_reschedule_slots says about one appointment: its slot and doctor, until when it
 * can be changed, and the open times of the next 2 weeks (full ones with free = false).
 */
data class ReschedOptions(
    val currentSlotId: Int,
    val doctorId: Int,
    val doctorName: String,
    val changeUntil: LocalDateTime?,
    val cutoffHours: Int?,
    val slots: List<ReschedSlot>,
)

data class ReschedSlot(val slot: SlotOption, val specialty: String?)

/** One open follow-up the clinic set for the patient (my_follow_ups). [linked] = a revisit already booked. */
data class FollowUpNote(val type: String, val dueDate: LocalDate?, val doctorName: String, val linked: Boolean)

/**
 * One of the patient's own finished visits (get_visit_records), newest first. Shown only in a
 * [RecordItem], which is never written to the chat log.
 */
data class VisitNote(
    val start: LocalDateTime,
    val doctorName: String,
    val complaint: String,
    val diagnosis: String,
    val mcStart: LocalDate?,
    val mcEnd: LocalDate?,
    /** One line per medicine, already written out (ChatEngine.medicineLine). */
    val medicines: List<String>,
)

// ---------------------------------------------------------------------------------------------
// What the patient can tap
// ---------------------------------------------------------------------------------------------

sealed interface ChatAction {
    /** A menu chip: same as typing a clear request for [intent]. */
    data class Menu(val intent: String) : ChatAction
    data class PickDate(val date: LocalDate) : ChatAction
    data class PickDoctor(val doctorId: Int) : ChatAction
    data class PickSlot(val slotId: Int) : ChatAction
    data class PickAppointment(val appointmentId: Int) : ChatAction
    data class ShowFaq(val faqId: Int) : ChatAction

    /** Change the patient's appointment, starting at [date] (an earlier free day). */
    data class RescheduleTo(val date: LocalDate) : ChatAction

    /** Start a booking with the visit reason already filled in ("Follow-up", "Fever"). */
    data class BookFor(val reason: String) : ChatAction
    data object Confirm : ChatAction
    data object Decline : ChatAction
    data object ChangeTime : ChatAction
    data object ChangeDoctor : ChatAction
    data object ChangeDay : ChatAction

    // Screen-only actions: they open something and are not a chat turn.
    data object OpenMyAppointments : ChatAction
    data object OpenMyRecords : ChatAction
    data class Call(val number: String) : ChatAction
}

data class ChipOption(val label: String, val action: ChatAction, val enabled: Boolean = true)

// ---------------------------------------------------------------------------------------------
// What the chat list shows
// ---------------------------------------------------------------------------------------------

object ChatIds {
    private val next = AtomicLong(1)
    fun next(): Long = next.getAndIncrement()
}

sealed interface ChatItem {
    val id: Long

    /** Items the patient can act on. They are switched off once the chat moves on. */
    sealed interface Live : ChatItem {
        val active: Boolean
        fun off(): ChatItem
    }
}

data class DayItem(val label: String, override val id: Long = ChatIds.next()) : ChatItem

data class UserItem(val text: String, val time: String, override val id: Long = ChatIds.next()) : ChatItem

/** A bot bubble. [bold] is a part of [text] shown in bold (for example a date). */
data class BotItem(val text: String, val bold: String? = null, override val id: Long = ChatIds.next()) : ChatItem

data class ChipsItem(
    val chips: List<ChipOption>,
    override val active: Boolean = true,
    override val id: Long = ChatIds.next(),
) : ChatItem.Live {
    override fun off() = copy(active = false)
}

data class DoctorsItem(
    val doctors: List<DoctorOption>,
    override val active: Boolean = true,
    override val id: Long = ChatIds.next(),
) : ChatItem.Live {
    override fun off() = copy(active = false)
}

data class AppointmentsItem(
    val appointments: List<ApptOption>,
    override val active: Boolean = true,
    override val id: Long = ChatIds.next(),
) : ChatItem.Live {
    override fun off() = copy(active = false)
}

data class ConfirmRow(val kind: Kind, val label: String, val value: String) {
    enum class Kind { DOCTOR, DATE, TIME, REASON, DIAGNOSIS, MEDICINE, MC }
}

data class ConfirmItem(
    val title: String,
    val rows: List<ConfirmRow>,
    val confirmLabel: String,
    val declineLabel: String,
    override val active: Boolean = true,
    override val id: Long = ChatIds.next(),
) : ChatItem.Live {
    override fun off() = copy(active = false)
}

data class SuccessItem(
    val title: String,
    val detail: String,
    val code: String?,
    override val id: Long = ChatIds.next(),
) : ChatItem

/**
 * The patient's own record (last visit, medicine, MC). Private: the chat log keeps only
 * [title], never the rows or the note (ChatLog.botText).
 */
data class RecordItem(
    val title: String,
    val rows: List<ConfirmRow>,
    val note: String? = null,
    override val id: Long = ChatIds.next(),
) : ChatItem

/** Yellow information box, for example the cancellation cut-off. */
data class NoticeItem(val text: String, override val id: Long = ChatIds.next()) : ChatItem

/** "I can't give medical advice" card. [emergency] adds the call-999 button. */
data class SafetyItem(
    val title: String,
    val text: String,
    val clinicPhone: String?,
    val emergency: Boolean,
    override val id: Long = ChatIds.next(),
) : ChatItem

data class ErrorItem(
    val title: String,
    val text: String,
    override val active: Boolean = true,
    override val id: Long = ChatIds.next(),
) : ChatItem.Live {
    override fun off() = copy(active = false)
}

data object TypingItem : ChatItem {
    override val id: Long = -1
}
