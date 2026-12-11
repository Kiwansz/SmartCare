package com.example.smartcare

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.Account
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.ClinicSettings
import com.example.smartcare.data.DoctorQueueRepository
import com.example.smartcare.data.QueueVisit
import com.example.smartcare.staff.StaffFeature
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Staff home, navy theme. Shows the user's own account (name, role) and the
 * clinic_setting row, and routes clinic feature tiles to their respective screens.
 */
class StaffHomeActivity : BaseActivity() {

    private lateinit var stateLoading: View
    private lateinit var stateError: View
    private lateinit var content: View
    private var isDoctor = false
    private var doctorName = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_staff_home)

        stateLoading = findViewById(R.id.stateLoading)
        stateError = findViewById(R.id.stateError)
        content = findViewById(R.id.content)

        findViewById<TextView>(R.id.tvGreeting).setText(greeting())
        findViewById<MaterialButton>(R.id.btnRetry).setOnClickListener { load() }
        findViewById<View>(R.id.btnProfile).setOnClickListener {
            startActivity(Intent(this, StaffProfileActivity::class.java))
        }

        load()
    }

    private fun load() {
        showState(loading = true)
        lifecycleScope.launch {
            val clinicJob = async { AuthRepository.loadClinicSettings() }
            val accountResult = AuthRepository.loadCurrentAccount()

            accountResult
                .onSuccess { acc ->
                    when {
                        acc == null -> goToRolePicker()
                        acc.role == "ADMIN" -> blockAdmin()
                        acc.role == "PATIENT" -> goAfterLogin(acc)
                        else -> {
                            showAccount(acc)
                            showClinic(clinicJob.await().getOrNull())
                            showState(loading = false)
                        }
                    }
                }
                .onFailure {
                    findViewById<TextView>(R.id.tvError).text = it.friendly()
                    showState(loading = false, error = true)
                }
        }
    }

    private fun showAccount(acc: Account) {
        findViewById<TextView>(R.id.tvName).text = acc.fullName
        findViewById<TextView>(R.id.tvRoleBadge).apply {
            setText(if (acc.role == "DOCTOR") R.string.role_badge_doctor else R.string.role_badge_staff)
            visibility = View.VISIBLE
        }
        isDoctor = acc.role == "DOCTOR"
        doctorName = acc.fullName
        if (isDoctor) {
            for (id in listOf(R.id.doctorOverview, R.id.doctorUpcoming, R.id.tvDoctorDate, R.id.demoRulesToggle, R.id.demoPrescriptionShortcut)) {
                findViewById<View>(id).visibility = View.VISIBLE
            }
            findViewById<TextView>(R.id.staffTilesTitle).setText(R.string.demo_work)
            findViewById<View>(R.id.clinicRulesHeader).visibility = View.GONE
            val rules = findViewById<View>(R.id.clinicRulesContent)
            rules.visibility = View.GONE
            findViewById<TextView>(R.id.demoRulesToggle).setOnClickListener {
                val expanded = rules.visibility != View.VISIBLE
                rules.visibility = if (expanded) View.VISIBLE else View.GONE
                (it as TextView).setText(if (expanded) R.string.demo_rules_hide else R.string.demo_rules_show)
            }
            findViewById<View>(R.id.demoQueueAll).setOnClickListener { openFeature(StaffFeature.TODAYS_PATIENTS) }
            findViewById<View>(R.id.demoPrescriptionShortcut).setOnClickListener { openFeature(StaffFeature.PRESCRIPTIONS) }
            showDoctorOverview()
            showTiles(listOf(StaffFeature.TODAYS_PATIENTS, StaffFeature.MEDICAL_RECORDS, null, StaffFeature.FOLLOW_UPS))
        } else {
            showTiles(StaffFeature.forRole(acc.role))
        }
    }

    /** Two tiles per row, in registry order; routes implemented modules or opens "Coming soon". */
    private fun showTiles(features: List<StaffFeature?>) {
        val grid = findViewById<LinearLayout>(R.id.tilesGrid)
        grid.removeAllViews()
        findViewById<View>(R.id.tvTilesNone).visibility = if (features.isEmpty()) View.VISIBLE else View.GONE
        features.chunked(2).forEachIndexed { rowIndex, pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
            }
            for (i in 0 until 2) {
                val feature = pair.getOrNull(i)
                val tile = layoutInflater.inflate(R.layout.view_home_tile, row, false)
                tile.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i == 0) marginEnd = dp(5) else marginStart = dp(5)
                }
                if (feature == null && isDoctor && rowIndex == 1 && i == 0) {
                    tile.findViewById<ImageView>(R.id.tileIcon).setImageResource(R.drawable.ic_sc_file)
                    tile.findViewById<TextView>(R.id.tileTitle).setText(R.string.demo_patient_history)
                    tile.findViewById<TextView>(R.id.tileSub).setText(R.string.demo_history_sub)
                    tile.setOnClickListener { startActivity(DemoConsultationActivity.doctorHistory(this)) }
                } else if (feature == null) {
                    tile.visibility = View.INVISIBLE
                } else {
                    tile.findViewById<ImageView>(R.id.tileIcon).setImageResource(feature.icon)
                    val showCompleted = isDoctor && feature == StaffFeature.MEDICAL_RECORDS
                    tile.findViewById<TextView>(R.id.tileTitle).setText(if (showCompleted) R.string.demo_completed_visits else feature.title)
                    tile.findViewById<TextView>(R.id.tileSub).setText(if (showCompleted) R.string.demo_completed_sub else feature.subtitle)
                    tile.setOnClickListener { openFeature(feature) }
                }
                row.addView(tile)
            }
            grid.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { if (rowIndex > 0) topMargin = dp(10) })
        }
    }

    override fun onResume() {
        super.onResume()
        if (isDoctor) showDoctorOverview()
    }

    private fun showDoctorOverview() {
        val day = java.time.LocalDate.now(DemoConsultationActivity.malaysia)
        findViewById<TextView>(R.id.tvDoctorDate).text =
            day.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", java.util.Locale.forLanguageTag("en-MY")))
        val queue = findViewById<LinearLayout>(R.id.demoDashboardQueue)
        val empty = findViewById<TextView>(R.id.demoQueueEmpty)
        lifecycleScope.launch {
            DoctorQueueRepository.schedule(days = 7)
                .onSuccess { visits -> renderDoctorOverview(day, visits) }
                .onFailure {
                    queue.removeAllViews()
                    empty.text = getString(R.string.queue_load_failed)
                    empty.visibility = View.VISIBLE
                }
        }
    }

    /** Today's counts, the next two patients still to be seen, and the coming days. */
    private fun renderDoctorOverview(day: java.time.LocalDate, visits: List<QueueVisit>) {
        val today = visits.filter { it.start.toLocalDate() == day }
        findViewById<TextView>(R.id.demoOverviewTotal).text = today.size.toString()
        findViewById<TextView>(R.id.demoOverviewWaiting).text = today.count { it.waiting }.toString()
        findViewById<TextView>(R.id.demoOverviewCompleted).text = today.count { it.done }.toString()

        val queue = findViewById<LinearLayout>(R.id.demoDashboardQueue)
        val empty = findViewById<TextView>(R.id.demoQueueEmpty)
        queue.removeAllViews()
        // Checked-in patients first, then those still to arrive, each by time.
        val toSee = today.filterNot { it.done }.sortedWith(compareBy({ !it.checkedIn }, { it.start }))
        empty.setText(R.string.demo_queue_empty)
        empty.visibility = if (toSee.isEmpty()) View.VISIBLE else View.GONE
        toSee.take(2).forEachIndexed { index, visit ->
            val card = layoutInflater.inflate(R.layout.item_demo_consultation_patient, queue, false)
            DemoConsultationActivity.bindQueueCard(this, card, visit, next = index == 0, doctorName = doctorName)
            if (index == 0 && visit.checkedIn) card.setBackgroundResource(R.drawable.bg_tile_icon)
            queue.addView(card)
        }

        val upcomingRows = findViewById<LinearLayout>(R.id.demoDashboardUpcoming)
        upcomingRows.removeAllViews()
        val later = visits.filter { it.start.toLocalDate().isAfter(day) && !it.done }.take(3)
        if (later.isEmpty()) {
            val row = layoutInflater.inflate(R.layout.view_profile_row, upcomingRows, false)
            row.findViewById<TextView>(R.id.rowLabel).setText(R.string.queue_upcoming_none)
            row.findViewById<TextView>(R.id.rowValue).text = ""
            upcomingRows.addView(row)
        }
        later.forEach { visit ->
            val row = layoutInflater.inflate(R.layout.view_profile_row, upcomingRows, false)
            row.findViewById<TextView>(R.id.rowLabel).text =
                getString(R.string.demo_upcoming_status,
                    visit.start.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm")))
            row.findViewById<TextView>(R.id.rowValue).text = visit.patientName
            upcomingRows.addView(row)
        }
    }

    private fun openFeature(feature: StaffFeature) {
        if (isDoctor && feature == StaffFeature.TODAYS_PATIENTS) {
            startActivity(DemoConsultationActivity.realQueue(this, doctorName))
            return
        }
        val destination: Class<*>? = when (feature.title) {
            R.string.feature_attendance -> AttendanceActivity::class.java   // add this line
            R.string.feature_reminders -> RemindersActivity::class.java
            R.string.feature_follow_ups -> FollowUpsActivity::class.java
            else -> null
        }
        if (destination != null) {
            startActivity(Intent(this, destination))
        } else {
            ComingSoonActivity.open(this, feature)
        }
    }

    private fun showClinic(settings: ClinicSettings?) {
        findViewById<TextView>(R.id.tvClinicName).apply {
            val name = settings?.clinicName?.takeIf { it.isNotBlank() }
            text = name
            visibility = if (name != null) View.VISIBLE else View.GONE
        }
        showRules(settings)
    }

    private fun showRules(s: ClinicSettings?) {
        val card = findViewById<View>(R.id.cardRules)
        val empty = findViewById<View>(R.id.tvRulesEmpty)
        val hasRules = s != null && listOf(s.gracePeriodMinutes, s.cancelCutoffHours, s.maxActiveAppointments)
            .any { it != null }
        card.visibility = if (hasRules) View.VISIBLE else View.GONE
        empty.visibility = if (hasRules) View.GONE else View.VISIBLE
        if (s == null || !hasRules) return

        val notSet = getString(R.string.rule_not_set)
        setRow(R.id.rowGrace, R.string.rule_grace_period,
            s.gracePeriodMinutes?.let { resources.getQuantityString(R.plurals.rule_minutes, it, it) } ?: notSet)
        setRow(R.id.rowCutoff, R.string.rule_cancel_cutoff,
            s.cancelCutoffHours?.let { resources.getQuantityString(R.plurals.rule_hours_before, it, it) } ?: notSet)
        setRow(R.id.rowMaxActive, R.string.rule_max_active,
            s.maxActiveAppointments?.let { resources.getQuantityString(R.plurals.rule_max_active_value, it, it) } ?: notSet)
        setRow(R.id.rowClinicPhone, R.string.rule_clinic_phone, s.phone)
        setRow(R.id.rowClinicAddress, R.string.rule_clinic_address, s.address)
    }

    private fun setRow(id: Int, @StringRes label: Int, value: String?) {
        val row = findViewById<View>(id)
        row.visibility = if (value.isNullOrBlank()) View.GONE else View.VISIBLE
        row.findViewById<TextView>(R.id.rowLabel).setText(label)
        row.findViewById<TextView>(R.id.rowValue).text = value
    }

    private fun blockAdmin() {
        toast(R.string.admin_use_web_panel)
        logOut()
    }

    private fun logOut() {
        lifecycleScope.launch {
            AuthRepository.signOut()
            goToRolePicker()
        }
    }

    private fun showState(loading: Boolean, error: Boolean = false) {
        stateLoading.visibility = if (loading) View.VISIBLE else View.GONE
        stateError.visibility = if (!loading && error) View.VISIBLE else View.GONE
        content.visibility = if (!loading && !error) View.VISIBLE else View.GONE
    }

    private fun greeting(): Int = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> R.string.greeting_morning
        in 12..17 -> R.string.greeting_afternoon
        else -> R.string.greeting_evening
    }
}