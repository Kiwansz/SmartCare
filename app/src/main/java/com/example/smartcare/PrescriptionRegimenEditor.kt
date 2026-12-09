package com.example.smartcare

import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import android.text.InputType
import com.example.smartcare.data.PrescriptionRegimen
import com.example.smartcare.ui.SmartField
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal enum class PrescriptionFrequency(val label: Int) {
    OD(R.string.rx_od), BD(R.string.rx_bd), TDS(R.string.rx_tds), QID(R.string.rx_qid),
    ON(R.string.rx_on), PRN(R.string.rx_prn), STAT(R.string.rx_stat), CUSTOM(R.string.rx_custom_frequency)
}

internal enum class PrescriptionDuration(val label: Int) {
    FIXED(R.string.rx_fixed), AS_NEEDED(R.string.rx_as_needed),
    SINGLE(R.string.rx_single), UNTIL_REVIEW(R.string.rx_review_limit)
}

// Preview rules keep frequency (when a dose is taken) separate from the treatment period.
internal fun validPrescriptionCombination(
    frequency: PrescriptionFrequency,
    duration: PrescriptionDuration
): Boolean = when {
    frequency == PrescriptionFrequency.STAT -> duration == PrescriptionDuration.SINGLE
    duration == PrescriptionDuration.SINGLE -> frequency == PrescriptionFrequency.CUSTOM
    duration == PrescriptionDuration.AS_NEEDED -> frequency == PrescriptionFrequency.PRN
    else -> true
}

internal data class ReviewedMedication(val regimen: PrescriptionRegimen, val summary: String)

internal fun prescriptionAmount(input: String): String? {
    val amount = input.trim().replace(',', '.')
    return amount.takeIf {
        it.matches(Regex("[0-9]{1,12}(\\.[0-9]{1,6})?")) && it.toBigDecimal().signum() > 0
    }
}

internal class PrescriptionRegimenEditor(private val row: LinearLayout) {
    private val context = row.context
    private val frequencyButton = row.findViewById<TextView>(R.id.rxFrequency)
    private val durationButton = row.findViewById<TextView>(R.id.rxDuration)
    private val errorView = row.findViewById<TextView>(R.id.rxError)
    private var frequency: PrescriptionFrequency? = null
    private var duration: PrescriptionDuration? = null

