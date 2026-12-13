package com.example.smartcare

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.ConsultationRepository
import com.example.smartcare.data.DoctorQueueRepository
import com.example.smartcare.data.QueueVisit
import com.example.smartcare.data.userMessage
import kotlinx.coroutines.launch
import com.example.smartcare.ui.SmartDropdown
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
    /** Real appointment id, or 0 for the fictional Workshop 2 patients. */
    private val appointmentId get() = intent.getIntExtra(APPOINTMENT_ID, 0)
    private val isReal get() = appointmentId > 0

    override fun onCreate(savedInstanceState: Bundle?) {
        if (patientView) setTheme(R.style.Theme_SmartCare_Patient)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_demo_consultation)
        val mode = intent.getStringExtra(MODE)
        val time0 = intent.getStringExtra(TIME)?.let(LocalDateTime::parse)
        val patient = if (isReal && time0 != null)
            Patient("appointment_$appointmentId", intent.getStringExtra(REAL_NAME).orEmpty(), time0.hour, time0.minute)
        else patients.find { it.key == intent.getStringExtra(PATIENT) }
        val realQueue = mode == null
        setupHeader(
            when (mode) {
                FORM -> R.string.demo_consultation
                PATIENTS_HISTORY -> R.string.demo_patient_history
                HISTORY -> if (patientView) R.string.demo_history else R.string.demo_past
                DETAIL -> R.string.medical_details_title
                else -> R.string.feature_todays_patients
            },
            if (isReal || realQueue) R.string.queue_subtitle else R.string.demo_fictional
        )
        if (isReal || realQueue) findViewById<TextView>(R.id.demoNotice).setText(R.string.queue_notice)
        if (realQueue) {
            showRealQueue()
            return
        }
        if (mode == PATIENTS_HISTORY) {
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

    /** Today's real patients for the logged-in doctor (Today's patients tile and View All). */
    private fun showRealQueue() {
        val search = findViewById<SmartField>(R.id.demoSearch)
        search.isVisible = true
        val today = LocalDate.now(malaysia)
        var visits: List<QueueVisit> = emptyList()
        fun render() {
            list.removeAllViews()
            findViewById<View>(R.id.demoEmpty).isVisible = false
            val results = visits.filter { it.start.toLocalDate() == today && it.patientName.contains(search.text.trim(), ignoreCase = true) }
                .sortedWith(compareBy({ it.done }, { !it.checkedIn }, { it.start }))
            if (results.isEmpty()) showEmpty(R.string.queue_none_today)
            val doctor = intent.getStringExtra(DOCTOR_NAME).orEmpty()
            for (visit in results) {
                val card = layoutInflater.inflate(R.layout.item_demo_consultation_patient, list, false)
                bindQueueCard(this, card, visit, next = false, doctorName = doctor)
                list.addView(card)
            }
        }
        search.editText.doAfterTextChanged { render() }
        showEmpty(R.string.queue_loading)
        lifecycleScope.launch {
            DoctorQueueRepository.schedule(days = 0)
                .onSuccess { visits = it; render() }
                .onFailure { showEmpty(R.string.queue_load_failed) }
        }
    }

    override fun onRestart() {
        super.onRestart()
        // Back from a finished consultation: show the new status.
        if (intent.getStringExtra(MODE) == null) recreate()
    }

    private val medicationRows by lazy { findViewById<LinearLayout>(R.id.demoMedications) }
    private val complaintField by lazy { findViewById<SmartDropdown>(R.id.demoComplaint) }
    private val complaintOther by lazy { findViewById<SmartField>(R.id.demoComplaintOther) }
    private val diagnosisField by lazy { findViewById<SmartDropdown>(R.id.demoDiagnosis) }
    private val diagnosisOther by lazy { findViewById<SmartField>(R.id.demoDiagnosisOther) }
    private val mcField by lazy { findViewById<SmartDropdown>(R.id.demoMcOption) }
    private val mcOtherDays by lazy { findViewById<SmartField>(R.id.demoMcOtherDays) }
    private val complaintOptions by lazy { resources.getStringArray(R.array.consultation_complaints).toList() }
    private val complaintCodes by lazy { resources.getStringArray(R.array.consultation_complaint_codes).toList() }
    private val diagnosisOptions by lazy { resources.getStringArray(R.array.consultation_diagnoses).toList() }
    private val diagnosisCodes by lazy { resources.getStringArray(R.array.consultation_diagnosis_codes).toList() }
    private val leaveStart by lazy { LocalDate.now(malaysia) }

    private fun showForm(patient: Patient, time: LocalDateTime, state: Bundle?) {
        showContext(patient, time)
        findViewById<TextView>(R.id.demoCheckIn).isVisible = true
        findViewById<View>(R.id.demoForm).isVisible = true
        val notes = findViewById<SmartField>(R.id.demoNotes)
        val dates = findViewById<TextView>(R.id.demoMcDates)
        val key = "${patient.key}/$time"
        val existing = if (isReal) null else samples.getString(key, null)?.let(::JSONObject)
        if (isReal) {
            // Past records and prescriptions are not saved by this form for real visits yet.
            for (id in listOf(R.id.demoOpenHistory, R.id.demoRxTitle, R.id.demoRxHelp, R.id.demoMedications, R.id.demoAddMedication)) {
                findViewById<View>(id).isVisible = false
            }
        }

        complaintField.setOptions(complaintOptions)
        diagnosisField.setOptions(diagnosisOptions)
        mcField.setOptions(resources.getStringArray(R.array.consultation_mc_options).toList())

        // Others shows its text box; any other choice hides and clears it.
        fun bindOthers(dropdown: SmartDropdown, other: SmartField, options: List<String>, focus: Boolean) {
            val isOthers = dropdown.selected == options.last()
            if (!isOthers) { other.text = ""; other.error = null }
            other.isVisible = isOthers
            if (isOthers && focus) other.editText.requestFocus()
        }
        fun renderMc(focus: Boolean) {
            val isOther = mcField.selectedIndex == MC_OTHER_INDEX
            // Clear only when needed: setting text fires the watcher below, which calls this again.
            if (!isOther) {
                if (mcOtherDays.text.isNotEmpty()) mcOtherDays.text = ""
                mcOtherDays.error = null
            }
            mcOtherDays.isVisible = isOther
            if (isOther && focus) mcOtherDays.editText.requestFocus()
            val days = (parseMcDays(mcField.selectedIndex, mcOtherDays.text) as? McDays.Valid)?.days
            dates.text = when {
                days == null -> ""
                days == 0 -> getString(R.string.demo_no_mc)
                else -> {
                    val leave = requireNotNull(calculateMedicalLeave(leaveStart, days.toString()))
                    getString(R.string.demo_leave_dates, leaveStart.format(dayFormat), leave.end.format(dayFormat))
                }
            }
        }

        // Restore: rotation state first, then the saved record, else an empty form.
        if (state != null) {
            complaintField.selected = state.getString("complaint_option")
            complaintOther.text = state.getString("complaint_other").orEmpty()
            diagnosisField.selected = state.getString("diagnosis_option")
            diagnosisOther.text = state.getString("diagnosis_other").orEmpty()
            notes.text = state.getString("notes").orEmpty()
            mcField.selectedIndex = state.getInt("mc_option", 0)
            mcOtherDays.text = state.getString("mc_other").orEmpty()
        } else {
            val (complaint, complaintText) = resolveOption(existing?.optString("complaint"), complaintOptions)
            complaintField.selected = complaint
            complaintOther.text = complaintText
            val (diagnosis, diagnosisText) = resolveOption(existing?.optString("diagnosis"), diagnosisOptions)
            diagnosisField.selected = diagnosis
            diagnosisOther.text = diagnosisText
            notes.text = existing?.optString("notes").orEmpty()
            val (mcIndex, mcDays) = resolveMcOption(existing?.optInt("leaveDays", 0) ?: 0)
            mcField.selectedIndex = mcIndex
            mcOtherDays.text = mcDays?.toString().orEmpty()
        }
        bindOthers(complaintField, complaintOther, complaintOptions, focus = false)
        bindOthers(diagnosisField, diagnosisOther, diagnosisOptions, focus = false)
        renderMc(focus = false)
        complaintField.setOnSelectionChangedListener { bindOthers(complaintField, complaintOther, complaintOptions, focus = true) }
        diagnosisField.setOnSelectionChangedListener { bindOthers(diagnosisField, diagnosisOther, diagnosisOptions, focus = true) }
        mcField.setOnSelectionChangedListener { renderMc(focus = true) }
        mcOtherDays.editText.doAfterTextChanged { renderMc(focus = false) }

        medicationRows.isSaveFromParentEnabled = false
        val previousMedications = state?.getStringArrayList("medication_rows")
        val storedMedications = existing?.optJSONArray("medications")
        when {
            previousMedications != null -> previousMedications.forEach { addMedication(JSONObject(it)) }
            storedMedications != null && storedMedications.length() > 0 ->
                for (index in 0 until storedMedications.length()) addMedication(storedMedications.getJSONObject(index))
        }
        if (medicationRows.childCount == 0) addMedication()
        findViewById<View>(R.id.demoAddMedication).setOnClickListener { addMedication() }
        findViewById<View>(R.id.demoOpenHistory).setOnClickListener { open(HISTORY, patient) }

        findViewById<View>(R.id.demoFinish).setOnClickListener {
            hideKeyboard()
            val invalid = mutableListOf<View>()
            fun requireChoice(dropdown: SmartDropdown, other: SmartField, options: List<String>): String? {
                if (dropdown.selected == null) {
                    dropdown.error = getString(R.string.demo_required); invalid += dropdown; return null
                }
                return chosenText(dropdown.selected, other.text, options) ?: run {
                    other.error = getString(R.string.demo_required); invalid += other; null
                }
            }
            val complaint = requireChoice(complaintField, complaintOther, complaintOptions)
            val diagnosis = requireChoice(diagnosisField, diagnosisOther, diagnosisOptions)
            invalid += invalidMedicationFields()
            val leaveDays = when (val mc = parseMcDays(mcField.selectedIndex, mcOtherDays.text)) {
                is McDays.Valid -> mc.days
                McDays.Missing -> { mcOtherDays.error = getString(R.string.demo_required); invalid += mcOtherDays; null }
                McDays.Invalid -> { mcOtherDays.error = getString(R.string.demo_mc_days_invalid); invalid += mcOtherDays; null }
                McDays.TooLong -> { mcOtherDays.error = getString(R.string.demo_mc_too_long); invalid += mcOtherDays; null }
            }
            if (invalid.isNotEmpty() || complaint == null || diagnosis == null || leaveDays == null) {
                invalid.firstOrNull()?.let(::scrollTo)
                return@setOnClickListener
            }
            val record = JSONObject().put("complaint", complaint)
                .put("complaintCategory", categoryCode(complaintField.selected, complaintOptions, complaintCodes))
                .put("diagnosis", diagnosis)
                .put("diagnosisCategory", categoryCode(diagnosisField.selected, diagnosisOptions, diagnosisCodes))
                .put("notes", notes.text.trim())
                .put("medications", org.json.JSONArray(medicationValues().filter(::hasAnyValue)))
                .put("leaveDays", leaveDays)
                .put("issuedDate", if (leaveDays > 0) leaveStart.toString() else "")
            fun finished() {
                if (!isReal) samples.edit().putString(key, record.toString()).apply()
                val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.demo_finished)
                    .setCancelable(false)
                if (isReal) {
                    // Real visit: medicines are written on the prescription screen, opened at this visit.
                    dialog.setMessage(R.string.queue_saved_rx)
                        .setPositiveButton(R.string.queue_write_rx) { _, _ ->
                            startActivity(doctorPrescriptionIntent(this, appointmentId)); finish()
                        }
                        .setNegativeButton(android.R.string.ok) { _, _ -> finish() }
                } else {
                    dialog.setMessage(R.string.demo_reception)
                        .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
                }
                dialog.show()
            }
            // Fictional patients stay on this device. A real appointment (when one is opened
            // with APPOINTMENT_ID) is also saved to the database for the clinic reports.
            if (!isReal) { finished(); return@setOnClickListener }
            it.isEnabled = false
            lifecycleScope.launch {
                // Save the record, then mark the visit completed. If the record was saved on an
                // earlier try, only the completion is left to do.
                val saved = ConsultationRepository.save(
                    appointmentId, complaint, record.optString("complaintCategory"), diagnosis,
                    record.optString("diagnosisCategory"), notes.text.trim(), leaveDays
                )
                val alreadySaved = saved.exceptionOrNull()?.userMessage()?.contains("already recorded", ignoreCase = true) == true
                if (saved.isFailure && !alreadySaved) {
                    it.isEnabled = true
                    toast(saved.exceptionOrNull()!!.userMessage())
                    return@launch
                }
                DoctorQueueRepository.complete(appointmentId)
                    .onSuccess { finished() }
                    .onFailure { error -> it.isEnabled = true; toast(getString(R.string.queue_complete_failed, error.userMessage())) }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (findViewById<View>(R.id.demoForm).isVisible) {
            outState.putString("complaint_option", complaintField.selected)
            outState.putString("complaint_other", complaintOther.text)
            outState.putString("diagnosis_option", diagnosisField.selected)
            outState.putString("diagnosis_other", diagnosisOther.text)
            outState.putString("notes", findViewById<SmartField>(R.id.demoNotes).text)
            outState.putInt("mc_option", mcField.selectedIndex.coerceAtLeast(0))
            outState.putString("mc_other", mcOtherDays.text)
            outState.putStringArrayList("medication_rows", ArrayList(medicationValues().map { it.toString() }))
        }
        super.onSaveInstanceState(outState)
    }

    /** Fully empty rows mean "no medication". A row with anything typed needs medicine, dose and frequency. */
    private fun invalidMedicationFields(): List<View> = (0 until medicationRows.childCount).flatMap { index ->
        val row = medicationRows.getChildAt(index)
        val fields = medicationFields.map { row.findViewById<SmartField>(it) }
        if (fields.all { it.text.isBlank() }) {
            fields.forEach { it.error = null }
            emptyList()
        } else fields.take(3).filterNot(::required)
    }

    private fun hasAnyValue(row: JSONObject): Boolean = medicationKeys.any { row.optString(it).isNotBlank() }

    private fun required(field: SmartField): Boolean {
        val valid = field.text.isNotBlank()
        field.error = if (valid) null else getString(R.string.demo_required)
        return valid
    }

    private fun scrollTo(target: View) {
        val scroll = findViewById<android.widget.ScrollView>(R.id.root)
        scroll.post {
            val rect = android.graphics.Rect()
            target.getDrawingRect(rect)
            scroll.offsetDescendantRectToMyCoords(target, rect)
            scroll.smoothScrollTo(0, (rect.top - dp(24)).coerceAtLeast(0))
            if (target is SmartField) target.editText.requestFocus()
        }
    }

    private fun hideKeyboard() {
        currentFocus?.let { focus ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(focus.windowToken, 0)
            focus.clearFocus()
        }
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
        row(R.id.demoContextDoctor, R.string.medical_doctor,
            if (isReal) intent.getStringExtra(DOCTOR_NAME)?.takeIf { it.isNotBlank() } ?: getString(R.string.queue_you)
            else getString(R.string.demo_doctor_name))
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
        /** Real appointment id (Int). Absent for the fictional Workshop 2 patients. */
        internal const val APPOINTMENT_ID = "appointment_id"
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

        private const val REAL_NAME = "real_patient_name"
        private const val DOCTOR_NAME = "real_doctor_name"

        /** The consultation form for a real appointment. */
        internal fun realConsultation(context: Context, visit: QueueVisit, doctorName: String): Intent =
            Intent(context, DemoConsultationActivity::class.java)
                .putExtra(MODE, FORM).putExtra(APPOINTMENT_ID, visit.appointmentId)
                .putExtra(REAL_NAME, visit.patientName).putExtra(DOCTOR_NAME, doctorName)
                .putExtra(TIME, visit.start.toString())

        /** Today's patients list for the doctor, from the database. */
        internal fun realQueue(context: Context, doctorName: String): Intent =
            Intent(context, DemoConsultationActivity::class.java).putExtra(DOCTOR_NAME, doctorName)

        /** Fills a queue card: name, time, status, and Start Consultation once checked in. */
        internal fun bindQueueCard(context: Context, card: View, visit: QueueVisit, next: Boolean, doctorName: String) {
            card.findViewById<TextView>(R.id.demoPatientName).text = visit.patientName
            card.findViewById<TextView>(R.id.demoAppointmentTime).text =
                visit.start.format(DateTimeFormatter.ofPattern("HH:mm", Locale.forLanguageTag("en-MY")))
            card.findViewById<TextView>(R.id.demoQueueStatus).setText(when {
                visit.done -> R.string.queue_status_done
                visit.checkedIn && next -> R.string.queue_status_next
                visit.checkedIn -> R.string.queue_status_checked_in
                else -> R.string.queue_status_not_checked_in
            })
            card.findViewById<TextView>(R.id.demoStart).apply {
                isEnabled = visit.waiting
                setText(when {
                    visit.done -> R.string.queue_button_done
                    visit.checkedIn -> R.string.demo_start
                    else -> R.string.queue_button_wait
                })
                setOnClickListener { context.startActivity(realConsultation(context, visit, doctorName)) }
            }
        }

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
