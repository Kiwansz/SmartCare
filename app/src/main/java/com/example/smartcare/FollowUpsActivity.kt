package com.example.smartcare

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.FollowUpFilter
import com.example.smartcare.data.FollowUpItem
import com.example.smartcare.data.FollowUpRepository
import com.example.smartcare.ui.CardKit
import com.example.smartcare.ui.CardKit.chip
import com.example.smartcare.util.DateText
import kotlinx.coroutines.launch

/**
 * Follow-up (staff and doctors). Lists follow-ups (Open / Mine / Done / All), opens the
 * create and edit form, calls or texts the patient, records or changes the result,
 * links a revisit to a new appointment, and deletes a follow-up made by mistake.
 */
class FollowUpsActivity : ClinicListActivity() {

    override val screenTitle = R.string.clinic_followups_title
    override val screenSubtitle = R.string.clinic_followups_sub

    private var items: List<FollowUpItem> = emptyList()
    private var myStaffId: Int? = null

    /** Clinic name for the SMS text; loaded once, "the clinic" until then. */
    private var clinicName: String? = null

    private val filters = FollowUpFilter.entries

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFilters(
            filters.map {
                getString(
                    when (it) {
                        FollowUpFilter.OPEN -> R.string.clinic_filter_open
                        FollowUpFilter.MINE -> R.string.clinic_filter_mine
                        FollowUpFilter.DONE -> R.string.clinic_filter_done
                        FollowUpFilter.ALL -> R.string.clinic_filter_all
                    }
                )
            }
        ) { render() }
        setPrimaryButton(getString(R.string.clinic_new_followup)) {
            startActivity(Intent(this, CreateFollowUpActivity::class.java))
        }
        lifecycleScope.launch {
            clinicName = AuthRepository.loadClinicSettings().getOrNull()?.clinicName?.takeIf { it.isNotBlank() }
        }
    }

    /** Also reloads when coming back from the create or edit form. */
    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        showLoading(true)
        lifecycleScope.launch {
            FollowUpRepository.load()
                .onSuccess {
                    items = it.items
                    myStaffId = it.myStaffId
                    showLoading(false)
                    render()
                }
                .onFailure { showLoadError(it) }
        }
    }

    private fun render() {
        clearCards()
        val filter = filters[filterIndex]
        if (filter == FollowUpFilter.MINE && myStaffId == null) {
            showMessage(getString(R.string.clinic_followups_not_staff))
            return
        }
        val shown = FollowUpRepository.filter(items, filter, myStaffId)
        if (shown.isEmpty()) {
            showMessage(
                getString(
                    if (filter == FollowUpFilter.MINE) R.string.clinic_followups_mine_empty
                    else R.string.clinic_followups_empty
                )
            )
            return
        }
        showMessage(resources.getQuantityString(R.plurals.clinic_count_followups, shown.size, shown.size))
        shown.forEach { addCard(buildCard(it)) }
    }

    private fun buildCard(item: FollowUpItem): View {
        val card = CardKit.card(this)
        card.addView(CardKit.title(this, item.patientName))

        val chips = mutableListOf(
            chip(this, DateText.pretty(item.type), CardKit.Tone.NEUTRAL),
            chip(this, DateText.pretty(item.status), CardKit.toneFor(item.status))
        )
        if (item.isOpen && DateText.isBeforeToday(item.dueDate)) {
            chips += chip(this, getString(R.string.clinic_overdue), CardKit.Tone.BAD)
        }
        card.addView(CardKit.chipRow(this, *chips.toTypedArray()))

        val mine = myStaffId != null && item.assignedStaffId == myStaffId
        CardKit.addLine(card, "Due", item.dueDate?.let { DateText.date(it) })
        CardKit.addLine(
            card, "Assigned to",
            item.assignedStaffName?.let { if (mine) getString(R.string.clinic_assigned_you, it) else it }
        )
        CardKit.addLine(card, "Phone", if (item.isOpen) item.patientPhone ?: getString(R.string.clinic_phone_none) else null)
        CardKit.addLine(card, "Result", item.resultNote)
        CardKit.addLine(card, "New appointment", item.newAppointmentId?.let { "#$it" })

        val rows = mutableListOf<List<View>>()
        val outlined = CardKit.ButtonStyle.OUTLINED

        if (item.isOpen) {
            item.patientPhone?.let { phone ->
                rows += listOf(
                    CardKit.button(this, getString(R.string.clinic_action_call), outlined) { call(phone) },
                    CardKit.button(this, getString(R.string.clinic_action_sms), outlined) { sms(item, phone) }
                )
            }
            val main = mutableListOf<View>(
                CardKit.button(this, getString(R.string.clinic_action_record_result)) { chooseResult(item) }
            )
            if (needsLink(item)) {
                main += CardKit.button(this, getString(R.string.clinic_action_link), outlined) { link(item) }
            }
            rows += main
            rows += listOf(
                CardKit.button(this, getString(R.string.clinic_action_edit), outlined) {
                    startActivity(CreateFollowUpActivity.editIntent(this, item))
                },
                CardKit.button(this, getString(R.string.clinic_action_delete), CardKit.ButtonStyle.DANGER) {
                    askDelete(item)
                }
            )
        } else {
            if (needsLink(item)) {
                rows += listOf(CardKit.button(this, getString(R.string.clinic_action_link), outlined) { link(item) })
            }
            rows += listOf(
                CardKit.button(this, getString(R.string.clinic_action_change_result), outlined) {
                    changeResult(item)
                },
                CardKit.button(this, getString(R.string.clinic_action_delete), CardKit.ButtonStyle.DANGER) {
                    askDelete(item)
                }
            )
        }
        rows.forEach { card.addView(CardKit.buttonRow(this, it)) }
        return card
    }

    private fun needsLink(item: FollowUpItem) = item.type == "REVISIT" && item.newAppointmentId == null

    // ---------- call / SMS ----------

    private fun call(phone: String) {
        openOrToast(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)))
    }

    private fun sms(item: FollowUpItem, phone: String) {
        val body = getString(
            R.string.clinic_sms_body,
            item.patientName,
            clinicName ?: getString(R.string.clinic_sms_clinic_fallback)
        )
        openOrToast(
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", phone, null))
                .putExtra("sms_body", body)
        )
    }

    /** Opens the phone or messages app; some emulators and tablets have neither. */
    private fun openOrToast(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            toast(R.string.clinic_no_phone_app)
        }
    }

    // ---------- record the result (first time) ----------

    private fun chooseResult(item: FollowUpItem) {
        val options = arrayOf(
            getString(R.string.clinic_result_completed),
            getString(R.string.clinic_result_unsuccessful)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.clinic_result_title)
            .setItems(options) { _, which ->
                val completed = which == 0
                askNote(resultTitle(completed), prefill = null) { note ->
                    runAction({ FollowUpRepository.recordResult(item.followUpId, completed, note) }) {
                        toast(R.string.clinic_result_saved)
                        load()
                    }
                }
            }
            .setNegativeButton(R.string.clinic_cancel, null)
            .show()
    }

    // ---------- change a saved result ----------

    private fun changeResult(item: FollowUpItem) {
        val options = arrayOf(
            getString(R.string.clinic_result_completed),
            getString(R.string.clinic_result_unsuccessful),
            getString(R.string.clinic_result_reopen)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.clinic_change_result_title)
            .setItems(options) { _, which ->
                if (which == 2) {
                    confirm(
                        getString(R.string.clinic_reopen_title),
                        getString(R.string.clinic_reopen_message, item.patientName),
                        getString(R.string.clinic_result_reopen)
                    ) {
                        runAction({
                            FollowUpRepository.changeResult(item.followUpId, FollowUpRepository.PENDING, "")
                        }) {
                            toast(R.string.clinic_reopened)
                            load()
                        }
                    }
                } else {
                    val completed = which == 0
                    val status = if (completed) FollowUpRepository.COMPLETED else FollowUpRepository.UNSUCCESSFUL
                    askNote(resultTitle(completed), prefill = item.resultNote) { note ->
                        runAction({ FollowUpRepository.changeResult(item.followUpId, status, note) }) {
                            toast(R.string.clinic_result_saved)
                            load()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.clinic_cancel, null)
            .show()
    }

    private fun resultTitle(completed: Boolean) =
        getString(if (completed) R.string.clinic_result_completed else R.string.clinic_result_unsuccessful)

    /** Asks for an optional note, then [onSave] with what was typed. */
    private fun askNote(title: String, prefill: String?, onSave: (String) -> Unit) {
        val input = EditText(this).apply {
            hint = getString(R.string.clinic_result_note_hint)
            inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            prefill?.let { setText(it); setSelection(it.length) }
        }
        val holder = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(holder)
            .setNegativeButton(R.string.clinic_cancel, null)
            .setPositiveButton(R.string.clinic_save) { _, _ -> onSave(input.text.toString()) }
            .show()
    }

    // ---------- delete ----------

    private fun askDelete(item: FollowUpItem) {
        confirm(
            getString(R.string.clinic_delete_title),
            getString(R.string.clinic_delete_message, item.patientName),
            getString(R.string.clinic_action_delete)
        ) {
            runAction({ FollowUpRepository.delete(item.followUpId) }) {
                toast(R.string.clinic_deleted)
                load()
            }
        }
    }

    // ---------- link a revisit to its new appointment ----------

    private fun link(item: FollowUpItem) {
        val patientId = item.patientId
        if (patientId == null) {
            toast(R.string.clinic_link_no_patient)
            return
        }
        runAction({ FollowUpRepository.loadLinkableAppointments(patientId) }) { options ->
            if (options.isEmpty()) {
                toast(R.string.clinic_link_none)
                return@runAction
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.clinic_link_title)
                .setItems(options.map { it.label }.toTypedArray()) { _, which ->
                    runAction({
                        FollowUpRepository.linkAppointment(item.followUpId, options[which].appointmentId)
                    }) {
                        toast(R.string.clinic_link_saved)
                        load()
                    }
                }
                .setNegativeButton(R.string.clinic_cancel, null)
                .show()
        }
    }
}
