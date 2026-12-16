package com.example.smartcare

import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.FollowUpItem
import com.example.smartcare.data.FollowUpRepository
import com.example.smartcare.data.StaffOption
import com.example.smartcare.data.VisitOption
import com.example.smartcare.data.userMessage
import com.example.smartcare.util.DateText
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * New follow-up form. Opened with [editIntent] it edits an open follow-up instead:
 * the visit is fixed, and the type, the staff member and the due date can change.
 */
class CreateFollowUpActivity : BaseActivity() {

    companion object {
        private const val EXTRA_ID = "follow_up_id"
        private const val EXTRA_TYPE = "type"
        private const val EXTRA_STAFF_ID = "staff_id"
        private const val EXTRA_DUE = "due_date"
        private const val EXTRA_VISIT = "visit"
        private const val EXTRA_LINKED = "linked"

        /** Opens the form to edit [item] (an open follow-up). */
        fun editIntent(context: Context, item: FollowUpItem): Intent =
            Intent(context, CreateFollowUpActivity::class.java)
                .putExtra(EXTRA_ID, item.followUpId)
                .putExtra(EXTRA_TYPE, item.type)
                .putExtra(EXTRA_STAFF_ID, item.assignedStaffId ?: -1)
                .putExtra(EXTRA_DUE, item.dueDate)
                .putExtra(EXTRA_VISIT, listOfNotNull(item.patientName, item.visitLabel).joinToString("\n"))
                .putExtra(EXTRA_LINKED, item.newAppointmentId != null)
    }

    private lateinit var spVisit: Spinner
    private lateinit var spStaff: Spinner
    private lateinit var rgType: RadioGroup
    private lateinit var btnDueDate: MaterialButton
    private lateinit var btnSave: MaterialButton
    private lateinit var tvMessage: TextView

    private val due: Calendar = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }

    /** The follow-up being edited, or null when creating a new one. */
    private var editId: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_create_follow_up)
        editId = intent.getIntExtra(EXTRA_ID, -1).takeIf { it > 0 }

        if (editId == null) {
            setupHeader(R.string.clinic_form_title, R.string.clinic_form_sub)
        } else {
            setupHeader(R.string.clinic_edit_title, R.string.clinic_edit_sub)
        }

        spVisit = findViewById(R.id.spVisit)
        spStaff = findViewById(R.id.spStaff)
        rgType = findViewById(R.id.rgType)
        btnDueDate = findViewById(R.id.btnDueDate)
        btnSave = findViewById(R.id.btnSave)
        tvMessage = findViewById(R.id.tvFormMessage)

        if (editId != null) prefillForEdit()

        showDue()
        btnDueDate.setOnClickListener { pickDate() }
        btnSave.setOnClickListener { save() }
        btnSave.isEnabled = false

        loadOptions()
    }

    /** Edit mode: shows the fixed visit and puts the current values in the form. */
    private fun prefillForEdit() {
        findViewById<View>(R.id.visitBox).visibility = View.GONE
        findViewById<TextView>(R.id.tvVisitFixed).apply {
            text = intent.getStringExtra(EXTRA_VISIT)
            visibility = View.VISIBLE
        }
        btnSave.setText(R.string.clinic_edit_save)

        rgType.check(radioFor(intent.getStringExtra(EXTRA_TYPE)))
        if (intent.getBooleanExtra(EXTRA_LINKED, false)) {
            // A revisit that already has its new appointment must stay a revisit.
            findViewById<RadioButton>(R.id.rbCall).isEnabled = false
            findViewById<RadioButton>(R.id.rbSms).isEnabled = false
            showMessage(getString(R.string.clinic_edit_linked_note))
        }

        intent.getStringExtra(EXTRA_DUE)?.let { iso ->
            runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso.take(10)) }
                .getOrNull()?.let { due.time = it }
        }
    }

    private fun radioFor(type: String?): Int = when (type) {
        "SMS" -> R.id.rbSms
        "REVISIT" -> R.id.rbRevisit
        else -> R.id.rbCall
    }

    private fun loadOptions() {
        lifecycleScope.launch {
            val staffResult = FollowUpRepository.loadStaff()
            // The visit list is only needed for a new follow-up.
            val visitsResult = if (editId == null) FollowUpRepository.loadVisitOptions()
                               else Result.success(emptyList())

            val failure = visitsResult.exceptionOrNull() ?: staffResult.exceptionOrNull()
            if (failure != null) {
                showMessage(failure.userMessage(getString(R.string.clinic_error_generic)))
                return@launch
            }
            val visits = visitsResult.getOrThrow()
            val staff = staffResult.getOrThrow()
            when {
                editId == null && visits.isEmpty() -> showMessage(getString(R.string.clinic_form_no_visits))
                staff.isEmpty() -> showMessage(getString(R.string.clinic_form_no_staff))
                else -> {
                    if (editId == null) spVisit.adapter = spinnerAdapter(visits)
                    spStaff.adapter = spinnerAdapter(staff)
                    if (editId != null) {
                        val current = intent.getIntExtra(EXTRA_STAFF_ID, -1)
                        val index = staff.indexOfFirst { it.staffId == current }
                        if (index >= 0) spStaff.setSelection(index)
                    }
                    btnSave.isEnabled = true
                }
            }
        }
    }

    private fun <T> spinnerAdapter(options: List<T>): ArrayAdapter<T> =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, options).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun pickDate() {
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                due.set(year, month, day)
                showDue()
            },
            due.get(Calendar.YEAR), due.get(Calendar.MONTH), due.get(Calendar.DAY_OF_MONTH)
        )
        dialog.datePicker.minDate = System.currentTimeMillis() - 1000L
        dialog.show()
    }

    private fun dueIso(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(due.time)

    private fun showDue() {
        btnDueDate.text = DateText.date(dueIso())
    }

    private fun selectedType(): String = when (rgType.checkedRadioButtonId) {
        R.id.rbSms -> "SMS"
        R.id.rbRevisit -> "REVISIT"
        else -> "CALL"
    }

    private fun save() {
        val member = spStaff.selectedItem as? StaffOption ?: return
        val type = selectedType()
        val id = editId
        val visit = if (id == null) spVisit.selectedItem as? VisitOption ?: return else null

        showMessage(null)
        setLoading(true, btnSave)
        lifecycleScope.launch {
            val result = if (id == null) {
                FollowUpRepository.create(visit!!.appointmentId, type, member.staffId, dueIso()).map { }
            } else {
                FollowUpRepository.update(id, type, member.staffId, dueIso())
            }
            result
                .onSuccess {
                    toast(if (id == null) R.string.clinic_form_created else R.string.clinic_edit_saved)
                    finish()
                }
                .onFailure {
                    setLoading(false, btnSave)
                    showMessage(it.userMessage(getString(R.string.clinic_error_generic)))
                }
        }
    }

    private fun showMessage(text: String?) {
        tvMessage.text = text
        tvMessage.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }
}
