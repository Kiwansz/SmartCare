package com.example.smartcare.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.example.smartcare.BuildConfig
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.Storage
import io.github.jan.supabase.storage.storage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

internal interface MedicinePhotoSource {
    suspend fun catalogue(): Map<String, MedicinePhoto>
    suspend fun thumbnail(path: String): Bitmap?
}

internal data class MedicinePhoto(
    val path: String?,
    val example: String,
    val credit: String?,
    val licence: String?,
    val licenceUrl: String?,
    val sourceUrl: String?,
    val sourceNote: String?
)

private val medicinePhotoFilename = Regex("[a-z][a-z0-9_]{0,63}\\.jpg")

internal fun validMedicinePhotoPath(path: String) = medicinePhotoFilename.matches(path)

internal fun medicinePhotos(rows: List<JsonObject>): Map<String, MedicinePhoto> = rows.mapNotNull { row ->
    val name = row.optStr("medicine_name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    val example = row.optStr("example_note")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    name to MedicinePhoto(
        path = row.optStr("photo_path")?.takeIf(::validMedicinePhotoPath),
        example = example,
        credit = row.optStr("credit"),
        licence = row.optStr("licence"),
        licenceUrl = row.optStr("licence_url"),
        sourceUrl = row.optStr("source_url"),
        sourceNote = row.optStr("source_note")
    )
}.toMap()

internal object SupabaseMedicinePhotos : MedicinePhotoSource {
    // Use the existing public configuration without opening or refreshing an app session.
    private val client by lazy {
        createSupabaseClient(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY) {
            install(Postgrest)
            install(Storage)
        }
    }
    private val photoIO = Dispatchers.IO.limitedParallelism(3)
    private val cache = object : LruCache<String, Bitmap>(3 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    override suspend fun catalogue(): Map<String, MedicinePhoto> = withContext(Dispatchers.IO) {
        val rows = client.postgrest.from("medicine_photo_catalogue")
            .select(Columns.list(
                "medicine_name", "photo_path", "credit", "licence", "licence_url",
                "source_url", "example_note", "source_note"
            )) { limit(100) }
            .decodeList<JsonObject>()
        medicinePhotos(rows)
    }

    override suspend fun thumbnail(path: String): Bitmap? {
        if (!validMedicinePhotoPath(path)) return null
        cache.get(path)?.let { return it }
        return withContext(photoIO) {
            val publicUrl = client.storage.from("medicine-photos").publicUrl(path)
            val request = (URL(publicUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 5000
                readTimeout = 5000
            }
            try {
                if (request.responseCode != HttpURLConnection.HTTP_OK ||
                    request.contentLength > MAX_MEDICINE_PHOTO_BYTES) return@withContext null
                request.inputStream.use(::decodeMedicineThumbnail)?.also { cache.put(path, it) }
            } finally {
                request.disconnect()
            }
        }
    }
}

private const val MAX_MEDICINE_PHOTO_BYTES = 8 * 1024 * 1024
private const val MAX_MEDICINE_PHOTO_DIMENSION = 8192
private const val MAX_MEDICINE_THUMBNAIL_DIMENSION = 256

internal fun medicineThumbnailSampleSize(width: Int, height: Int): Int? {
    if (width !in 1..MAX_MEDICINE_PHOTO_DIMENSION || height !in 1..MAX_MEDICINE_PHOTO_DIMENSION) return null
    val longest = maxOf(width, height)
    var sample = 1
    while (longest > MAX_MEDICINE_THUMBNAIL_DIMENSION * sample) sample *= 2
    return sample
}

internal fun decodeMedicineThumbnail(input: InputStream): Bitmap? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count == -1) break
        if (output.size() + count > MAX_MEDICINE_PHOTO_BYTES) return null
        output.write(buffer, 0, count)
    }
    val bytes = output.toByteArray()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outMimeType != "image/jpeg") return null
    options.inSampleSize = medicineThumbnailSampleSize(options.outWidth, options.outHeight) ?: return null
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
}
