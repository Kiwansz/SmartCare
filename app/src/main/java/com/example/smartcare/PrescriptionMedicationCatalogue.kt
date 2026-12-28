package com.example.smartcare

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.MedicinePhoto
import com.example.smartcare.data.MedicinePhotoSource
import com.example.smartcare.data.SupabaseMedicinePhotos
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val medicationCategories = linkedMapOf(
    R.string.rx_fever to listOf("Paracetamol"),
    R.string.rx_pain to listOf("Paracetamol", "Ibuprofen", "Mefenamic acid"),
    R.string.rx_allergy to listOf("Cetirizine", "Chlorpheniramine", "Loratadine"),
    R.string.rx_cough to listOf("Dextromethorphan", "Bromhexine"),
    R.string.rx_gastric to listOf("Omeprazole"),
    R.string.rx_nausea to listOf("Metoclopramide")
)

private val medicationImages = mapOf(
    "Paracetamol" to R.drawable.med_paracetamol,
    "Ibuprofen" to R.drawable.med_ibuprofen,
    "Mefenamic acid" to R.drawable.med_mefenamic_acid,
    "Cetirizine" to R.drawable.med_cetirizine,
    "Chlorpheniramine" to R.drawable.med_chlorpheniramine,
    "Loratadine" to R.drawable.med_loratadine,
    "Dextromethorphan" to R.drawable.med_dextromethorphan,
    "Bromhexine" to R.drawable.med_bromhexine,
    "Omeprazole" to R.drawable.med_omeprazole,
    "Metoclopramide" to R.drawable.med_metoclopramide
)

internal fun showPrescriptionCatalogue(
    context: Context,
    photoSource: MedicinePhotoSource = SupabaseMedicinePhotos,
    previewFallback: MedicinePhotoSource? = null,
    selectName: (String) -> Unit
) {
    fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(8))
    }
    panel.addView(TextView(context).apply { setText(R.string.rx_catalog_note) })
    val isPreview = photoSource !== SupabaseMedicinePhotos || previewFallback != null
    val previewStatus = TextView(context).apply {
        setText(R.string.rx_photo_preview_loading)
        isVisible = isPreview
    }
    panel.addView(previewStatus)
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
    val inflater = LayoutInflater.from(context)
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.rx_common)
        .setView(ScrollView(context).apply { addView(panel) })
        .setNegativeButton(R.string.rx_close, null)
        .create()
    val activityJob = (context as? LifecycleOwner)?.lifecycleScope?.coroutineContext?.get(Job)
    val photoScope = CoroutineScope(SupervisorJob(activityJob) + Dispatchers.Main.immediate)
    var resultBindings = Job(photoScope.coroutineContext[Job])
    val thumbnails = mutableMapOf<String, Deferred<Bitmap?>>()
    var activeSource = photoSource
    var photos = emptyMap<String, MedicinePhoto>()
    dialog.setOnDismissListener { photoScope.cancel() }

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
        resultBindings.cancel()
        resultBindings = Job(photoScope.coroutineContext[Job])
        results.removeAllViews()
        if (matches.isEmpty()) results.addView(TextView(context).apply { setText(R.string.rx_no_matches) })
        matches.forEach { name ->
            val card = inflater.inflate(R.layout.item_prescription_catalogue_medication, results, false)
            val image = card.findViewById<ImageView>(R.id.catalogueMedicineImage)
            image.setImageResource(medicationImages.getValue(name))
            card.findViewById<TextView>(R.id.catalogueMedicineName).text = name
            card.findViewById<TextView>(R.id.catalogueMedicineCategory).text = medicationCategories
                .filterValues { name in it }.keys.joinToString(" • ") { context.getString(it) }
            card.setOnClickListener {
                selectName(name)
                dialog.dismiss()
            }
            results.addView(card)

            val photo = photos[name]
            card.findViewById<TextView>(R.id.catalogueMedicineExample).apply {
                isVisible = photo != null
                if (photo != null) text = context.getString(R.string.rx_photo_example, photo.example)
            }
            val attribution = card.findViewById<TextView>(R.id.catalogueMedicineAttribution)
            if (photo?.credit != null && photo.licence != null) {
                attribution.isVisible = true
                attribution.text = context.getString(R.string.rx_photo_credit, photo.credit, photo.licence)
                attribution.setOnClickListener { showPhotoAttribution(context, name, photo) }
            }
            val imageStatus = card.findViewById<TextView>(R.id.catalogueMedicineImageStatus)
            imageStatus.isVisible = isPreview
            val path = photo?.path ?: return@forEach
            val source = activeSource
            val thumbnail = thumbnails.getOrPut(path) {
                photoScope.async { photoResult { source.thumbnail(path) } }
            }
            photoScope.launch(resultBindings) {
                val bitmap = thumbnail.await() ?: return@launch
                if (dialog.isShowing && card.parent === results) {
                    image.setImageBitmap(bitmap)
                    imageStatus.setText(if (source === SupabaseMedicinePhotos) {
                        R.string.rx_photo_preview_remote_image
                    } else R.string.rx_photo_preview_local_image)
                }
            }
        }
    }

    groups.setOnCheckedStateChangeListener { _, _ -> updateResults() }
    search.doAfterTextChanged { updateResults() }
    updateResults()
    dialog.show()
    photoScope.launch {
        photos = photoResult { withTimeoutOrNull(8000) { photoSource.catalogue() } }.orEmpty()
        if (photos.isEmpty() && previewFallback != null) {
            activeSource = previewFallback
            photos = photoResult { previewFallback.catalogue() }.orEmpty()
        }
        if (dialog.isShowing) {
            previewStatus.setText(when {
                photos.isEmpty() -> R.string.rx_photo_preview_unavailable
                activeSource === SupabaseMedicinePhotos -> R.string.rx_photo_preview_remote
                previewFallback != null -> R.string.rx_photo_preview_fallback
                else -> R.string.rx_photo_preview_local
            })
            if (photos.isNotEmpty()) updateResults()
        }
    }
    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
}

private suspend fun <T> photoResult(load: suspend () -> T): T? = try {
    load()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private fun showPhotoAttribution(context: Context, name: String, photo: MedicinePhoto) {
    val message = listOfNotNull(
        context.getString(R.string.rx_photo_credit, photo.credit, photo.licence),
        context.getString(R.string.rx_photo_original),
        photo.sourceNote
    ).joinToString("\n\n")
    val details = MaterialAlertDialogBuilder(context)
        .setTitle(name)
        .setMessage(message)
        .setNegativeButton(R.string.rx_close, null)
    photo.sourceUrl?.let { url ->
        details.setPositiveButton(R.string.rx_photo_open_source) { _, _ -> openPhotoLink(context, url) }
    }
    photo.licenceUrl?.let { url ->
        details.setNeutralButton(R.string.rx_photo_open_licence) { _, _ -> openPhotoLink(context, url) }
    }
    details.show()
}

private fun openPhotoLink(context: Context, url: String) {
    val uri = Uri.parse(url)
    if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.rx_photo_link_unavailable, Toast.LENGTH_SHORT).show()
    }
}
