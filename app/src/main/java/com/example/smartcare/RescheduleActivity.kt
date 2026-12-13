package com.example.smartcare

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.AppointmentRepository
import com.example.smartcare.data.RescheduleOptions
import com.example.smartcare.data.RescheduleRepository
import com.example.smartcare.data.RescheduleSlot
import com.example.smartcare.ui.ApptKit
import com.example.smartcare.ui.CardKit
import com.example.smartcare.util.DateText
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Patient: move one booking to another time.
 * Shows the current booking (muted), the change deadline, then every free time in the
 * next 14 days in one list: grouped by day, then by doctor (the patient's own doctor first).
 * A doctor filter narrows it to one doctor. The bottom bar says where the booking will move.
 *
 * Reads get_reschedule_slots and saves with reschedule_appointment, which checks every
 * rule again (deadline, full time, booking limit), so the screen is only a guide.
 */
class RescheduleActivity : BaseActivity() {

    private lateinit var currentCard: View
    private lateinit var currentWhen: TextView
    private lateinit var currentDoctor: TextView
    private lateinit var currentReason: TextView
    private lateinit var cutoffNotice: TextView
    private lateinit var picker: View
    private lateinit var listTitle: TextView
    private lateinit var doctorScroll: View
    private lateinit var doctorRow: LinearLayout
    private lateinit var timeContainer: LinearLayout
    private lateinit var progress: View
    private lateinit var errorBox: LinearLayout
    private lateinit var summary: TextView
    private lateinit var confirmButton: MaterialButton
    private lateinit var confirmProgress: View

    private var appointmentId = 0
    private var options: RescheduleOptions? = null
    private var canChange = false
    private var submitting = false

    // Kept across rotation.
    private var doctorFilter = 0            // 0 = all doctors
    private var selectedSlotId: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reschedule)
        setupHeader(title = R.string.resched_title, subtitle = R.string.resched_subtitle)

        appointmentId = intent.getIntExtra(EXTRA_APPOINTMENT_ID, 0)
        savedInstanceState?.let {
            doctorFilter = it.getInt(STATE_DOCTOR, 0)
            selectedSlotId = it.getInt(STATE_SLOT, 0).takeIf { id -> id > 0 }
        }

        currentCard = findViewById(R.id.currentCard)
        currentWhen = findViewById(R.id.currentWhen)
        currentDoctor = findViewById(R.id.currentDoctor)
        currentReason = findViewById(R.id.currentReason)
        cutoffNotice = findViewById(R.id.cutoffNotice)
        picker = findViewById(R.id.picker)
        listTitle = findViewById(R.id.listTitle)
        doctorScroll = findViewById(R.id.doctorScroll)
        doctorRow = findViewById(R.id.doctorRow)
        timeContainer = findViewById(R.id.timeContainer)
        progress = findViewById(R.id.progress)
        errorBox = findViewById(R.id.errorBox)
        summary = findViewById(R.id.summary)
        confirmButton = findViewById(R.id.confirmButton)
        confirmProgress = findViewById(R.id.confirmProgress)

        confirmButton.setOnClickListener { submit() }

        if (appointmentId <= 0) {
            finish()
            return
        }
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_DOCTOR, doctorFilter)
        outState.putInt(STATE_SLOT, selectedSlotId ?: 0)
    }

    // ---------- loading ----------

    private fun load() {
        progress.visibility = View.VISIBLE
        errorBox.visibility = View.GONE
        picker.visibility = View.GONE
        updateBar()

        lifecycleScope.launch {
            RescheduleRepository.getOptions(appointmentId)
                .onSuccess { result ->
                    progress.visibility = View.GONE
                    options = result
                    show(result)
                }
                .onFailure { error ->
                    progress.visibility = View.GONE
                    options = null
                    showLoadError(ApptKit.errorMessage(error, getString(R.string.clinic_error_generic)))
                }
        }
    }

    private fun showLoadError(message: String) {
        currentCard.visibility = View.GONE
        cutoffNotice.visibility = View.GONE
        picker.visibility = View.GONE
        errorBox.removeAllViews()
        errorBox.addView(ApptKit.emptyState(this, R.drawable.ic_sc_calendar,
            getString(R.string.resched_load_failed), message))
        errorBox.addView(CardKit.button(this, getString(R.string.resched_retry)) { load() }.apply {
            minimumHeight = dp(48)
        }, LinearLayout.LayoutParams(dp(160), ViewGroup.LayoutParams.WRAP_CONTENT))
        errorBox.visibility = View.VISIBLE
        updateBar()
    }

    private fun show(o: RescheduleOptions) {
        // Current booking
        currentWhen.text = DateText.slotLine(o.slotStart, o.slotEnd)
        currentDoctor.text = listOfNotNull(o.doctorName, o.specialization?.takeIf { it.isNotBlank() })
            .joinToString(" · ")
        currentReason.visibility = if (o.visitReason.isNullOrBlank()) View.GONE else View.VISIBLE
        currentReason.text = getString(R.string.resched_reason, o.visitReason.orEmpty())
        currentCard.visibility = View.VISIBLE

        // Deadline: the same rule the database uses (cut-off hours before the current time).
        val deadline = DateText.millis(o.changeUntil)
        val now = DateText.millis(o.serverNow) ?: System.currentTimeMillis()
        val active = o.bookingStatus in ApptKit.ACTIVE_BOOKING
        canChange = active && (deadline == null || now < deadline)
        val deadlineText = deadline?.let { SimpleDateFormat("EEE, d MMM, h:mm a", Locale.getDefault()).format(Date(it)) }
        when {
            !active -> notice(getString(R.string.resched_not_active), warn = true)
            !canChange -> notice(getString(R.string.resched_too_late, deadlineText.orEmpty()), warn = true)
            deadlineText != null -> notice(getString(R.string.resched_change_until, deadlineText), warn = false)
            else -> cutoffNotice.visibility = View.GONE
        }

        if (!canChange) {
            picker.visibility = View.GONE
            selectedSlotId = null
            updateBar()
            return
        }

        // Keep what was chosen before a rotation or a retry, if it is still there.
        if (doctorFilter != 0 && doctors(o).none { it.first == doctorFilter }) doctorFilter = 0
        if (selectedSlotId != null && pickable(o).none { it.slotId == selectedSlotId }) selectedSlotId = null

        picker.visibility = View.VISIBLE
        drawDoctors()
        drawList()
        updateBar()
    }

    private fun notice(text: String, warn: Boolean) {
        cutoffNotice.text = text
        cutoffNotice.setBackgroundResource(if (warn) R.drawable.appt_banner_warn else R.drawable.appt_banner_info)
        cutoffNotice.setTextColor(getColor(if (warn) R.color.clinic_warn_text else R.color.ink))
        ContextCompat.getDrawable(this, if (warn) R.drawable.ic_sc_lock else R.drawable.ic_sc_clock)?.mutate()?.let {
            it.setBounds(0, 0, dp(16), dp(16))
            it.setTint(getColor(if (warn) R.color.clinic_warn_text else R.color.ink_sub))
            cutoffNotice.setCompoundDrawablesRelative(it, null, null, null)
        }
        cutoffNotice.visibility = View.VISIBLE
    }

    // ---------- choices ----------

    /** Doctors with at least one free time: the patient's own doctor first. */
    private fun doctors(o: RescheduleOptions): List<Pair<Int, String>> =
        pickable(o).map { it.doctorId to it.doctorName }.distinct()
            .sortedWith(compareBy({ it.first != o.doctorId }, { it.second }))

    /** Times that can be picked: not full and not the current one. */
    private fun pickable(o: RescheduleOptions) = o.slots.filter { !it.full && it.slotId != o.slotId }

    private fun matchesFilter(slot: RescheduleSlot) = doctorFilter == 0 || slot.doctorId == doctorFilter

    // ---------- drawing ----------

    private fun drawDoctors() {
        val o = options ?: return
        val list = doctors(o)
        // A filter only helps when there is more than one doctor to choose from.
        doctorScroll.visibility = if (list.size > 1) View.VISIBLE else View.GONE
        doctorRow.removeAllViews()

        val entries = listOf(0 to getString(R.string.book_all_doctors)) + list.map { (id, name) ->
            id to if (id == o.doctorId) getString(R.string.resched_your_doctor, name) else name
        }
        entries.forEachIndexed { i, (id, label) ->
            val selected = id == doctorFilter
            val chip = CardKit.filterChip(this, if (selected) "✓ $label" else label, selected) {
                doctorFilter = id
                drawDoctors()
                drawList()
            }.apply {
                minHeight = dp(48)
                gravity = Gravity.CENTER
                contentDescription = if (selected) getString(R.string.resched_cd_selected, label) else label
            }
            doctorRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (i > 0) marginStart = dp(8) })
        }
    }

    /** Every day that has a free time, then each doctor's times on that day. */
    private fun drawList() {
        val o = options ?: return
        timeContainer.removeAllViews()

        val free = pickable(o).filter { matchesFilter(it) }
        listTitle.text = resources.getQuantityString(R.plurals.resched_list_title, free.size, free.size)
        if (free.isEmpty()) {
            timeContainer.addView(ApptKit.emptyState(this, R.drawable.ic_sc_calendar,
                getString(R.string.resched_empty_all),
                getString(if (doctorFilter != 0) R.string.resched_empty_all_sub else R.string.resched_empty_all_sub_single)))
            return
        }

        // Days with at least one free time. On those days, full and current times are shown too,
        // so the patient can see why a time is missing.
        val days = free.map { DateText.dayKey(it.slotStart) }.distinct().sorted()
        val showDoctorNames = doctors(o).size > 1 && doctorFilter == 0

        days.forEachIndexed { i, day ->
            val onDay = o.slots.filter { DateText.dayKey(it.slotStart) == day && matchesFilter(it) }
            val freeCount = onDay.count { !it.full && it.slotId != o.slotId }
            timeContainer.addView(ApptKit.sectionHeader(this,
                getString(R.string.resched_day_header, DateText.relativeDay(day + "T00:00:00"), freeCount),
                first = i == 0))

            val byDoctor = onDay.groupBy { it.doctorId }.entries
                .sortedWith(compareBy({ it.key != o.doctorId }, { it.value.first().doctorName }))
            byDoctor.forEach { (doctorId, slots) ->
                // Skip a doctor whose times on this day are all full.
                if (slots.none { !it.full && it.slotId != o.slotId }) return@forEach
                if (showDoctorNames) timeContainer.addView(doctorLabel(o, doctorId, slots.first()))
                slots.sortedBy { it.slotStart }.chunked(COLUMNS).forEach { row -> timeContainer.addView(timeRow(o, row)) }
            }
        }
    }

    private fun doctorLabel(o: RescheduleOptions, doctorId: Int, slot: RescheduleSlot) = TextView(this).apply {
        val name = if (doctorId == o.doctorId) getString(R.string.resched_your_doctor, slot.doctorName) else slot.doctorName
        text = listOfNotNull(name, slot.specialization?.takeIf { it.isNotBlank() }).joinToString(" · ")
        textSize = 13f
        typeface = ResourcesCompat.getFont(context, R.font.figtree_semibold)
        setTextColor(getColor(R.color.ink))
        setPadding(0, dp(2), 0, dp(8))
    }

    private fun timeRow(o: RescheduleOptions, row: List<RescheduleSlot>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
            for (i in 0 until COLUMNS) {
                val params = LinearLayout.LayoutParams(0, dp(58), 1f).apply { if (i > 0) marginStart = dp(8) }
                val slot = row.getOrNull(i)
                addView(if (slot == null) View(context) else timeChip(o, slot), params)
            }
        }

    private fun timeChip(o: RescheduleOptions, slot: RescheduleSlot): LinearLayout {
        val isCurrent = slot.slotId == o.slotId
        val selected = slot.slotId == selectedSlotId
        val enabled = !isCurrent && !slot.full
        val time = DateText.time(slot.slotStart)
        val sub = when {
            isCurrent -> getString(R.string.resched_tag_current)
            slot.full -> getString(R.string.resched_tag_full)
            slot.spotsLeft <= 3 -> getString(R.string.resched_left, slot.spotsLeft)
            else -> null
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = ContextCompat.getDrawable(context, when {
                selected -> R.drawable.resched_time_on
                enabled -> R.drawable.resched_time_off
                else -> R.drawable.resched_time_muted
            })
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            alpha = if (slot.full && !isCurrent) 0.55f else 1f
            val ink = when {
                selected -> getColor(R.color.white)
                enabled -> getColor(R.color.ink)
                else -> getColor(R.color.ink_sub)
            }
            addView(label(context, if (selected) "✓ $time" else time, 14.5f, R.font.figtree_bold, ink))
            if (sub != null) {
                val subInk = when {
                    selected -> getColor(R.color.white)
                    enabled -> getColor(R.color.clinic_warn_text)
                    else -> getColor(R.color.ink_sub)
                }
                addView(label(context, sub, 11.5f, R.font.figtree_semibold, subInk))
            }
            contentDescription = buildString {
                append(DateText.relativeDay(slot.slotStart)).append(", ").append(time)
                append(", ").append(slot.doctorName)
                when {
                    isCurrent -> append(", ").append(getString(R.string.resched_cd_current))
                    slot.full -> append(", ").append(getString(R.string.resched_cd_full))
                    else -> append(", ").append(resources.getQuantityString(R.plurals.resched_cd_spots,
                        slot.spotsLeft, slot.spotsLeft))
                }
                if (selected) append(", ").append(getString(R.string.resched_cd_selected_short))
            }
            setOnClickListener {
                if (submitting) return@setOnClickListener
                selectedSlotId = if (selected) null else slot.slotId
                drawList()
                updateBar()
            }
        }
    }

    private fun label(ctx: Context, text: String, size: Float, font: Int, color: Int) = TextView(ctx).apply {
        this.text = text
        textSize = size
        typeface = ResourcesCompat.getFont(ctx, font)
        setTextColor(color)
        gravity = Gravity.CENTER
        maxLines = 1
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    // ---------- bottom bar ----------

    private fun selectedSlot(): RescheduleSlot? {
        val o = options ?: return null
        return o.slots.firstOrNull { it.slotId == selectedSlotId }
    }

    private fun updateBar() {
        val o = options
        val slot = selectedSlot()
        summary.text = when {
            o == null -> getString(R.string.resched_loading)
            !canChange -> getString(R.string.resched_bar_locked)
            slot == null -> getString(R.string.resched_pick_prompt)
            else -> {
                val whenText = DateText.millis(slot.slotStart)
                    ?.let { SimpleDateFormat("EEE d MMM, h:mm a", Locale.getDefault()).format(Date(it)) }
                    ?: DateText.slotLine(slot.slotStart, slot.slotEnd)
                if (slot.doctorId == o.doctorId) getString(R.string.resched_move_to, whenText)
                else getString(R.string.resched_move_to_with, whenText, slot.doctorName)
            }
        }
        summary.setTextColor(getColor(if (slot != null && canChange) R.color.ink else R.color.ink_sub))
        val ready = slot != null && canChange && !submitting
        confirmButton.isEnabled = ready
        confirmButton.alpha = if (ready || submitting) 1f else 0.45f
        confirmButton.setText(if (submitting) R.string.resched_confirming else R.string.resched_confirm)
        confirmProgress.visibility = if (submitting) View.VISIBLE else View.GONE
    }

    // ---------- saving ----------

    private fun submit() {
        val slot = selectedSlot() ?: return
        if (submitting || !canChange) return
        submitting = true
        updateBar()

        lifecycleScope.launch {
            AppointmentRepository.rescheduleAppointment(appointmentId = appointmentId, newSlotId = slot.slotId)
                .onSuccess { confirmation ->
                    setResult(Activity.RESULT_OK)
                    AlertDialog.Builder(this@RescheduleActivity)
                        .setTitle(R.string.mine_resched_done_title)
                        .setMessage(getString(R.string.mine_resched_done_msg, confirmation.checkinCode))
                        .setPositiveButton(R.string.mine_ok) { _, _ -> finish() }
                        .setCancelable(false)
                        .show()
                }
                .onFailure { error ->
                    submitting = false
                    AlertDialog.Builder(this@RescheduleActivity)
                        .setTitle(R.string.mine_resched_failed)
                        .setMessage(ApptKit.errorMessage(error, getString(R.string.clinic_error_generic)))
                        .setPositiveButton(R.string.mine_ok, null)
                        .show()
                    // The time may have just filled up: show fresh spots.
                    selectedSlotId = null
                    load()
                }
        }
    }

    companion object {
        private const val EXTRA_APPOINTMENT_ID = "appointment_id"
        private const val STATE_DOCTOR = "doctor"
        private const val STATE_SLOT = "slot"
        private const val COLUMNS = 3

        fun intent(context: Context, appointmentId: Int): Intent =
            Intent(context, RescheduleActivity::class.java).putExtra(EXTRA_APPOINTMENT_ID, appointmentId)
    }
}
