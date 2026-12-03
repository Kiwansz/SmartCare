package com.example.smartcare

import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.DoctorCertificateVisit
import com.example.smartcare.data.SupabaseMedicalCertificateRepository
import com.example.smartcare.ui.SmartField
import com.google.android.material.chip.ChipGroup
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class CertificateVisitFilter { ALL, PENDING, ISSUED }

internal fun visibleCertificateVisits(
    visits: List<DoctorCertificateVisit>,
    search: String,
    filter: CertificateVisitFilter
): List<DoctorCertificateVisit> {
    val name = search.trim()
    return visits.filter { visit ->
        visit.patientName.contains(name, ignoreCase = true) && when (filter) {
            CertificateVisitFilter.ALL -> true
            CertificateVisitFilter.PENDING -> !visit.issued
            CertificateVisitFilter.ISSUED -> visit.issued
        }
    }.sortedWith(compareByDescending<DoctorCertificateVisit> { it.appointmentTime }
        .thenByDescending { it.appointmentId })
}

internal class DoctorCertificateVisits(private val activity: DoctorMedicalRecordsActivity) {
    private val search = activity.findViewById<SmartField>(R.id.doctorVisitSearch)
    private val chips = activity.findViewById<ChipGroup>(R.id.doctorVisitFilters)
    private val list = activity.findViewById<LinearLayout>(R.id.doctorVisitCards)
    private val content = activity.findViewById<View>(R.id.doctorVisitContent)
    private val progress = activity.findViewById<View>(R.id.doctorVisitProgress)
    private val error = activity.findViewById<View>(R.id.doctorVisitError)
    private val empty = activity.findViewById<TextView>(R.id.doctorVisitEmpty)
    private var visits = emptyList<DoctorCertificateVisit>()
    private var loadJob: Job? = null

    init {
        search.editText.doAfterTextChanged { if (content.isVisible) render() }
        chips.setOnCheckedStateChangeListener { _, _ -> if (content.isVisible) render() }
        activity.findViewById<View>(R.id.doctorVisitRetry).setOnClickListener { refresh() }
    }

    fun refresh() {
        if (loadJob?.isActive == true) return
        list.removeAllViews()
        visits = emptyList()
        content.isVisible = false
        progress.isVisible = true
        error.isVisible = false
        loadJob = activity.lifecycleScope.launch {
            val account = AuthRepository.loadCurrentAccount().getOrElse {
                showError()
                return@launch
            }
            if (account == null) {
                activity.goToRolePicker()
                return@launch
            }
            if (account.role != "DOCTOR") {
                activity.finish()
                return@launch
            }
            SupabaseMedicalCertificateRepository.listAssignedCompletedVisits().fold(
                onSuccess = {
                    visits = it
                    progress.isVisible = false
                    content.isVisible = true
                    render()
                },
                onFailure = { showError() }
            )
        }
    }

    private fun showError() {
        progress.isVisible = false
        error.isVisible = true
    }

    private fun render() {
        val filter = when (chips.checkedChipId) {
            R.id.doctorVisitPending -> CertificateVisitFilter.PENDING
            R.id.doctorVisitIssued -> CertificateVisitFilter.ISSUED
            else -> CertificateVisitFilter.ALL
        }
        val matches = visibleCertificateVisits(visits, search.text, filter)
        empty.isVisible = matches.isEmpty()
        empty.setText(when {
            visits.isEmpty() -> R.string.doctor_visit_empty
            search.text.isNotBlank() -> R.string.doctor_visit_no_search_match
            else -> R.string.doctor_visit_no_filter_match
        })
        list.removeAllViews()
        matches.forEach { visit ->
            val card = activity.layoutInflater.inflate(R.layout.item_doctor_certificate_visit, list, false)
            card.findViewById<TextView>(R.id.doctorVisitPatient).text = visit.patientName
            card.findViewById<TextView>(R.id.doctorVisitWhen).text = visit.appointmentTime.format(visitFormat)
            card.findViewById<TextView>(R.id.doctorVisitStatus).setText(
                if (visit.issued) R.string.doctor_visit_status_issued else R.string.doctor_visit_status_pending
            )
            card.findViewById<TextView>(R.id.doctorVisitAction).apply {
                val action = if (visit.issued) R.string.doctor_visit_view_mc else R.string.doctor_visit_create_mc
                setText(action)
                contentDescription = activity.getString(R.string.doctor_visit_action_label,
                    activity.getString(action), visit.patientName)
                setOnClickListener {
                    activity.startActivity(MedicalDocumentActivity.intent(
                        activity, doctor = true, prescription = false, appointmentId = visit.appointmentId
                    ))
                }
            }
            list.addView(card)
        }
    }

    private companion object {
        val visitFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm", Locale.forLanguageTag("en-MY"))
    }
}
