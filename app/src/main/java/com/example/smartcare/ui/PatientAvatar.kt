package com.example.smartcare.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.DrawableRes
import com.example.smartcare.R
import java.util.Locale

/**
 * A drawn picture for each patient on the staff screens, so a card shows a face and not only a
 * name. These are drawings, not photos: the app holds no patient photos. The picture follows the
 * patient's gender, and the patient number picks one of four, so the same patient always gets
 * the same picture.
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

    /** The picture on the left and [details] (name and lines) beside it, for the top of a card. */
    fun row(ctx: Context, gender: String?, patientId: Int, sizeDp: Int, details: View): LinearLayout {
        val density = ctx.resources.displayMetrics.density
        val size = (sizeDp * density).toInt()
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(ctx).apply {
                setImageResource(drawable(gender, patientId))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO // decoration; the name is read out
            }, LinearLayout.LayoutParams(size, size).apply { marginEnd = (14 * density).toInt() })
            addView(details, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }
}
