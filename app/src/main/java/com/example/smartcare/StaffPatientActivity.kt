package com.example.smartcare

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.StaffAppointment
import com.example.smartcare.data.StaffPatientFile
import com.example.smartcare.data.StaffPatientRepository
import com.example.smartcare.data.StaffPatients
import com.example.smartcare.ui.CardKit
import com.example.smartcare.ui.PatientAvatar
import com.example.smartcare.util.DateText
import com.example.smartcare.util.maskIc
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Staff (receptionist): one patient's file, to look at. Contact details (with Call / SMS),
 * attendance, bookings and open follow-ups. Booking and creating follow-ups stay on their own
 * screens. Diagnosis, doctor's notes, medicine and MCs are not read here: they stay with the
 * doctor (role-based access).
 */
class StaffPatientActivity : ClinicListActivity() {

    override val screenTitle = R.string.staff_patient_title
    override val screenSubtitle = R.string.staff_patient_sub

    private val patientId by lazy { intent.getIntExtra(EXTRA_PATIENT_ID, -1) }

    override fun onResume() {
        super.onResume()
        load()   // again after booking or creating a follow-up
    }

    private fun load() {
        if (patientId <= 0) { finish(); return }
        showLoading(true)
        lifecycleScope.launch {
            StaffPatientRepository.loadFile(patientId)
                .onSuccess { show(it) }
                .onFailure { showLoadError(it) }
        }
    }

    private fun show(file: StaffPatientFile) {
        showLoading(false)
        showMessage(null)
        clearCards()
        addCard(profileCard(file))
        addCard(attendanceCard(file))
        addCard(upcomingCard(file.upcoming))
        addCard(pastCard(file.past))
        addCard(followUpCard(file))
    }

    // ---------- cards ----------

    private fun profileCard(file: StaffPatientFile) = CardKit.card(this).apply {
        val p = file.patient
        val details = LinearLayout(this@StaffPatientActivity).apply { orientation = LinearLayout.VERTICAL }
        details.addView(CardKit.title(this@StaffPatientActivity, p.fullName))
        CardKit.addLine(details, getString(R.string.staff_patient_ic), p.icNumber?.let { maskIc(it) })
        CardKit.addLine(details, getString(R.string.staff_patient_age), StaffPatients.age(p.dateOfBirth, LocalDate.now())?.toString())
        CardKit.addLine(details, getString(R.string.staff_patient_gender), p.gender?.lowercase()?.replaceFirstChar { it.uppercase() })
        addView(
            PatientAvatar.row(this@StaffPatientActivity, lifecycleScope, p.gender, p.patientId, p.photoVersion, 72, details),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (8 * resources.displayMetrics.density).toInt() } // room before Phone
        )
        CardKit.addLine(this, getString(R.string.staff_patient_phone), p.phone ?: getString(R.string.staff_patient_no_phone))
        CardKit.addLine(this, getString(R.string.staff_patient_email), p.email)

        val phone = p.phone
        if (phone != null) {
            addView(CardKit.buttonRow(this@StaffPatientActivity, listOf(
                CardKit.button(this@StaffPatientActivity, getString(R.string.clinic_action_call), CardKit.ButtonStyle.OUTLINED) {
                    open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)))
                },
                CardKit.button(this@StaffPatientActivity, getString(R.string.clinic_action_sms), CardKit.ButtonStyle.OUTLINED) {
                    open(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone, null)))
                },
            )))
        }
    }

    private fun attendanceCard(file: StaffPatientFile) = CardKit.card(this).apply {
        val count = file.attendance
        addView(CardKit.title(this@StaffPatientActivity, getString(R.string.staff_patient_attendance)))
        if (count.attended + count.noShow + count.cancelled == 0) {
            addView(note(getString(R.string.staff_patient_no_visits_yet)))
            return@apply
        }
        CardKit.addLine(this, getString(R.string.staff_patient_attended), count.attended.toString())
        CardKit.addLine(this, getString(R.string.staff_patient_no_show), count.noShow.toString(), danger = count.noShow > 0)
        CardKit.addLine(this, getString(R.string.staff_patient_cancelled), count.cancelled.toString())
        if (count.noShow > 0) {
            addView(CardKit.chipRow(this@StaffPatientActivity,
                CardKit.chip(this@StaffPatientActivity, getString(R.string.staff_patient_missed_before), CardKit.Tone.WARN)))
        }
    }

    private fun upcomingCard(list: List<StaffAppointment>) = CardKit.card(this).apply {
        addView(CardKit.title(this@StaffPatientActivity, getString(R.string.staff_patient_upcoming)))
        if (list.isEmpty()) addView(note(getString(R.string.staff_patient_no_upcoming)))
        for (a in list) appointmentLine(this, a)
    }

    private fun pastCard(list: List<StaffAppointment>) = CardKit.card(this).apply {
        addView(CardKit.title(this@StaffPatientActivity, getString(R.string.staff_patient_past)))
        if (list.isEmpty()) addView(note(getString(R.string.staff_patient_no_past)))
        for (a in list.take(PAST_SHOWN)) appointmentLine(this, a)
        if (list.size > PAST_SHOWN) addView(note(getString(R.string.staff_patient_past_latest)))
        addView(note(getString(R.string.staff_patient_private)))
    }

    private fun followUpCard(file: StaffPatientFile) = CardKit.card(this).apply {
        addView(CardKit.title(this@StaffPatientActivity, getString(R.string.staff_patient_follow_ups)))
        val items = file.openFollowUps
        when {
            items == null -> addView(note(getString(R.string.staff_patient_follow_ups_failed)))
            items.isEmpty() -> addView(note(getString(R.string.staff_patient_no_follow_ups)))
            else -> for (f in items) {
                val label = DateText.pretty(f.type)
                val due = f.dueDate?.let { getString(R.string.staff_patient_due) + " " + DateText.date(it) }
                CardKit.addLine(this, label, listOfNotNull(due, f.assignedStaffName?.let {
                    getString(R.string.staff_patient_assigned) + " " + it
                }).joinToString(" · ").ifEmpty { DateText.pretty(f.status) })
            }
        }
        if (!items.isNullOrEmpty()) {
            addView(CardKit.buttonRow(this@StaffPatientActivity, listOf(
                CardKit.button(this@StaffPatientActivity, getString(R.string.staff_patient_go_follow_ups), CardKit.ButtonStyle.OUTLINED) {
                    startActivity(Intent(this@StaffPatientActivity, FollowUpsActivity::class.java))
                }
            )))
        }
    }

    // ---------- helpers ----------

    /** "Mon, 15 Dec 2026 · 10:00 AM – 10:20 AM: Dr Lee · Booked" */
    private fun appointmentLine(card: LinearLayout, a: StaffAppointment) {
        CardKit.addLine(card, DateText.slotLine(a.slotStart, a.slotEnd), "${a.doctorName} · ${DateText.pretty(a.bookingStatus)}")
    }

    /** Small grey sentence inside a card. */
    private fun note(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(ContextCompat.getColor(this@StaffPatientActivity, R.color.ink_sub))
        setPadding(0, dp(6), 0, 0)
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(getString(R.string.clinic_error_generic))
        }
    }

    companion object {
        private const val EXTRA_PATIENT_ID = "patient_id"
        private const val PAST_SHOWN = 10

        fun intent(context: Context, patientId: Int): Intent =
            Intent(context, StaffPatientActivity::class.java).putExtra(EXTRA_PATIENT_ID, patientId)
    }
}
