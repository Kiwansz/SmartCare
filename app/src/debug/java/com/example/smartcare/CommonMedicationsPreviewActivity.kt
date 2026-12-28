package com.example.smartcare

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.example.smartcare.data.MedicinePhoto
import com.example.smartcare.data.MedicinePhotoSource
import com.example.smartcare.data.SupabaseMedicinePhotos
import com.example.smartcare.data.decodeMedicineThumbnail
import com.example.smartcare.data.medicinePhotos
import com.example.smartcare.data.validMedicinePhotoPath
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class CommonMedicationsPreviewActivity : AppCompatActivity() {
    private val localPhotos by lazy { LocalMedicinePhotos(assets) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(MaterialButton(context).apply {
                setText(R.string.preview_medicine_photos_local)
                setOnClickListener { showPicker(remote = false) }
            })
            addView(MaterialButton(context).apply {
                setText(R.string.preview_medicine_photos_remote)
                setOnClickListener { showPicker(remote = true) }
            })
        }
        setContentView(content)
        if (savedInstanceState == null) showPicker(remote = false)
    }

    private fun showPicker(remote: Boolean) {
        showPrescriptionCatalogue(
            this,
            photoSource = if (remote) SupabaseMedicinePhotos else localPhotos,
            previewFallback = localPhotos.takeIf { remote }
        ) { name ->
            Toast.makeText(this, name, Toast.LENGTH_SHORT).show()
        }
    }
}

private class LocalMedicinePhotos(private val assets: AssetManager) : MedicinePhotoSource {
    private val photoIO = Dispatchers.IO.limitedParallelism(3)

    override suspend fun catalogue(): Map<String, MedicinePhoto> = withContext(Dispatchers.IO) {
        val json = assets.open("medicine_photo_catalogue.json").bufferedReader().use { it.readText() }
        medicinePhotos(Json.decodeFromString<List<JsonObject>>(json))
    }

    override suspend fun thumbnail(path: String): Bitmap? {
        if (!validMedicinePhotoPath(path)) return null
        return withContext(photoIO) {
            assets.open("medicine-photos/$path").use(::decodeMedicineThumbnail)
        }
    }
}
