package com.example.smartcare

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.example.smartcare.ui.SmartField
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONObject

/** Local Workshop 2 fixtures, separate from clinical appointments and documents. */
class DemoConsultationActivity : BaseActivity() {
    private val list by lazy { findViewById<LinearLayout>(R.id.demoList) }
    private val samples by lazy { getSharedPreferences("fictional_consultations", MODE_PRIVATE) }
    private val format = DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm", Locale.forLanguageTag("en-MY"))
    private val patientView get() = intent.getBooleanExtra(PATIENT_VIEW, false)

    override fun onCreate(savedInstanceState: Bundle?) {
        if (patientView) setTheme(R.style.Theme_SmartCare_Patient)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_demo_consultation)
        val mode = intent.getStringExtra(MODE)
        val patient = patients.find { it.key == intent.getStringExtra(PATIENT) }
        setupHeader(
            when (mode) {
                FORM -> R.string.demo_consultation
                PATIENTS_HISTORY -> R.string.demo_patient_history
                HISTORY -> if (patientView) R.string.demo_history else R.string.demo_past
                DETAIL -> R.string.medical_details_title
                else -> R.string.feature_todays_patients
            },
            R.string.demo_fictional
        )
        if (mode == null || mode == PATIENTS_HISTORY) {
            showQueue()
            return
        }
        if (patient == null) {
            showEmpty(R.string.demo_no_records)
            return
        }
        val time = intent.getStringExtra(TIME)?.let(LocalDateTime::parse)
        when {
            mode == FORM && time != null && !patientView -> showForm(patient, time, savedInstanceState)
            mode == HISTORY -> showHistory(patient)
            mode == DETAIL -> {
                val record = history(patient).find { it.time == time }
                if (record == null) showEmpty(R.string.demo_no_records) else showDetail(patient, record)
            }
            else -> showEmpty(R.string.demo_no_records)
        }
    }

    private fun showQueue() {
        val search = findViewById<SmartField>(R.id.demoSearch)
        search.isVisible = true
        val today = LocalDate.now(malaysia)
        val browsingHistory = intent.getStringExtra(MODE) == PATIENTS_HISTORY
        fun render() {
            val results = patients.filter { it.name.contains(search.text.trim(), ignoreCase = true) }
            list.removeAllViews()
            findViewById<View>(R.id.demoEmpty).isVisible = results.isEmpty()
            if (results.isEmpty()) showEmpty(R.string.demo_no_patients)
            for (patient in results) {
                val time = today.atTime(patient.hour, patient.minute)
                val card = layoutInflater.inflate(R.layout.item_demo_consultation_patient, list, false)
                card.findViewById<TextView>(R.id.demoPatientName).text = patient.name
                card.findViewById<TextView>(R.id.demoAppointmentTime).text = time.format(format)
                val complete = isFinished(this, patient, today)
                card.findViewById<TextView>(R.id.demoQueueStatus).apply {
                    isVisible = !browsingHistory
                    setText(if (complete) R.string.demo_consultation_completed else R.string.demo_waiting_verified)
                }
                if (browsingHistory) card.findViewById<View>(R.id.demoAppointmentTime).isVisible = false
                card.findViewById<TextView>(R.id.demoStart).apply {
                    setText(when {
                        browsingHistory -> R.string.demo_patients_history
                        complete -> R.string.demo_open_record
                        else -> R.string.demo_start
                    })
                    setOnClickListener {
                        when {
                            browsingHistory -> open(HISTORY, patient)
                            complete -> open(DETAIL, patient, time)
                            else -> open(FORM, patient, time)
                        }
                    }
                }
                list.addView(card)
            }
        }
        search.editText.doAfterTextChanged { render() }
        render()
    }

    private var step = 0
    private val medicationRows by lazy { findViewById<LinearLayout>(R.id.demoMedications) }
    private val medicationRequired by lazy { findViewById<android.widget.CheckBox>(R.id.demoMedicationRequired) }
    private val mcRequired by lazy { findViewById<android.widget.CheckBox>(R.id.demoMcRequired) }
    private val leaveStart by lazy { LocalDate.now(malaysia) }
    private var leaveDays = 1

    private fun showForm(patient: Patient, time: LocalDateTime, state: Bundle?) {
        showContext(patient, time)
        findViewById<TextView>(R.id.demoCheckIn).isVisible = true
        findViewById<View>(R.id.demoWizard).isVisible = true
        val complaint = findViewById<SmartField>(R.id.demoComplaint)
        val diagnosis = findViewById<SmartField>(R.id.demoDiagnosis)
        val notes = findViewById<SmartField>(R.id.demoNotes)
        val key = "${patient.key}/$time"
        val existing = samples.getString(key, null)?.let(::JSONObject)
        existing?.let {
            complaint.text = it.optString("complaint")
            diagnosis.text = it.optString("diagnosis")
            notes.text = it.optString("notes")
        }
        state?.let {
            complaint.text = it.getString("complaint").orEmpty()
            diagnosis.text = it.getString("diagnosis").orEmpty()
            notes.text = it.getString("notes").orEmpty()
        }
        findViewById<View>(R.id.demoOpenHistory).setOnClickListener { open(HISTORY, patient) }
        val groups = listOf(R.id.demoForm, R.id.demoPrescriptionStep, R.id.demoMcStep, R.id.demoReviewStep)
        val back = findViewById<View>(R.id.demoStepBack)
        val next = findViewById<TextView>(R.id.demoStepNext)
        val medsBody = findViewById<View>(R.id.demoMedicationBody)
        val mcBody = findViewById<View>(R.id.demoMcBody)
        val count = findViewById<TextView>(R.id.demoMcCount)
        val dates = findViewById<TextView>(R.id.demoMcDates)
        medicationRows.isSaveFromParentEnabled = false
        val previousMedications = state?.getStringArrayList("medication_rows")
        val storedMedications = existing?.optJSONArray("medications")
        when {
            previousMedications != null -> previousMedications.forEach { addMedication(JSONObject(it)) }
            storedMedications != null && storedMedications.length() > 0 ->
                for (index in 0 until storedMedications.length()) addMedication(storedMedications.getJSONObject(index))
            else -> addMedication()
        }
        medicationRequired.isChecked = state?.getBoolean("medication_required") ?: ((storedMedications?.length() ?: 0) > 0)
        leaveDays = state?.getInt("leave_days") ?: existing?.optInt("leaveDays", 1)?.coerceAtLeast(1) ?: 1
        mcRequired.isChecked = state?.getBoolean("mc_required") ?: ((existing?.optInt("leaveDays") ?: 0) > 0)
        medsBody.isVisible = medicationRequired.isChecked
        mcBody.isVisible = mcRequired.isChecked
        medicationRequired.setOnCheckedChangeListener { _, checked -> medsBody.isVisible = checked }
        mcRequired.setOnCheckedChangeListener { _, checked -> mcBody.isVisible = checked }
        findViewById<View>(R.id.demoAddMedication).setOnClickListener { addMedication() }
        fun leaveSummary(): String {
            val leave = requireNotNull(calculateMedicalLeave(leaveStart, leaveDays.toString()))
            return getString(R.string.demo_leave_dates, leaveStart.format(dayFormat), leave.end.format(dayFormat))
        }
        fun renderDays() {
            count.text = resources.getQuantityString(R.plurals.demo_days, leaveDays, leaveDays)
            dates.text = leaveSummary()
            findViewById<View>(R.id.demoMcMinus).isEnabled = leaveDays > 1
        }
        findViewById<View>(R.id.demoMcMinus).setOnClickListener {
            if (leaveDays > 1) leaveDays--
            renderDays()
        }
        findViewById<View>(R.id.demoMcPlus).setOnClickListener { leaveDays++; renderDays() }
        renderDays()
        fun validDiagnosis(): Boolean = required(complaint) and required(diagnosis)
        fun validMedication(): Boolean {
            if (!medicationRequired.isChecked) return true
            if (medicationRows.childCount == 0) addMedication()
            return (0 until medicationRows.childCount).map { index ->
                val row = medicationRows.getChildAt(index)
                medicationFields.take(3).map { required(row.findViewById(it)) }.all { it }
            }.all { it }
        }
        fun render(target: Int) {
            if (target != step) {
                currentFocus?.let { focus ->
                    getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                        ?.hideSoftInputFromWindow(focus.windowToken, 0)
                    focus.clearFocus()
                }
            }
            step = target
            groups.forEachIndexed { index, id -> findViewById<View>(id).isVisible = index == step }
            back.isVisible = step > 0
            next.setText(listOf(R.string.demo_next_rx, R.string.demo_next_mc, R.string.demo_next_review, R.string.demo_finish)[step])
            renderStepper()
            if (step == 3) {
                val medication = if (medicationRequired.isChecked) medicationValues().joinToString("\n") {
                    listOf("medicine", "dose", "frequency", "duration").map(it::optString)
                        .filter(String::isNotBlank).joinToString(" · ")
                } else getString(R.string.demo_not_required)
                findViewById<TextView>(R.id.demoReviewDiagnosis).text = getString(
                    R.string.demo_review_diagnosis, complaint.text.trim(), diagnosis.text.trim(),
                    notes.text.trim().ifEmpty { getString(R.string.demo_no_notes) }
                )
                findViewById<TextView>(R.id.demoReviewRx).text = medication
                findViewById<TextView>(R.id.demoReviewMc).text =
                    if (mcRequired.isChecked) count.text.toString() + "\n" + leaveSummary()
                    else getString(R.string.demo_not_required)
            }
            val scroll = findViewById<View>(R.id.root)
            scroll.post { scroll.scrollTo(0, 0) }
        }
        back.setOnClickListener { render(step - 1) }
        listOf(R.id.demoEditDiagnosis, R.id.demoEditRx, R.id.demoEditMc).forEachIndexed { index, id ->
            findViewById<View>(id).setOnClickListener { render(index) }
        }
        next.setOnClickListener {
            when (step) {
                0 -> if (validDiagnosis()) render(1)
                1 -> if (validMedication()) render(2)
                2 -> render(3)
                else -> {
                    if (!validDiagnosis()) { render(0); return@setOnClickListener }
                    if (!validMedication()) { render(1); return@setOnClickListener }
                    val record = JSONObject().put("complaint", complaint.text.trim())
                        .put("diagnosis", diagnosis.text.trim()).put("notes", notes.text.trim())
                        .put("medications", org.json.JSONArray(if (medicationRequired.isChecked) medicationValues() else emptyList<JSONObject>()))
                        .put("leaveDays", if (mcRequired.isChecked) leaveDays else 0)
                        .put("issuedDate", if (mcRequired.isChecked) leaveStart.toString() else "")
                    samples.edit().putString(key, record.toString()).apply()
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.demo_finished)
                        .setMessage(R.string.demo_reception)
                        .setCancelable(false)
                        .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
                        .show()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (step == 0) finish() else render(step - 1)
            }
        })
        render(state?.getInt("step") ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (findViewById<View>(R.id.demoWizard).isVisible) {
            outState.putString("complaint", findViewById<SmartField>(R.id.demoComplaint).text)
            outState.putString("diagnosis", findViewById<SmartField>(R.id.demoDiagnosis).text)
            outState.putString("notes", findViewById<SmartField>(R.id.demoNotes).text)
            outState.putInt("step", step)
            outState.putBoolean("medication_required", medicationRequired.isChecked)
            outState.putBoolean("mc_required", mcRequired.isChecked)
            outState.putInt("leave_days", leaveDays)
            outState.putStringArrayList("medication_rows", ArrayList(medicationValues().map { it.toString() }))
        }
        super.onSaveInstanceState(outState)
    }

    private fun required(field: SmartField): Boolean {
        val valid = field.text.isNotBlank()
        field.error = if (valid) null else getString(R.string.demo_required)
        return valid
    }

    private fun addMedication(saved: JSONObject? = null) {
        val row = layoutInflater.inflate(R.layout.item_medication_editor, medicationRows, false)
        row.findViewById<View>(R.id.documentQuickSelect).isVisible = false
        row.findViewById<TextView>(R.id.documentMedicationHeading).setText(R.string.demo_medication)
        row.findViewById<SmartField>(R.id.documentFrequency).helperText = getString(R.string.demo_frequency_help)
        row.findViewById<SmartField>(R.id.documentDuration).helperText = getString(R.string.demo_optional)
        row.findViewById<View>(R.id.documentInstructions).isVisible = false
        medicationFields.zip(medicationKeys).forEach { (id, key) ->
            row.findViewById<SmartField>(id).text = saved?.optString(key).orEmpty()
        }
        row.findViewById<View>(R.id.documentRemoveMedication).setOnClickListener { medicationRows.removeView(row) }
        medicationRows.addView(row)
    }

    private fun medicationValues(): List<JSONObject> = (0 until medicationRows.childCount).map { index ->
        val row = medicationRows.getChildAt(index)
        JSONObject().apply {
            medicationFields.zip(medicationKeys).forEach { (id, key) ->
                put(key, row.findViewById<SmartField>(id).text.trim())
            }
        }
    }

    private fun renderStepper() {
        val track = findViewById<LinearLayout>(R.id.demoStepper)
        track.removeAllViews()
        val labels = listOf(R.string.demo_diagnosis, R.string.demo_rx, R.string.demo_mc, R.string.demo_review)
        val navy = androidx.core.content.ContextCompat.getColor(this, R.color.ink)
        val upcoming = android.graphics.Color.rgb(224, 236, 249)
        labels.forEachIndexed { index, label ->
            if (index > 0) track.addView(View(this).apply {
                setBackgroundColor(if (index <= step) navy else upcoming)
            }, LinearLayout.LayoutParams(0, dp(2), 1f).apply { bottomMargin = dp(18) })
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
            }
            column.addView(TextView(this).apply {
                text = if (index < step) "✓" else (index + 1).toString()
                gravity = android.view.Gravity.CENTER
                setTextColor(if (index <= step) android.graphics.Color.WHITE else navy)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (index <= step) navy else upcoming)
                }
            }, LinearLayout.LayoutParams(dp(32), dp(32)))
            column.addView(TextView(this).apply {
                setText(label)
                gravity = android.view.Gravity.CENTER
                textSize = 10f
                setTextColor(navy)
            })
            track.addView(column, LinearLayout.LayoutParams(dp(66), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun showHistory(patient: Patient) {
        val records = history(patient).sortedByDescending { it.time }
        if (records.isEmpty()) showEmpty(R.string.demo_no_records)
        for (record in records) {
            val tile = layoutInflater.inflate(R.layout.item_demo_consultation_history, list, false)
            (tile.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
            tile.findViewById<TextView>(R.id.demoHistoryTitle).text = record.diagnosis
            tile.findViewById<TextView>(R.id.demoHistoryDate).text = record.time.format(format)
            tile.findViewById<TextView>(R.id.demoHistoryDoctor).setText(R.string.demo_doctor_name)
            tile.setOnClickListener { open(DETAIL, patient, record.time) }
            list.addView(tile)
        }
    }

    private fun showDetail(patient: Patient, record: Record) {
        showContext(patient, record.time)
        findViewById<View>(R.id.demoDetail).isVisible = true
        row(R.id.demoDetailComplaint, R.string.demo_chief_complaint, record.complaint)
        row(R.id.demoDetailDiagnosis, R.string.demo_diagnosis, record.diagnosis)
        row(R.id.demoDetailNotes, R.string.demo_notes, record.notes.ifBlank { getString(R.string.demo_no_notes) })
    }

    private fun showContext(patient: Patient, time: LocalDateTime) {
        findViewById<View>(R.id.demoContext).isVisible = true
        row(R.id.demoContextPatient, R.string.demo_patient, patient.name)
        row(R.id.demoContextDoctor, R.string.medical_doctor, getString(R.string.demo_doctor_name))
        row(R.id.demoContextTime, R.string.demo_visit_time, time.format(format))
    }

    private fun row(id: Int, label: Int, value: String) {
        findViewById<View>(id).apply {
            findViewById<TextView>(R.id.rowLabel).setText(label)
            findViewById<TextView>(R.id.rowValue).text = value
        }
    }

    private fun showEmpty(message: Int) {
        findViewById<TextView>(R.id.demoEmpty).apply { setText(message); isVisible = true }
    }

    private fun history(patient: Patient): List<Record> {
        val examples = if (patient.key == SAMPLE_A) listOf(
            Record(LocalDateTime.of(2026, 11, 18, 9, 30), "Sore throat", "Fictional upper respiratory infection", "Sample follow-up notes."),
            Record(LocalDateTime.of(2026, 10, 7, 14, 15), "Headache", "Fictional tension headache", "")
        ) else emptyList()
        if (patientView) return examples
        val prefix = "${patient.key}/"
        return examples + samples.all.mapNotNull { (key, value) ->
            if (key.startsWith(prefix) && value is String) decode(value, LocalDateTime.parse(key.removePrefix(prefix)))
            else null
        }
    }

    private fun decode(value: String, time: LocalDateTime): Record {
        val json = JSONObject(value)
        return Record(time, json.getString("complaint"), json.getString("diagnosis"), json.getString("notes"))
    }

    private fun open(mode: String, patient: Patient, time: LocalDateTime? = null) {
        startActivity(Intent(this, DemoConsultationActivity::class.java)
            .putExtra(MODE, mode).putExtra(PATIENT, patient.key)
            .putExtra(TIME, time?.toString()).putExtra(PATIENT_VIEW, patientView))
    }

    internal data class Patient(val key: String, val name: String, val hour: Int, val minute: Int)
    private data class Record(val time: LocalDateTime, val complaint: String, val diagnosis: String, val notes: String)

    companion object {
        private const val MODE = "demo_mode"
        private const val PATIENT = "demo_patient"
        private const val TIME = "demo_time"
        private const val PATIENT_VIEW = "demo_patient_view"
        private const val SAMPLE_A = "sample_a"
        private const val FORM = "form"
        private const val HISTORY = "history"
        private const val DETAIL = "detail"

        internal val malaysia: ZoneId = ZoneId.of("Asia/Kuala_Lumpur")
        private val dayFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("en-MY"))
        private val medicationFields = listOf(
            R.id.documentMedicineName, R.id.documentDosage, R.id.documentFrequency, R.id.documentDuration
        )
        private val medicationKeys = listOf("medicine", "dose", "frequency", "duration")
        private const val PATIENTS_HISTORY = "patients_history"
        internal val upcoming = listOf(Patient("scheduled_a", "Fictional Patient C", 14, 0),
            Patient("scheduled_b", "Fictional Patient D", 15, 30))

        internal fun isFinished(context: Context, patient: Patient, day: LocalDate): Boolean {
            val time = day.atTime(patient.hour, patient.minute)
            return context.getSharedPreferences("fictional_consultations", Context.MODE_PRIVATE).contains("${patient.key}/$time")
        }

        internal fun consultation(context: Context, patient: Patient, time: LocalDateTime): Intent =
            Intent(context, DemoConsultationActivity::class.java)
                .putExtra(MODE, FORM).putExtra(PATIENT, patient.key).putExtra(TIME, time.toString())

        internal fun doctorHistory(context: Context): Intent =
            Intent(context, DemoConsultationActivity::class.java).putExtra(MODE, PATIENTS_HISTORY)

        internal val patients = listOf(
            Patient(SAMPLE_A, "Fictional Patient A", 9, 30),
            Patient("sample_b", "Fictional Patient B", 10, 15)
        )

        internal fun patientHistory(context: Context): Intent = Intent(context, DemoConsultationActivity::class.java)
            .putExtra(MODE, HISTORY).putExtra(PATIENT, SAMPLE_A).putExtra(PATIENT_VIEW, true)
    }
}
