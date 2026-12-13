package com.example.smartcare

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.SeenPatient
import com.example.smartcare.data.VisitRecord
import com.example.smartcare.data.VisitRecords
import com.example.smartcare.data.VisitRecordsRepository
import com.example.smartcare.ui.SmartField
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Real consultation history from the database (get_visit_records).
 * Doctor: the patients they have seen, then one patient's visits.
 * Patient: their own visits, or one visit opened from My records.
 * Each visit shows complaint, diagnosis, notes, the MC and the medicines.
 */
class VisitRecordsActivity : BaseActivity() {

    private val patientView get() = intent.getBooleanExtra(PATIENT_VIEW, false)
    private val patientId get() = intent.getIntExtra(PATIENT_ID, 0).takeIf { it > 0 }
    private val onlyAppointment get() = intent.getIntExtra(APPOINTMENT_ID, 0).takeIf { it > 0 }
    private val list by lazy { findViewById<LinearLayout>(R.id.demoList) }
    private val empty by lazy { findViewById<TextView>(R.id.demoEmpty) }
    private val notice by lazy { findViewById<TextView>(R.id.demoNotice) }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (patientView) setTheme(R.style.Theme_SmartCare_Patient)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_demo_consultation)
        val choosingPatient = !patientView && patientId == null
        setupHeader(
            when {
                onlyAppointment != null -> R.string.records_visit_title
                choosingPatient -> R.string.demo_patient_history
                else -> R.string.demo_history
            },
            if (choosingPatient) R.string.records_patients_sub else R.string.records_visits_sub
        )
        notice.setText(if (choosingPatient) R.string.records_patients_notice else R.string.records_visits_notice)
        load()
    }

    private fun load() {
        list.removeAllViews()
        showEmpty(R.string.records_loading)
        lifecycleScope.launch {
            VisitRecordsRepository.load(if (patientView) null else patientId)
                .onSuccess { records ->
                    when (records) {
                        is VisitRecords.Patients -> showPatients(records.patients)
                        is VisitRecords.Visits -> showVisits(records.patientName, records.visits)
                    }
                }
                .onFailure { showEmpty(R.string.records_load_failed) }
        }
    }

    private fun showPatients(patients: List<SeenPatient>) {
        val search = findViewById<SmartField>(R.id.demoSearch)
        search.isVisible = true
        fun render() {
            list.removeAllViews()
            val results = patients.filter { it.name.contains(search.text.trim(), ignoreCase = true) }
            empty.isVisible = false
            if (results.isEmpty()) showEmpty(if (patients.isEmpty()) R.string.records_no_patients else R.string.demo_no_patients)
            for (patient in results) {
                val card = layoutInflater.inflate(R.layout.item_demo_consultation_patient, list, false)
                card.findViewById<TextView>(R.id.demoPatientName).text = patient.name
                card.findViewById<TextView>(R.id.demoAppointmentTime).text = resources.getQuantityString(
                    R.plurals.records_visit_count, patient.visits, patient.visits,
                    patient.lastVisit?.format(dayFormat).orEmpty())
                card.findViewById<View>(R.id.demoQueueStatus).isVisible = false
                card.findViewById<TextView>(R.id.demoStart).apply {
                    setText(R.string.demo_patients_history)
                    setOnClickListener {
                        startActivity(Intent(context, VisitRecordsActivity::class.java).putExtra(PATIENT_ID, patient.patientId))
                    }
                }
                list.addView(card)
            }
        }
        search.editText.doAfterTextChanged { render() }
        render()
    }

    private fun showVisits(patientName: String?, all: List<VisitRecord>) {
        list.removeAllViews()
        empty.isVisible = false
        if (!patientView && patientName != null) notice.text = getString(R.string.records_patient_name, patientName)
        val visits = onlyAppointment?.let { id -> all.filter { it.appointmentId == id } } ?: all
        if (visits.isEmpty()) showEmpty(R.string.demo_no_records)
        for (visit in visits) list.addView(visitCard(visit))
    }

    private fun visitCard(visit: VisitRecord): View {
        val card = layoutInflater.inflate(R.layout.view_medical_document_card, list, false) as LinearLayout
        card.findViewById<TextView>(R.id.documentCardTitle).apply {
            isVisible = true
            text = visit.diagnosis.ifBlank { getString(R.string.records_visit_title) }
        }
        addRow(card, R.string.demo_visit_time, visit.start.format(timeFormat))
        addRow(card, R.string.medical_doctor, visit.doctorName)
        addRow(card, R.string.demo_chief_complaint, visit.complaint)
        addRow(card, R.string.demo_notes, visit.notes ?: getString(R.string.demo_no_notes))
        addRow(card, R.string.records_mc,
            if (visit.mcStart != null && visit.mcEnd != null)
                getString(R.string.records_mc_dates, visit.mcStart.format(dayFormat), visit.mcEnd.format(dayFormat))
            else getString(R.string.demo_no_mc))
        if (visit.medicines.isEmpty()) addRow(card, R.string.demo_rx, getString(R.string.records_no_medicines))
        visit.medicines.forEachIndexed { index, medicine ->
            val lines = listOfNotNull(
                listOfNotNull(medicine.name, medicine.dose).joinToString(" "),
                listOfNotNull(medicine.frequency,
                    medicine.days?.let { resources.getQuantityString(R.plurals.records_days, it, it) }).joinToString(" · ")
                    .takeIf { it.isNotBlank() },
                medicine.instructions,
            )
            addRow(card, getString(R.string.records_medicine_number, index + 1), lines.joinToString("\n"))
        }
        if (patientView && visit.mcStart != null) {
            val button = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.records_open_mc)
                setOnClickListener {
                    startActivity(MedicalDocumentActivity.intent(this@VisitRecordsActivity, false, false, visit.appointmentId))
                }
            }
            card.addView(button, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(16), dp(4), dp(16), dp(12)) })
        }
        return card
    }

    private fun addRow(card: LinearLayout, @StringRes label: Int, value: String) = addRow(card, getString(label), value)

    private fun addRow(card: LinearLayout, label: String, value: String) {
        val row = layoutInflater.inflate(R.layout.view_profile_row, card, false)
        row.findViewById<TextView>(R.id.rowLabel).text = label
        row.findViewById<TextView>(R.id.rowValue).text = value
        card.addView(row)
    }

    private fun showEmpty(@StringRes message: Int) {
        empty.setText(message)
        empty.isVisible = true
    }

    companion object {
        private const val PATIENT_VIEW = "records_patient_view"
        private const val PATIENT_ID = "records_patient_id"
        private const val APPOINTMENT_ID = "records_appointment_id"
        private val dayFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.forLanguageTag("en-MY"))
        private val timeFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm", Locale.forLanguageTag("en-MY"))

        /** Doctor: the patients they have seen. */
        fun forDoctor(context: Context): Intent = Intent(context, VisitRecordsActivity::class.java)

        /** Patient: all own visits, or only [appointmentId]. */
        fun forPatient(context: Context, appointmentId: Int? = null): Intent =
            Intent(context, VisitRecordsActivity::class.java).putExtra(PATIENT_VIEW, true).apply {
                if (appointmentId != null) putExtra(APPOINTMENT_ID, appointmentId)
            }
    }
}
