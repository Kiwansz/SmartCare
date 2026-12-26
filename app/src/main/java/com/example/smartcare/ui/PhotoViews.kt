package com.example.smartcare.ui

import android.graphics.Bitmap
import android.view.View
import android.widget.ImageView
import com.example.smartcare.data.PhotoStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A profile photo laid over initials (doctors), in a FrameLayout with both views the same size. */
object PhotoViews {

    /**
     * Shows [store]'s photo of [ownerId] in [image], over [initials]. With no photo ([version]
     * null), or until it has loaded, only the initials show. Safe to call again (e.g. on every
     * onResume): a photo that arrives late for an older call is not shown.
     */
    fun showOverInitials(
        image: ImageView, initials: View, scope: CoroutineScope,
        store: PhotoStore, ownerId: Int, version: String?,
    ) {
        val key = "${store.bucketId}/$ownerId@$version"
        image.tag = key
        store.cached(ownerId, version)?.let {
            reveal(image, initials, it)
            return
        }
        hide(image, initials, keepTag = true)
        if (version == null) return
        scope.launch {
            val photo = store.load(ownerId, version) ?: return@launch
            if (image.tag == key) reveal(image, initials, photo)
        }
    }

    /** Back to the initials only. */
    fun hide(image: ImageView, initials: View, keepTag: Boolean = false) {
        if (!keepTag) image.tag = null
        image.visibility = View.GONE
        initials.visibility = View.VISIBLE
    }

    private fun reveal(image: ImageView, initials: View, photo: Bitmap) {
        image.setImageDrawable(PatientAvatar.circle(image.context, photo))
        image.visibility = View.VISIBLE
        initials.visibility = View.INVISIBLE // its square background would show round the circle
    }
}
