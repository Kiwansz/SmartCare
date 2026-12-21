package com.example.smartcare.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Profile photos kept in a private Supabase Storage bucket, one file per person, "<id>.jpg".
 * Only the owner can upload or remove theirs (the bucket's rules check it). The table's
 * photo_updated_at column is the photo's version: null means no photo, and it changes with
 * every upload, so a new photo is loaded again.
 */
open class PhotoStore(val bucketId: String, private val saveFunction: String) {

    fun path(ownerId: Int) = "$ownerId.jpg"

    private val bucket get() = SupabaseProvider.client.storage.from(bucketId)

    /** The owner saves [jpeg] as their photo. Returns the new version. */
    suspend fun upload(ownerId: Int, jpeg: ByteArray): Result<String?> = runCatching {
        bucket.upload(path(ownerId), jpeg) {
            upsert = true
            contentType = ContentType.Image.JPEG
        }
        save(true)
    }

    /** The owner removes their photo. The file goes first, so it is gone even if the second step fails. */
    suspend fun remove(ownerId: Int): Result<Unit> = runCatching {
        bucket.delete(path(ownerId))
        save(false)
        Unit
    }

    /**
     * The photo, or null when there is none ([version] null) or it cannot be loaded. Callers keep
     * showing the drawing or initials in that case.
     */
    suspend fun load(ownerId: Int, version: String?): Bitmap? {
        if (version.isNullOrBlank()) return null
        cached(ownerId, version)?.let { return it }
        val bitmap = runCatching {
            val bytes = bucket.downloadAuthenticated(path(ownerId))
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
        }.getOrNull() ?: return null
        cache.put(key(ownerId, version), bitmap)
        return bitmap
    }

    /** The photo if it was already loaded in this session (no waiting), else null. */
    fun cached(ownerId: Int, version: String?): Bitmap? =
        if (version.isNullOrBlank()) null else cache.get(key(ownerId, version))

    private fun key(ownerId: Int, version: String) = "$bucketId/$ownerId@$version"

    private suspend fun save(hasPhoto: Boolean): String? {
        val data = SupabaseProvider.client.postgrest
            .rpc(saveFunction, buildJsonObject { put("p_has_photo", hasPhoto) }).data
        return runCatching { Json.parseToJsonElement(data).jsonPrimitive.contentOrNull }.getOrNull()
    }

    private companion object {
        /** Photos already loaded in this session, for every store (about 8 MB at most). */
        val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }
}

/**
 * Patient photos (supabase/patient_photo.sql): the patient adds theirs on Profile; clinic staff
 * and doctors see it on the Patients screens.
 */
object PatientPhotos : PhotoStore("patient-photos", "set_my_photo")

/**
 * Doctor photos (supabase/doctor_photo.sql): the doctor adds theirs on their Profile; patients see
 * it on the Home "Next appointment" card.
 */
object DoctorPhotos : PhotoStore("doctor-photos", "set_my_doctor_photo") {

    /**
     * The doctor's photo version (doctor.photo_updated_at), or null when they have no photo or it
     * cannot be read (for example before doctor_photo.sql has been run).
     */
    suspend fun version(doctorId: Int): String? = runCatching {
        SupabaseProvider.client.postgrest.from("doctor")
            .select(Columns.list("photo_updated_at")) { filter { eq("doctor_id", doctorId) } }
            .decodeSingleOrNull<JsonObject>()
            ?.get("photo_updated_at")?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
