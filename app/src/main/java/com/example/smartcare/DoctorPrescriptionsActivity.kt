package com.example.smartcare

import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.IssuedPrescription
import com.example.smartcare.data.PrescriptionVisit
import com.example.smartcare.data.SupabasePrescriptionRepository
import com.example.smartcare.data.optInt
import com.example.smartcare.data.optStr
import com.example.smartcare.data.userMessage
import com.example.smartcare.ui.SmartField
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class DoctorPrescriptionsActivity : BaseActivity() {
    private val visits by lazy { findViewById<LinearLayout>(R.id.prescriptionVisits) }
    private val detail by lazy { findViewById<LinearLayout>(R.id.prescriptionDetail) }
    private val rows by lazy { findViewById<LinearLayout>(R.id.prescriptionRows) }
    private val form by lazy { findViewById<View>(R.id.prescriptionForm) }
    private var selectedVisit: PrescriptionVisit? = null
    private val live get() = SupabasePrescriptionRepository.enabled
    private var busy = false
    /** Visit to open straight away (from a finished consultation), once. */
    private var openAppointment = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) openAppointment = intent.getIntExtra(EXTRA_OPEN_APPOINTMENT, 0)
        setContentView(R.layout.activity_doctor_prescriptions)
        setupHeader(R.string.prescriptions_title, R.string.prescriptions_subtitle)
        findViewById<View>(R.id.prescriptionDebug).isVisible = BuildConfig.DEBUG && !live
        findViewById<View>(R.id.prescriptionNotice).isVisible = !live
        findViewById<View>(R.id.prescriptionDetailRetry).setOnClickListener { selectedVisit?.let(::openVisit) }
        detail.isSaveFromParentEnabled = false
        findViewById<View>(R.id.prescriptionRetry).setOnClickListener { load() }
        findViewById<View>(R.id.prescriptionBackToVisits).setOnClickListener { showVisits() }
        findViewById<View>(R.id.prescriptionAdd).setOnClickListener { addRow() }
        findViewById<View>(R.id.prescriptionReview).setOnClickListener { review() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!busy) { if (detail.isVisible) showVisits() else finish() }
            }
        })
        load()
    }

    private fun load() {
        val progress = findViewById<View>(R.id.prescriptionProgress)
        val error = findViewById<View>(R.id.prescriptionError)
        val empty = findViewById<View>(R.id.prescriptionEmpty)
        visits.removeAllViews()
        visits.isVisible = false
        error.isVisible = false
        empty.isVisible = false
        progress.isVisible = true
        lifecycleScope.launch {
            val account = AuthRepository.loadCurrentAccount().getOrElse {
                progress.isVisible = false
                error.isVisible = true
                return@launch
            }
            if (account == null) {
                goToRolePicker()
                return@launch
            }
            if (account.role != "DOCTOR") {
                finish()
                return@launch
            }
            val appointments = if (live) {
                SupabasePrescriptionRepository.visits().getOrElse {
                    progress.isVisible = false
                    findViewById<TextView>(R.id.prescriptionErrorMessage).setText(R.string.rx_visits_error)
                    error.isVisible = true
                    return@launch
                }
            } else if (BuildConfig.DEBUG) debugVisits() else emptyList()
            if (live) findViewById<TextView>(R.id.prescriptionEmpty).setText(R.string.rx_visits_empty)
            progress.isVisible = false
            empty.isVisible = appointments.isEmpty()
            visits.isVisible = appointments.isNotEmpty()
            appointments.forEach { visit ->
                val card = layoutInflater.inflate(R.layout.item_prescription_visit, visits, false)
                val action = if (visit.hasPrescription) R.string.prescriptions_view else R.string.prescriptions_create
                card.findViewById<TextView>(R.id.prescriptionVisitPatient).text = visit.patient
                card.findViewById<TextView>(R.id.prescriptionVisitSummary).text = getString(
                    R.string.prescriptions_visit_summary,
                    visit.date.format(dateFormat),
                    getString(if (visit.hasPrescription) (if (live) R.string.rx_issued else R.string.prescriptions_example_available) else R.string.prescriptions_none)
                )
                card.findViewById<TextView>(R.id.prescriptionVisitAction).apply {
                    setText(action)
                    contentDescription = getString(R.string.prescriptions_visit_action, getString(action), visit.patient)
                    setOnClickListener { openVisit(visit) }
                }
                visits.addView(card)
            }
            appointments.find { openAppointment > 0 && it.id == openAppointment }?.let(::openVisit)
            openAppointment = 0
        }
    }

    private fun openVisit(visit: PrescriptionVisit) {
        selectedVisit = visit
        visits.isVisible = false
        detail.isVisible = true
        form.isVisible = !visit.hasPrescription && !live
        findViewById<TextView>(R.id.prescriptionIdentity).text = getString(
            R.string.prescriptions_identity, visit.patient, visit.doctor,
            visit.date.format(dateFormat), getString(R.string.prescriptions_completed)
        )
        findViewById<View>(R.id.prescriptionExample).isVisible = visit.hasPrescription && !live
        rows.removeAllViews()
        findViewById<View>(R.id.prescriptionValidation).isVisible = false
        setDetailMessage(null)
        scrollToTop()
        if (!live) {
            if (!visit.hasPrescription) addRow()
            return
        }
        val id = requireNotNull(visit.id)
        setBusy(true, R.string.rx_opening)
        lifecycleScope.launch {
            val result = SupabasePrescriptionRepository.get(id)
            setBusy(false)
            result.fold(
                onSuccess = { document ->
                    when {
                        document != null -> showIssued(document)
                        visit.hasPrescription -> setDetailMessage(getString(R.string.rx_read_access), retry = true)
                        else -> { form.isVisible = true; addRow() }
                    }
                },
                onFailure = { setDetailMessage(it.userMessage(getString(R.string.rx_read_access)), retry = true) }
            )
        }
    }

    private fun showVisits() {
        hideKeyboard()
        selectedVisit = null
        rows.removeAllViews()
        detail.isVisible = false
        if (live) load() else visits.isVisible = true
        scrollToTop()
    }

    private fun addRow() {
        val row = layoutInflater.inflate(R.layout.item_medication_editor, rows, false) as LinearLayout
        row.tag = PrescriptionRegimenEditor.attach(row)
        row.findViewById<TextView>(R.id.documentQuickSelect).apply {
            setText(R.string.rx_common)
            setOnClickListener {
                hideKeyboard()
                showPrescriptionCatalogue(this@DoctorPrescriptionsActivity) { name ->
                    row.findViewById<SmartField>(R.id.documentMedicineName).text = name
                }
            }
        }
        row.findViewById<View>(R.id.documentRemoveMedication).setOnClickListener {
            rows.removeView(row)
            updateRows()
        }
        rows.addView(row)
        updateRows()
    }

    private fun updateRows() {
        findViewById<View>(R.id.prescriptionAdd).isEnabled = rows.childCount < 50
        for (index in 0 until rows.childCount) {
            val row = rows.getChildAt(index)
            val heading = getString(R.string.prescriptions_medication, index + 1)
            row.findViewById<TextView>(R.id.documentMedicationHeading).text = heading
            row.findViewById<View>(R.id.documentRemoveMedication).apply {
                isEnabled = rows.childCount > 1
                contentDescription = getString(R.string.prescriptions_remove, heading)
            }
        }
    }

    private fun review() {
        val visit = selectedVisit ?: return
        val summaries = (0 until rows.childCount).mapNotNull { index ->
            (rows.getChildAt(index).tag as PrescriptionRegimenEditor).review(index + 1)
        }
        val validation = findViewById<TextView>(R.id.prescriptionValidation)
        validation.isVisible = summaries.isEmpty() || summaries.size != rows.childCount
        if (validation.isVisible) return
        hideKeyboard()
        val details = getString(
            R.string.prescriptions_identity, visit.patient, visit.doctor,
            visit.date.format(dateFormat), getString(R.string.prescriptions_completed)
        )
        val body = listOfNotNull(details, summaries.joinToString("\n\n") { it.summary },
            getString(R.string.prescriptions_unavailable).takeUnless { live })
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.prescriptions_review)
            .setMessage(body.joinToString("\n\n"))
            .setNegativeButton(R.string.prescriptions_back_to_editing, null)
        if (live) dialog.setPositiveButton(R.string.rx_issue) { _, _ -> issue(visit, summaries) }
        dialog.show()
    }


    private fun issue(visit: PrescriptionVisit, items: List<ReviewedMedication>) {
        if (!live || busy) return
        val id = requireNotNull(visit.id)
        form.isVisible = false
        setBusy(true, R.string.rx_saving)
        lifecycleScope.launch {
            val result = SupabasePrescriptionRepository.issue(id, items.map { it.regimen })
            if (result.isSuccess) {
                setBusy(false)
                showIssued(result.getOrThrow(), R.string.rx_issue_success)
            } else {
                // A timeout may occur after commit. Reopen the persisted record if it exists.
                val existing = SupabasePrescriptionRepository.get(id).getOrNull()
                setBusy(false)
                if (existing != null) {
                    showIssued(existing, R.string.rx_existing_after_error)
                } else {
                    form.isVisible = true
                    val fallback = getString(R.string.rx_issue_error)
                    setDetailMessage(result.exceptionOrNull()?.userMessage(fallback) ?: fallback)
                }
            }
        }
    }

    private fun setBusy(value: Boolean, message: Int? = null) {
        busy = value
        findViewById<View>(R.id.prescriptionDetailProgress).isVisible = value
        findViewById<View>(R.id.prescriptionBackToVisits).isEnabled = !value
        setDetailMessage(message?.let(::getString))
    }

    private fun setDetailMessage(message: String?, retry: Boolean = false) {
        findViewById<TextView>(R.id.prescriptionDetailMessage).apply {
            text = message
            isVisible = message != null
        }
        findViewById<View>(R.id.prescriptionDetailRetry).isVisible = retry
    }

    private fun showIssued(document: IssuedPrescription, message: Int = R.string.rx_issued) {
        form.isVisible = false
        setDetailMessage(getString(message))
        findViewById<TextView>(R.id.prescriptionExample).apply {
            isVisible = true
            text = document.items.mapIndexed { index, row ->
                val frequency = PrescriptionFrequency.entries.find { it.name == row.optStr("frequency_code") }
                val duration = PrescriptionDuration.entries.find { it.name == row.optStr("duration_type") }
                val missing = getString(R.string.rx_legacy_missing)
                val dose = row.optStr("dose_value")?.let { "$it ${row.optStr("dose_unit").orEmpty()}" }
                    ?: row.optStr("dosage") ?: missing
                val frequencyText = if (frequency == PrescriptionFrequency.CUSTOM) row.optStr("custom_frequency")
                    else frequency?.let { getString(it.label) } ?: row.optStr("frequency")
                val durationText = row.optInt("duration_days")?.let { getString(R.string.rx_review_days, it) }
                    ?: duration?.let { getString(it.label) } ?: missing
                buildString {
                    append(getString(R.string.rx_review_regimen, index + 1, row.optStr("medicine_name") ?: missing,
                        dose, frequencyText ?: missing, durationText))
                    if (frequency == PrescriptionFrequency.PRN) append(getString(R.string.rx_review_prn,
                        row.optStr("prn_indication") ?: missing, row.optInt("prn_interval_minutes") ?: 0,
                        row.optStr("prn_max_daily_dose") ?: missing, row.optStr("dose_unit").orEmpty()))
                    row.optStr("prn_limit")?.let { append(getString(R.string.rx_review_prn_limit, it)) }
                    row.optStr("instructions")?.let { append(getString(R.string.prescriptions_review_instructions, it)) }
                }
            }.joinToString("\n\n").ifEmpty { getString(R.string.rx_no_saved_items) }
        }
        scrollToTop()
    }

    private fun hideKeyboard() {
        val focus = currentFocus ?: return
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(focus.windowToken, 0)
        focus.clearFocus()
    }

    private fun scrollToTop() {
        val scroll = findViewById<ScrollView>(R.id.root)
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun debugVisits(): List<PrescriptionVisit> {
        val doctor = getString(R.string.prescriptions_fictional_doctor)
        return listOf(
            PrescriptionVisit(null, getString(R.string.prescriptions_fictional_patient_one), doctor, LocalDate.of(2026, 11, 28), false),
            PrescriptionVisit(null, getString(R.string.prescriptions_fictional_patient_two), doctor, LocalDate.of(2026, 11, 29), true)
        )
    }

    private companion object {
        val dateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("en-MY"))
    }
}

private const val EXTRA_OPEN_APPOINTMENT = "rx_open_appointment"

/** The prescription screen, opened at [appointmentId] when that visit is completed. */
internal fun doctorPrescriptionIntent(context: android.content.Context, appointmentId: Int): android.content.Intent =
    android.content.Intent(context, DoctorPrescriptionsActivity::class.java).putExtra(EXTRA_OPEN_APPOINTMENT, appointmentId)

internal fun prescriptionDurationDays(input: String): Int? {
    val value = input.trim()
    return value.takeIf { it.all { digit -> digit in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it > 0 }
}
