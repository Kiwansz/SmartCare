package com.example.smartcare.chat

import kotlinx.coroutines.delay
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * STEP 4 ONLY: a pretend bot so the chat screen can be checked on the emulator before it is
 * connected. Nothing here touches the database: "booking" and "cancelling" only change this
 * in-memory list, and the check-in code is always DEMO42. Doctor names are made up.
 * [isOnline] makes the screen show the "No connection" card when the phone is offline.
 */
class FakeChatBackend(
    private val now: () -> LocalDateTime,
    private val isOnline: () -> Boolean = { true },
) : ChatBackend {

    private fun today(): LocalDate = now().toLocalDate()

    private val doctors = listOf(
        DoctorOption(1, "Dr. Aminah Yusof", "General", 0),
        DoctorOption(2, "Dr. Farid Hassan", "General", 0),
        DoctorOption(3, "Dr. Tan Mei Ling", "Paediatrics", 0),
    )
    private val times = listOf("09:00", "09:30", "10:30", "11:00", "14:00", "15:30").map(LocalTime::parse)
    private val booked = mutableSetOf<Int>()
    private val appointments = mutableListOf<ApptOption>()
    private var nextAppointmentId = 900

    private suspend fun wait() {
        delay(700)
        if (!isOnline()) throw IOException("offline")
    }

    private fun slotId(date: LocalDate, doctorId: Int, i: Int) =
        (date.toEpochDay() % 10_000).toInt() * 100 + doctorId * 10 + i

    private fun allSlots(date: LocalDate): List<SlotOption> =
        if (date.dayOfWeek == java.time.DayOfWeek.SUNDAY) emptyList()
        else doctors.flatMap { d ->
            times.mapIndexed { i, t ->
                val id = slotId(date, d.doctorId, i)
                // Every fourth slot is shown as fully booked, to show the crossed-out chip.
                SlotOption(id, d.doctorId, d.name, date.atTime(t), free = (i + d.doctorId) % 4 != 0 && id !in booked)
            }
        }.filter { it.start.isAfter(now()) }

    override suspend fun understand(text: String): Understanding {
        wait()
        val t = ChatWords.clean(text)
        fun has(vararg words: String) = words.any { t.contains(" $it ") }
        val intent = when {
            has("batal", "batalkan", "cancel") -> "CANCEL"
            has("book", "buat", "tempah", "booking", "jumpa", "nak appointment") -> "BOOK"
            has("tengok", "check", "senarai", "my appointments", "bila", "view") -> "VIEW_APPOINTMENTS"
            has("alamat", "address", "buka", "hours", "telefon", "phone", "info", "lokasi", "where") -> "CLINIC_INFO"
            has("faq", "macam mana", "how", "boleh ke", "lambat", "late", "bawa", "bring") -> "FAQ"
            has("hi", "hai", "hello", "helo", "assalamualaikum", "salam", "hey") -> "GREETING"
            else -> "FALLBACK"
        }
        val date = when {
            has("esok", "tomorrow", "besok") -> today().plusDays(1)
            has("lusa") -> today().plusDays(2)
            has("hari ini", "today", "harini") -> today()
            else -> null
        }
        val doctor = doctors.firstOrNull { d -> has(d.name.split(' ')[1].lowercase()) }
        return Understanding(intent, if (intent == "FALLBACK") 0.4 else 0.92, date = date, doctorId = doctor?.doctorId)
    }

    override suspend fun clinicInfo(): ClinicInfo {
        wait()
        return ClinicInfo(
            name = "SmartCare Clinic",
            address = "No. 1, Jalan Clinic, Melaka",
            phone = "05-1234567",
            hours = "Mon to Fri 9:00 am to 5:00 pm, Sat 9:00 am to 1:00 pm. Closed on Sunday and public holidays.",
            cancelCutoffHours = 24,
        )
    }

    override suspend fun faq(): List<FaqEntry> {
        wait()
        return listOf(
            FaqEntry(1, "BOOKING", "How do I book an appointment? / Macam mana nak buat temujanji?",
                "Tap Book on the home screen, pick a day, a doctor and a free time, then press Confirm.\n" +
                    "Tekan Book di skrin utama, pilih hari, doktor dan masa yang kosong, kemudian tekan Confirm."),
            FaqEntry(2, "LATE_GRACE", "What if I am late? / Kalau saya lambat macam mana?",
                "Your booking is kept for 15 minutes after the start time.\n" +
                    "Tempahan anda disimpan selama 15 minit selepas masa mula."),
            FaqEntry(3, "WHAT_TO_BRING", "What should I bring to my appointment? / Apa yang perlu dibawa semasa temujanji?",
                "Bring your IC or passport, your check-in code and the medicine you are taking now.\n" +
                    "Bawa IC atau pasport, kod check-in dan ubat yang sedang anda ambil."),
        )
    }

    override suspend fun freeDays(from: LocalDate, days: Int): List<LocalDate> {
        wait()
        return (0 until days).map { from.plusDays(it.toLong()) }.filter { d -> allSlots(d).any { it.free } }
    }

    override suspend fun doctorsOn(date: LocalDate): List<DoctorOption> {
        wait()
        val slots = allSlots(date)
        return doctors.map { d -> d.copy(freeSlots = slots.count { it.doctorId == d.doctorId && it.free }) }
            .filter { d -> slots.any { it.doctorId == d.doctorId } }
    }

    override suspend fun slots(date: LocalDate, doctorId: Int): List<SlotOption> {
        wait()
        return allSlots(date).filter { it.doctorId == doctorId }
    }

    override suspend fun myActiveAppointments(): List<ApptOption> {
        wait()
        if (appointments.isEmpty()) {
            // Two pretend bookings: one in about 20 hours (inside the 24-hour cut-off, so it
            // shows the "can't cancel" notice) and one in 5 days (can be cancelled).
            val soon = now().withMinute(0).withSecond(0).withNano(0).plusHours(20)
            appointments += ApptOption(nextAppointmentId++, "Dr. Aminah Yusof", soon)
            appointments += ApptOption(nextAppointmentId++, "Dr. Tan Mei Ling", today().plusDays(5).atTime(9, 0))
        }
        return appointments.filter { it.start.isAfter(now()) }.sortedBy { it.start }
    }

    override suspend fun book(slotId: Int): Booked {
        wait()
        if (slotId in booked) error("This appointment slot is fully booked.")
        val slot = (0L until 14L).flatMap { allSlots(today().plusDays(it)) }.firstOrNull { it.slotId == slotId }
            ?: error("Appointment slot not found.")
        booked += slotId
        val appointment = ApptOption(nextAppointmentId++, slot.doctorName, slot.start)
        appointments += appointment
        return Booked(appointment.appointmentId, "DEMO42")
    }

    override suspend fun cancel(appointmentId: Int) {
        wait()
        if (!appointments.removeAll { it.appointmentId == appointmentId }) error("Appointment not found.")
    }
}
