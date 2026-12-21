package com.example.smartcare

import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.StaffPatient
import com.example.smartcare.data.StaffPatientRepository
import com.example.smartcare.data.StaffPatients
import com.example.smartcare.ui.CardKit
import com.example.smartcare.ui.PatientAvatar
import com.example.smartcare.ui.SmartField
import com.example.smartcare.util.maskIc
import kotlinx.coroutines.launch
import java.time.LocalDate

/**
 * Staff (receptionist): find a patient by name, IC or phone, then open their file.
 * The list shows contact details only; nothing medical.
 */
class StaffPatientsActivity : ClinicListActivity() {

    override val screenTitle = R.string.staff_patients_title
    override val screenSubtitle = R.string.staff_patients_sub

    private lateinit var field: SmartField

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val searchBox = layoutInflater.inflate(
            R.layout.view_patient_search, findViewById(android.R.id.content), false
        )
        field = searchBox.findViewById(R.id.fieldPatientSearch)
        searchBox.findViewById<android.view.View>(R.id.btnPatientSearch).setOnClickListener { search() }
        field.editText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { search(); true } else false
        }
        addTopView(searchBox)
        search()
    }

    private fun search() {
        val query = field.text.trim()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(field.windowToken, 0)
        showLoading(true)
        showMessage(null)
        lifecycleScope.launch {
            StaffPatientRepository.search(query)
                .onSuccess { show(query, it) }
                .onFailure { showLoadError(it) }
        }
    }

    private fun show(query: String, patients: List<StaffPatient>) {
        showLoading(false)
        clearCards()
        when {
            patients.isEmpty() -> showMessage(getString(R.string.staff_patients_empty))
            query.isEmpty() -> showMessage(getString(R.string.staff_patients_all))
            else -> showMessage(getString(R.string.staff_patients_results, query))
        }
        val today = LocalDate.now()
        for (p in patients) addCard(patientCard(p, today))
    }

    private fun patientCard(p: StaffPatient, today: LocalDate) = CardKit.card(this).apply {
        val details = LinearLayout(this@StaffPatientsActivity).apply { orientation = LinearLayout.VERTICAL }
        details.addView(CardKit.title(this@StaffPatientsActivity, p.fullName))
        CardKit.addLine(details, getString(R.string.staff_patient_ic), p.icNumber?.let { maskIc(it) })
        val ageAndGender = listOfNotNull(
            StaffPatients.age(p.dateOfBirth, today)?.toString(),
            p.gender?.lowercase()?.replaceFirstChar { it.uppercase() },
        ).joinToString(" · ")
        CardKit.addLine(details, getString(R.string.staff_patient_age), ageAndGender)
        CardKit.addLine(details, getString(R.string.staff_patient_phone), p.phone)
        addView(PatientAvatar.row(this@StaffPatientsActivity, lifecycleScope, p.gender, p.patientId, p.photoVersion, 56, details))
        addView(CardKit.buttonRow(this@StaffPatientsActivity, listOf(
            CardKit.button(this@StaffPatientsActivity, getString(R.string.staff_patients_view)) {
                startActivity(StaffPatientActivity.intent(this@StaffPatientsActivity, p.patientId))
            }
        )))
    }
}