    init {
        frequencyButton.setOnClickListener {
            val options = PrescriptionFrequency.entries
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.rx_frequency)
                .setSingleChoiceItems(options.map { context.getString(it.label) }.toTypedArray(),
                    frequency?.ordinal ?: -1) { dialog, index ->
                    frequency = options[index]
                    dialog.dismiss()
                    update()
                }
                .show()
        }
        durationButton.setOnClickListener {
            val options = PrescriptionDuration.entries
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.rx_duration)
                .setSingleChoiceItems(options.map { context.getString(it.label) }.toTypedArray(),
                    duration?.ordinal ?: -1) { dialog, index ->
                    duration = options[index]
                    dialog.dismiss()
                    update()
                }
                .show()
        }
    }

    private fun field(id: Int) = row.findViewById<SmartField>(id)

    private fun update() {
        frequencyButton.setText(frequency?.label ?: R.string.rx_choose_frequency)
        durationButton.setText(duration?.label ?: R.string.rx_choose_duration)
        field(R.id.rxCustom).isVisible = frequency == PrescriptionFrequency.CUSTOM
        field(R.id.rxDays).isVisible = duration == PrescriptionDuration.FIXED
        row.findViewById<View>(R.id.rxPrn).isVisible = frequency == PrescriptionFrequency.PRN
        field(R.id.rxLimit).isVisible =
            frequency == PrescriptionFrequency.PRN && duration != PrescriptionDuration.FIXED
        errorView.isVisible = false
    }

    fun review(index: Int): ReviewedMedication? {
        val medicine = required(R.id.documentMedicineName)
        val dose = positiveAmount(R.id.documentDosage)
        val unit = required(R.id.rxDoseUnit)
        val instructions = field(R.id.documentInstructions).text.trim()
        val selectedFrequency = frequency
        val selectedDuration = duration
        val error = when {
            selectedFrequency == null -> R.string.rx_choose_frequency
            selectedDuration == null -> R.string.rx_choose_duration
            !validPrescriptionCombination(selectedFrequency, selectedDuration) -> R.string.rx_invalid_combination
            else -> null
        }
        errorView.isVisible = error != null
        if (error != null) errorView.setText(error)
        if (error != null || selectedFrequency == null || selectedDuration == null) return null

        val frequencyText = if (selectedFrequency == PrescriptionFrequency.CUSTOM) {
            required(R.id.rxCustom)
        } else context.getString(selectedFrequency.label)
        val days = if (selectedDuration == PrescriptionDuration.FIXED) wholeNumber(R.id.rxDays) else null
        val indication = if (selectedFrequency == PrescriptionFrequency.PRN) required(R.id.rxIndication) else null
        val interval = if (selectedFrequency == PrescriptionFrequency.PRN) wholeNumber(R.id.rxInterval) else null
        val maximum = if (selectedFrequency == PrescriptionFrequency.PRN) positiveAmount(R.id.rxMaximum, dose) else null
        val limit = if (selectedFrequency == PrescriptionFrequency.PRN &&
            selectedDuration != PrescriptionDuration.FIXED) required(R.id.rxLimit) else null
        if (listOf(medicine, unit, frequencyText).any { it.isEmpty() } || dose == null ||
            (selectedDuration == PrescriptionDuration.FIXED && days == null) ||
            (selectedFrequency == PrescriptionFrequency.PRN && (indication.isNullOrEmpty() || interval == null || maximum == null || limit == ""))) return null
        val durationText = days?.let { context.getString(R.string.rx_review_days, it) }
            ?: context.getString(selectedDuration.label)
        val regimen = PrescriptionRegimen(medicine, dose, unit, selectedFrequency.name,
            frequencyText.takeIf { selectedFrequency == PrescriptionFrequency.CUSTOM }, selectedDuration.name,
            days, instructions.takeIf(String::isNotEmpty), indication, interval, maximum, limit)
        val summary = buildString {
            append(context.getString(R.string.rx_review_regimen, index, medicine, "$dose $unit", frequencyText, durationText))
            if (indication != null) {
                append(context.getString(R.string.rx_review_prn, indication, requireNotNull(interval), maximum, unit))
                if (limit != null) append(context.getString(R.string.rx_review_prn_limit, limit))
            }
            if (instructions.isNotEmpty()) append(context.getString(R.string.prescriptions_review_instructions, instructions))
        }
        return ReviewedMedication(regimen, summary)
    }

    private fun positiveAmount(id: Int, minimum: String? = null): String? {
        val field = field(id)
        val amount = prescriptionAmount(field.text)
        val belowMinimum = amount != null && minimum != null && amount.toBigDecimal() < minimum.toBigDecimal()
        field.error = when {
            amount == null -> context.getString(R.string.rx_positive_amount)
            belowMinimum -> context.getString(R.string.rx_prn_max_too_low)
            else -> null
        }
        return amount.takeUnless { belowMinimum }
    }

    private fun required(id: Int): String {
        val field = field(id)
        val value = field.text.trim()
        field.error = if (value.isEmpty()) context.getString(R.string.prescriptions_required) else null
        return value
    }

    private fun wholeNumber(id: Int): Int? {
        val field = field(id)
        val value = prescriptionDurationDays(field.text)
        field.error = if (value == null) context.getString(R.string.rx_positive_integer) else null
        return value
    }

    companion object {
        fun attach(row: LinearLayout): PrescriptionRegimenEditor {
            val instructions = row.findViewById<SmartField>(R.id.documentInstructions)
            val controls = LayoutInflater.from(row.context).inflate(R.layout.view_prescription_regimen, row, false)
            row.addView(controls, row.indexOfChild(instructions))
            instructions.helperText = row.context.getString(R.string.rx_administration)
            row.findViewById<SmartField>(R.id.documentDosage).editText.inputType =
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            row.findViewById<View>(R.id.documentFrequency).isVisible = false
            row.findViewById<View>(R.id.documentDuration).isVisible = false
            return PrescriptionRegimenEditor(row)
        }
    }
}
