package com.example.smartcare

import android.content.Context
import android.net.Uri
import android.widget.ImageView
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

import java.util.UUID
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.IssuedMedicalCertificate
import com.example.smartcare.data.MedicalCertificateContext
import com.example.smartcare.data.SupabaseMedicalCertificateRepository
import com.example.smartcare.ui.SmartField
import kotlinx.coroutines.launch
import java.time.LocalDate


/** Database-backed academic MCs and standalone document previews. */
open class MedicalDocumentActivity : BaseActivity() {
    protected open val doctor = false
    private val prescription by lazy { intent.getBooleanExtra(EXTRA_PRESCRIPTION, false) }
    private val editor by lazy { findViewById<View>(R.id.documentEditor) }
    private val results by lazy { findViewById<LinearLayout>(R.id.documentResults) }
    private val medicationItems by lazy { findViewById<LinearLayout>(R.id.documentMedicationItems) }

    private val appointmentId by lazy {
        intent.getIntExtra(DoctorMedicalRecordsActivity.EXTRA_APPOINTMENT_ID, 0)
    }
    private val liveCertificate by lazy {
        !prescription && SupabaseMedicalCertificateRepository.enabled
    }
    private val reference = "DEMO-${UUID.randomUUID()}"
    private var pendingExport: SampleMedicalCertificate? = null
    private val exportPdf = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val certificate = pendingExport
        pendingExport = null
        if (uri != null && certificate != null) writePdf(uri, certificate)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_medical_document)
        setupHeader(
            if (prescription) R.string.document_prescription else R.string.document_certificate,
            if (liveCertificate) R.string.document_academic_mc_notice else R.string.medical_records_sample
        )
        findViewById<View>(R.id.documentRetry).setOnClickListener { load() }
        findViewById<View>(R.id.documentEditor).isSaveFromParentEnabled = false
        load()
    }

    private fun load() {
        val progress = findViewById<View>(R.id.progress)
        val error = findViewById<View>(R.id.documentError)
        progress.isVisible = true
        error.isVisible = false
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
            if (account.role != (if (doctor) "DOCTOR" else "PATIENT")) {
                finish()
                return@launch
            }
            if (liveCertificate) {
                if (appointmentId > 0) {
                    loadLiveCertificate()
                } else {
                    progress.isVisible = false
                    showAppointmentMessage(R.string.document_mc_appointment_required)
                }
                return@launch
            }
            progress.isVisible = false
            val key = DoctorMedicalRecordsActivity.EXTRA_APPOINTMENT_ID
            if (intent.hasExtra(key)) {
                if (!doctor) {
                    finish()
                    return@launch
                }
                val appointment = MedicalAppointmentSamples.find(intent.getIntExtra(key, 0))
                val entry = if (prescription) MedicalEntryType.PRESCRIPTION else MedicalEntryType.CERTIFICATE
                val block = appointmentBlock(appointment, MedicalAppointmentSamples.doctorFor(account.userId), entry)
                if (block != null || appointment == null) {
                    findViewById<TextView>(R.id.documentAppointmentMessage).apply {
                        setText((block ?: MedicalAppointmentBlock.MISSING).messageId())
                        isVisible = true
                    }
                    return@launch
                }
                setupEditor(sampleContext(appointment.patientName, appointment.assignedDoctorName))
            } else if (doctor) {
                setupEditor()
            } else {
                setupPatientView()
            }
        }
    }

    private suspend fun loadLiveCertificate() {
        val result = SupabaseMedicalCertificateRepository.get(appointmentId)
        findViewById<View>(R.id.progress).isVisible = false
        if (result.isFailure) {
            showLiveError()
            return
        }
        val certificate = result.getOrNull()
        if (certificate != null) {
            showIssuedCertificate(certificate)
        } else if (doctor) {
            val context = SupabaseMedicalCertificateRepository.context(appointmentId)
            if (context.isFailure) {
                showLiveError()
            } else if (context.getOrNull() == null) {
                showAppointmentMessage(R.string.document_mc_ineligible)
            } else {
                setupEditor(requireNotNull(context.getOrNull()))
            }
        } else {
            findViewById<TextView>(R.id.documentEmpty).apply {
                setText(R.string.document_no_certificates)
                isVisible = true
            }
        }
    }

    private fun showIssuedCertificate(mc: IssuedMedicalCertificate) {
        val days = (mc.endDate.toEpochDay() - mc.startDate.toEpochDay() + 1).toInt()
        val demonstration = SampleMedicalCertificate(
            "MC-${mc.id}", mc.patientName, mc.doctorName, mc.issueDate, mc.startDate, days,
        )
        render(listOf(certificateRows(demonstration)))
        results.isVisible = true
        showPdfActions(demonstration)
    }

    private fun showLiveError() {
        findViewById<TextView>(R.id.documentErrorMessage).setText(R.string.document_mc_load_failed)
        findViewById<View>(R.id.documentError).isVisible = true
    }

    private fun showAppointmentMessage(message: Int) {
        findViewById<TextView>(R.id.documentAppointmentMessage).apply {
            setText(message)
            isVisible = true
        }
    }

    private fun sampleContext(
        patient: String = MedicalDocumentSamples.certificate.patient,
        doctorName: String = MedicalDocumentSamples.certificate.doctor,
    ) = MedicalCertificateContext(patient, doctorName, SampleMedicalCertificate.today())

    private fun setupEditor(context: MedicalCertificateContext = sampleContext()) {
        editor.isVisible = true
        findViewById<View>(R.id.documentPrescriptionForm).isVisible = prescription
        findViewById<View>(R.id.documentCertificateForm).isVisible = !prescription
        if (prescription) {
            addMedication()
            findViewById<View>(R.id.documentAddMedication).setOnClickListener { addMedication() }
        } else {
            setupCertificateFields(context)
        }
        val button = findViewById<TextView>(R.id.documentPreview)
        if (liveCertificate) {
            findViewById<TextView>(R.id.documentEditorNotice).setText(R.string.document_live_mc_notice)
            button.setText(R.string.document_issue_mc)
        }
        button.setOnClickListener {
            if (prescription) {
                readPrescription()?.let { showPreview(it) }
            } else {
                val current = if (liveCertificate) context else context.copy(issueDate = SampleMedicalCertificate.today())
                val days = readLeave(current.issueDate) ?: return@setOnClickListener
                if (liveCertificate) {
                    issueCertificate(days.days)
                } else {
                    val certificate = SampleMedicalCertificate(
                        reference, current.patientName, current.doctorName,
                        current.issueDate, current.issueDate, days.days,
                    )
                    showPreview(listOf(certificateRows(certificate)))
                    showPdfActions(certificate)
                }
            }
        }
    }

    private fun issueCertificate(days: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.document_issue_mc)
            .setMessage(R.string.document_confirm_issue_mc)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.document_issue_mc) { _, _ ->
                editor.isVisible = false
                findViewById<View>(R.id.progress).isVisible = true
                lifecycleScope.launch {
                    val issue = SupabaseMedicalCertificateRepository.issue(appointmentId, days)
                    val persisted = SupabaseMedicalCertificateRepository.get(appointmentId).getOrNull()
                    findViewById<View>(R.id.progress).isVisible = false
                    if (persisted != null) {
                        showIssuedCertificate(persisted)
                    } else {
                        showLiveError()
                        if (issue.isFailure) toast(R.string.document_mc_issue_unconfirmed)
                    }
                }
            }
            .show()
    }

    private fun showPreview(sections: List<List<DocumentRow>>) {
        getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(editor.windowToken, 0)
        val panel = findViewById<View>(R.id.documentPreviewPanel)
        val heading = findViewById<View>(R.id.documentPreviewHeading)
        findViewById<View>(R.id.documentEdit).setOnClickListener {
            panel.isVisible = false
            results.isVisible = false
            findViewById<View>(R.id.documentPdfActions).isVisible = false
            editor.isVisible = true
        }
        render(sections)
        editor.isVisible = false
        ViewCompat.setAccessibilityPaneTitle(panel, getString(R.string.document_preview_heading))
        panel.isVisible = true
        results.isVisible = true
        heading.post {
            heading.requestRectangleOnScreen(Rect(0, 0, heading.width, heading.height))
        }
    }

    private fun addMedication() {
        val item = layoutInflater.inflate(R.layout.item_medication_editor, medicationItems, false)
        item.findViewById<View>(R.id.documentRemoveMedication).setOnClickListener {
            medicationItems.removeView(item)
            updateMedicationControls()
        }
        item.findViewById<View>(R.id.documentQuickSelect).setOnClickListener {
            quickSelect(item.findViewById(R.id.documentMedicineName))
        }
        medicationItems.addView(item)
        updateMedicationControls()
    }

    private fun updateMedicationControls() {
        for (index in 0 until medicationItems.childCount) {
            val item = medicationItems.getChildAt(index)
            item.findViewById<TextView>(R.id.documentMedicationHeading).text =
                getString(R.string.document_medication_number, index + 1)
            item.findViewById<View>(R.id.documentRemoveMedication).isEnabled =
                medicationItems.childCount > 1
        }
    }

    private fun readPrescription(): List<List<DocumentRow>>? {
        val sections = (0 until medicationItems.childCount).map { index ->
            val item = medicationItems.getChildAt(index)
            medicationFields.map { (id, label) ->
                required(item.findViewById(id))?.let { DocumentRow(label, it) }
            }
        }
        if (sections.any { rows -> rows.any { it == null } }) return null
        return sections.map { it.filterNotNull() }
    }

    private fun quickSelect(target: SmartField) {
        val picker = layoutInflater.inflate(R.layout.dialog_demo_medication, null)
        val search = picker.findViewById<SmartField>(R.id.documentMedicationSearch)
        val choices = picker.findViewById<ListView>(R.id.documentMedicationChoices)
        val empty = picker.findViewById<View>(R.id.documentNoMedicationMatches)
        val names = resources.getStringArray(R.array.document_demo_medications)
        val adapter = ArrayAdapter<String>(this, R.layout.item_demo_medication_choice)
        choices.adapter = adapter
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.document_demo_picker)
            .setView(picker)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        choices.setOnItemClickListener { _, _, position, _ ->
            target.text = adapter.getItem(position).orEmpty()
            dialog.dismiss()
        }
        fun filter(query: String) {
            val matches = names.filter { it.contains(query.trim(), ignoreCase = true) }
            adapter.clear()
            adapter.addAll(matches)
            empty.isVisible = matches.isEmpty()
        }
        filter("")
        search.editText.doAfterTextChanged { filter(it.toString()) }
        dialog.show()
    }

    private fun setupCertificateFields(context: MedicalCertificateContext) {
        val days = findViewById<SmartField>(R.id.documentDays)
        // Keep the numeric keyboard without stripping invalid pasted text before validation.
        days.editText.setRawInputType(InputType.TYPE_CLASS_NUMBER)
        val calculated = findViewById<TextView>(R.id.documentCalculatedDates)
        val format = SampleMedicalCertificate.dateFormat
        val date = context.issueDate.format(format)
        val details = findViewById<LinearLayout>(R.id.documentCertificateIdentity)
        fillCard(details, listOf(
            DocumentRow(R.string.document_patient_name, context.patientName),
            DocumentRow(R.string.document_doctor_name, context.doctorName),
            DocumentRow(R.string.document_issue_date, date),
            DocumentRow(R.string.document_leave_start, date),
        ))
        fun update() {
            val leave = calculateMedicalLeave(context.issueDate, days.text)
            calculated.isVisible = leave != null
            if (leave != null) {
                calculated.text = getString(
                    R.string.document_calculated_dates, leave.end.format(format), leave.returnToWork.format(format)
                )
            }
        }
        days.editText.doAfterTextChanged { update() }
        update()
    }

    private fun readLeave(start: LocalDate): MedicalLeaveDates? {
        val field = findViewById<SmartField>(R.id.documentDays)
        if (field.text.isEmpty()) {
            field.error = getString(R.string.document_required)
            return null
        }
        return calculateMedicalLeave(start, field.text).also {
            if (it == null) field.error = getString(R.string.document_invalid_days)
        }
    }

    private fun required(field: SmartField): String? {
        return field.text.trim().takeIf { it.isNotEmpty() }.also {
            field.error = if (it == null) getString(R.string.document_required) else null
        }
    }

    private fun certificateRows(mc: SampleMedicalCertificate) = certificateRows(
        mc.patient, mc.doctor, mc.issue, mc.start, mc.end, mc.days.toLong(), mc.returnToWork
    )

    private fun certificateRows(
        patient: String, doctorName: String, issue: LocalDate, start: LocalDate,
        end: LocalDate, days: Long, returnToWork: LocalDate,
    ): List<DocumentRow> {
        val format = SampleMedicalCertificate.dateFormat
        return listOf(
            DocumentRow(R.string.document_patient_name, patient),
            DocumentRow(R.string.document_doctor_name, doctorName),
            DocumentRow(R.string.document_issue_date, issue.format(format)),
            DocumentRow(R.string.document_days, days.toString()),
            DocumentRow(R.string.document_leave_start, start.format(format)),
            DocumentRow(R.string.document_leave_end, end.format(format)),
            DocumentRow(R.string.document_return_date, returnToWork.format(format)),
        )
    }

    private fun setupPatientView() {
        val empty = findViewById<TextView>(R.id.documentEmpty)
        val toggle = findViewById<TextView>(R.id.documentToggleEmpty)
        val label = findViewById<TextView>(R.id.documentDemoLabel)
        empty.setText(if (prescription) R.string.document_no_prescriptions else R.string.document_no_certificates)
        empty.isVisible = true
        toggle.isVisible = true
        toggle.setText(R.string.document_show_sample)
        toggle.setOnClickListener {
            val showSample = !label.isVisible
            label.isVisible = showSample
            empty.isVisible = !showSample
            results.isVisible = showSample
            toggle.setText(if (showSample) R.string.document_hide_sample else R.string.document_show_sample)
            if (showSample) {
                if (prescription) {
                    render(MedicalDocumentSamples.medications.map { medication ->
                        medicationFields.zip(medication).map { (field, value) ->
                            DocumentRow(field.second, getString(value))
                        }
                    })
                } else {
                    val demo = MedicalDocumentSamples.certificate
                    render(listOf(certificateRows(demo)))
                    showPdfActions(demo)
                }
            } else {
                findViewById<View>(R.id.documentPdfActions).isVisible = false
            }
        }
    }

    private fun showPdfActions(certificate: SampleMedicalCertificate) {
        findViewById<View>(R.id.documentPdfActions).isVisible = true
        findViewById<View>(R.id.documentPdfPreview).setOnClickListener { previewPdf(it, certificate) }
        findViewById<View>(R.id.documentPdfDownload).setOnClickListener {
            pendingExport = certificate
            exportPdf.launch("sample-mc.pdf")
        }
    }

    private fun previewPdf(button: View, certificate: SampleMedicalCertificate) {
        button.isEnabled = false
        lifecycleScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    CertificatePdf.previewSample(this@MedicalDocumentActivity, certificate)
                }
                if (!button.isShown) return@launch
                val preview = layoutInflater.inflate(R.layout.dialog_sample_certificate_pdf, null)
                preview.findViewById<ImageView>(R.id.documentPdfImage).setImageBitmap(bitmap)
                MaterialAlertDialogBuilder(this@MedicalDocumentActivity)
                    .setTitle(R.string.document_pdf_preview)
                    .setView(preview)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toast(R.string.document_pdf_failed)
            } finally {
                button.isEnabled = true
            }
        }
    }

    private fun writePdf(uri: Uri, certificate: SampleMedicalCertificate) {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = contentResolver.openOutputStream(uri, "wt")
                        ?: error("PDF destination unavailable")
                    output.use { CertificatePdf.writeSample(this@MedicalDocumentActivity, certificate, it) }
                }
                toast(R.string.document_pdf_exported)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toast(R.string.document_pdf_failed)
            }
        }
    }

    private fun render(sections: List<List<DocumentRow>>) {
        results.removeAllViews()
        sections.forEachIndexed { index, rows ->
            val card = layoutInflater.inflate(R.layout.view_medical_document_card, results, false) as LinearLayout
            if (prescription) {
                card.findViewById<TextView>(R.id.documentCardTitle).apply {
                    isVisible = true
                    text = getString(R.string.document_medication_number, index + 1)
                }
            }
            appendRows(card, rows)
            results.addView(card)
        }
    }

    private fun fillCard(container: LinearLayout, rows: List<DocumentRow>) {
        val card = layoutInflater.inflate(R.layout.view_medical_document_card, container, false) as LinearLayout
        appendRows(card, rows)
        container.removeAllViews()
        container.addView(card)
    }

    private fun appendRows(card: LinearLayout, rows: List<DocumentRow>) {
        for (data in rows) {
            val row = layoutInflater.inflate(R.layout.view_profile_row, card, false)
            row.findViewById<TextView>(R.id.rowLabel).setText(data.label)
            row.findViewById<TextView>(R.id.rowValue).text = data.value
            card.addView(row)
        }
    }

    private data class DocumentRow(@param:StringRes val label: Int, val value: String)

    companion object {
        private const val EXTRA_PRESCRIPTION = "prototype_prescription"
        private val medicationFields = listOf(
            R.id.documentMedicineName to R.string.document_medicine_name,
            R.id.documentDosage to R.string.document_dosage,
            R.id.documentFrequency to R.string.document_frequency,
            R.id.documentDuration to R.string.document_duration,
            R.id.documentInstructions to R.string.document_instructions,
        )

        internal fun intent(
            context: Context,
            doctor: Boolean,
            prescription: Boolean,
            appointmentId: Int? = null,
        ): Intent {
            val target = if (doctor) DoctorMedicalDocumentActivity::class.java else MedicalDocumentActivity::class.java
            return Intent(context, target).putExtra(EXTRA_PRESCRIPTION, prescription).apply {
                if (appointmentId != null) {
                    putExtra(DoctorMedicalRecordsActivity.EXTRA_APPOINTMENT_ID, appointmentId)
                }
            }
        }
    }
}

class DoctorMedicalDocumentActivity : MedicalDocumentActivity() {
    override val doctor = true
}
