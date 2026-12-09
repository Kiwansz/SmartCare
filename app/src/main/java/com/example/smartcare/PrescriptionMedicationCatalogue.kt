package com.example.smartcare

import android.content.Context
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

private val medicationCategories = linkedMapOf(
    R.string.rx_fever to listOf("Paracetamol"),
    R.string.rx_pain to listOf("Paracetamol", "Ibuprofen", "Mefenamic acid"),
    R.string.rx_allergy to listOf("Cetirizine", "Chlorpheniramine", "Loratadine"),
    R.string.rx_cough to listOf("Dextromethorphan", "Bromhexine"),
    R.string.rx_gastric to listOf("Omeprazole"),
    R.string.rx_nausea to listOf("Metoclopramide")
)

internal fun showPrescriptionCatalogue(context: Context, selectName: (String) -> Unit) {
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), 0)
    }
    panel.addView(TextView(context).apply { setText(R.string.rx_catalog_note) })
    val groups = ChipGroup(context).apply {
        isSingleSelection = true
        isSelectionRequired = true
        isSingleLine = true
    }
    panel.addView(HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(groups)
    })
    val search = TextInputEditText(context).apply { setSingleLine(true) }
    panel.addView(TextInputLayout(context).apply {
        hint = context.getString(R.string.rx_search)
        addView(search)
    })
    val results = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    panel.addView(results)
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.rx_common)
        .setView(ScrollView(context).apply { addView(panel) })
        .setNegativeButton(R.string.rx_close, null)
        .create()

    val categories = listOf(R.string.rx_all) + medicationCategories.keys
    val categoryForChip = categories.associateBy { View.generateViewId() }
    categoryForChip.forEach { (chipId, label) ->
        groups.addView(Chip(context).apply {
            id = chipId
            setText(label)
            isCheckable = true
        })
    }
    groups.check(categoryForChip.keys.first())

    fun updateResults() {
        val category = categoryForChip[groups.checkedChipId]
        val catalogue = medicationCategories[category] ?: medicationCategories.values.flatten().distinct()
        val query = search.text?.toString()?.trim().orEmpty()
        val matches = catalogue.filter { it.contains(query, ignoreCase = true) }
        results.removeAllViews()
        if (matches.isEmpty()) results.addView(TextView(context).apply { setText(R.string.rx_no_matches) })
        matches.forEach { name ->
            results.addView(MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = name
                setOnClickListener {
                    selectName(name)
                    dialog.dismiss()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    groups.setOnCheckedStateChangeListener { _, _ -> updateResults() }
    search.doAfterTextChanged { updateResults() }
    updateResults()
    dialog.show()
    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}
