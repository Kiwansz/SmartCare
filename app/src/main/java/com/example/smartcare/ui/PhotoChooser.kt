package com.example.smartcare.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.R
import com.example.smartcare.data.PhotoStore
import com.example.smartcare.util.PhotoShrink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The "Profile photo" choices, shared by the patient and doctor Profile screens: a dialog that
 * says who will see the photo ([whoSees]), the Android photo picker (no gallery permission is
 * needed), then shrinking and saving the photo, or removing it.
 *
 * Create it as a property of the activity, because it registers for the picker's result.
 * [busy] shows or hides the screen's progress; [finished] gets the message to show on success
 * (the screen then reloads) or the error.
 */
class PhotoChooser(
    private val activity: AppCompatActivity,
    private val store: PhotoStore,
    @param:StringRes private val whoSees: Int,
    private val busy: (Boolean) -> Unit,
    private val finished: (Result<Int>) -> Unit,
) {
    private var ownerId: Int? = null

    private val pick = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val id = ownerId
        if (uri != null && id != null) save(id, uri)
    }

    fun open(ownerId: Int, hasPhoto: Boolean) {
        this.ownerId = ownerId
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.photo_dialog_title)
            .setMessage(whoSees)
            .setNeutralButton(R.string.action_cancel, null)
        if (hasPhoto) {
            dialog.setPositiveButton(R.string.photo_choose_new) { _, _ -> choose() }
            dialog.setNegativeButton(R.string.photo_remove) { _, _ -> remove(ownerId) }
        } else {
            dialog.setPositiveButton(R.string.photo_choose) { _, _ -> choose() }
        }
        dialog.show()
    }

    private fun choose() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    private fun save(id: Int, uri: Uri) {
        busy(true)
        Toast.makeText(activity, R.string.photo_saving, Toast.LENGTH_SHORT).show()
        activity.lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { PhotoShrink.toJpeg(activity, uri) } }
                .mapCatching { jpeg -> store.upload(id, jpeg).getOrThrow() }
                .map { R.string.photo_saved }
            busy(false)
            finished(result)
        }
    }

    private fun remove(id: Int) {
        busy(true)
        activity.lifecycleScope.launch {
            val result = store.remove(id).map { R.string.photo_removed }
            busy(false)
            finished(result)
        }
    }
}
