package com.example.smartcare.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import com.example.smartcare.R
import com.example.smartcare.data.PatientPhotos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * The picture beside each patient on the staff screens, so a card shows a face and not only a
 * name. A patient who uploaded a profile photo is shown with it. Everyone else gets a drawing:
 * it follows the patient's gender, and the patient number picks one of four, so the same patient
 * always gets the same drawing.
 */
object PatientAvatar {

    private val MALE = intArrayOf(
        R.drawable.avatar_patient_male_1, R.drawable.avatar_patient_male_2,
        R.drawable.avatar_patient_male_3, R.drawable.avatar_patient_male_4,
    )
    private val FEMALE = intArrayOf(
        R.drawable.avatar_patient_female_1, R.drawable.avatar_patient_female_2,
        R.drawable.avatar_patient_female_3, R.drawable.avatar_patient_female_4,
    )

    /** The picture for this patient; a plain outline when the gender is not recorded. */
    @DrawableRes
    fun drawable(gender: String?, patientId: Int): Int {
        val pictures = when (gender?.trim()?.uppercase(Locale.ROOT)) {
            "MALE", "M" -> MALE
            "FEMALE", "F" -> FEMALE
            else -> return R.drawable.avatar_patient_unknown
        }
        return pictures[Math.floorMod(patientId, pictures.size)]
    }

    /**
     * The picture on the left and [details] (name and lines) beside it, for the top of a card.
     * The drawing shows at once; if the patient has uploaded a photo ([photoVersion] not null) it
     * replaces the drawing when it has loaded.
     */
    fun row(
        ctx: Context, scope: CoroutineScope, gender: String?, patientId: Int, photoVersion: String?,
        sizeDp: Int, details: View,
    ): LinearLayout {
        val density = ctx.resources.displayMetrics.density
        val size = (sizeDp * density).toInt()
        val image = ImageView(ctx).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // decoration; the name is read out
        }
        show(image, scope, gender, patientId, photoVersion)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(image, LinearLayout.LayoutParams(size, size).apply { marginEnd = (14 * density).toInt() })
            addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /**
     * Puts the patient's picture in [image]: their photo if it is already loaded, else the
     * drawing, replaced by the photo once it has loaded. Safe to call again (e.g. on every
     * onResume): a photo that arrives late for an older call is not shown.
     */
    fun show(image: ImageView, scope: CoroutineScope, gender: String?, patientId: Int, photoVersion: String?) {
        val key = "$patientId@$photoVersion"
        image.tag = key
        PatientPhotos.cached(patientId, photoVersion)?.let {
            image.setImageDrawable(circle(image.context, it))
            return
        }
        image.setImageResource(drawable(gender, patientId))
        if (photoVersion == null) return
        scope.launch {
            val photo = PatientPhotos.load(patientId, photoVersion) ?: return@launch
            if (image.tag == key) image.setImageDrawable(circle(image.context, photo))
        }
    }

    /** A photo cut to a circle, like the drawings. */
    fun circle(ctx: Context, photo: Bitmap): Drawable =
        RoundedBitmapDrawableFactory.create(ctx.resources, photo).apply { isCircular = true }
}
