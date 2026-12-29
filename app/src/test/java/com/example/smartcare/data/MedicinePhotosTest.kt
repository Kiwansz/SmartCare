package com.example.smartcare.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MedicinePhotosTest {
    @Test
    fun onlySimpleJpegObjectNamesAreAccepted() {
        assertTrue(validMedicinePhotoPath("mefenamic_acid.jpg"))
        assertTrue(validMedicinePhotoPath("photo2.jpg"))
        listOf("../a.jpg", "a/b.jpg", "a\\b.jpg", "%2e%2e%2fa.jpg", "https://x/a.jpg",
            "a.jpg?x=1", "a.jpg#fragment", "a.jpg\n", "a.png", "a".repeat(65) + ".jpg").forEach {
            assertFalse(it, validMedicinePhotoPath(it))
        }
    }

    @Test
    fun nullableOrInvalidPathsKeepExampleMetadata() {
        val rows = Json.decodeFromString<List<JsonObject>>(
            """[
                {"medicine_name":"Mefenamic acid", "photo_path":null, "example_note":"Packaging only"},
                {"medicine_name":"Bromhexine", "photo_path":"../bromhexine.jpg", "example_note":"Oral tablets"},
                {"medicine_name":"Loratadine", "photo_path":"loratadine.jpg", "example_note":"10 mg tablets",
                 "credit":"Malcolm Koo (Mk2010)", "licence":"CC BY-SA 4.0", "source_note":"Licence discrepancy"}
            ]"""
        )
        val photos = medicinePhotos(rows)
        assertNull(photos.getValue("Mefenamic acid").path)
        assertEquals("Packaging only", photos.getValue("Mefenamic acid").example)
        assertNull(photos.getValue("Bromhexine").path)
        assertEquals("loratadine.jpg", photos.getValue("Loratadine").path)
        assertEquals("CC BY-SA 4.0", photos.getValue("Loratadine").licence)
        assertEquals("Licence discrepancy", photos.getValue("Loratadine").sourceNote)
    }

    @Test
    fun thumbnailUsesPowerOfTwoSamplingAndRejectsInvalidDimensions() {
        assertEquals(1, medicineThumbnailSampleSize(256, 192))
        assertEquals(2, medicineThumbnailSampleSize(193, 257))
        assertEquals(32, medicineThumbnailSampleSize(4160, 3120))
        assertNull(medicineThumbnailSampleSize(8193, 200))
        assertNull(medicineThumbnailSampleSize(0, 200))
    }
}
