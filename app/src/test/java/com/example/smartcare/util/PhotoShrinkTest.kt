package com.example.smartcare.util

import com.example.smartcare.data.DoctorPhotos
import com.example.smartcare.data.PatientPhotos
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoShrinkTest {

    @Test fun tallPhoto_middleSquare() = assertEquals(Triple(0, 500, 3000), PhotoShrink.centerSquare(3000, 4000))

    @Test fun widePhoto_middleSquare() = assertEquals(Triple(500, 0, 3000), PhotoShrink.centerSquare(4000, 3000))

    @Test fun squarePhoto_whole() = assertEquals(Triple(0, 0, 800), PhotoShrink.centerSquare(800, 800))

    @Test fun bigPhoto_readSmaller_butNotBelow512() {
        // 3000 short side: 3000/4 = 750 still >= 512, 3000/8 = 375 would be too small.
        assertEquals(4, PhotoShrink.sampleSize(4000, 3000))
        assertEquals(1, PhotoShrink.sampleSize(900, 700))
        assertEquals(1, PhotoShrink.sampleSize(300, 300))
    }

    @Test fun eachPerson_oneFile() {
        assertEquals("85.jpg", PatientPhotos.path(85))
        assertEquals("patient-photos", PatientPhotos.bucketId) // must match supabase/patient_photo.sql
        assertEquals("doctor-photos", DoctorPhotos.bucketId) // must match supabase/doctor_photo.sql
        assertEquals("7.jpg", DoctorPhotos.path(7))
    }
}
