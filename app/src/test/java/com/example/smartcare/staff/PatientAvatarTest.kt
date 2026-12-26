package com.example.smartcare.staff

import com.example.smartcare.R
import com.example.smartcare.ui.PatientAvatar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PatientAvatarTest {

    private val male = setOf(
        R.drawable.avatar_patient_male_1, R.drawable.avatar_patient_male_2,
        R.drawable.avatar_patient_male_3, R.drawable.avatar_patient_male_4,
    )
    private val female = setOf(
        R.drawable.avatar_patient_female_1, R.drawable.avatar_patient_female_2,
        R.drawable.avatar_patient_female_3, R.drawable.avatar_patient_female_4,
    )

    @Test fun maleAndFemale_getTheirOwnPictures() {
        (1..20).forEach { id ->
            assertTrue(PatientAvatar.drawable("MALE", id) in male)
            assertTrue(PatientAvatar.drawable("FEMALE", id) in female)
        }
    }

    @Test fun samePatient_alwaysSamePicture() =
        assertEquals(PatientAvatar.drawable("FEMALE", 85), PatientAvatar.drawable("FEMALE", 85))

    @Test fun fourPatientsInARow_allDifferent() {
        assertEquals(4, (10..13).map { PatientAvatar.drawable("MALE", it) }.toSet().size)
        assertEquals(4, (10..13).map { PatientAvatar.drawable("FEMALE", it) }.toSet().size)
    }

    @Test fun genderWrittenDifferently_stillWorks() {
        assertTrue(PatientAvatar.drawable("female", 3) in female)
        assertTrue(PatientAvatar.drawable(" Male ", 3) in male)
        assertTrue(PatientAvatar.drawable("F", 3) in female)
    }

    @Test fun noGender_plainOutline() {
        assertEquals(R.drawable.avatar_patient_unknown, PatientAvatar.drawable(null, 5))
        assertEquals(R.drawable.avatar_patient_unknown, PatientAvatar.drawable("", 5))
        assertEquals(R.drawable.avatar_patient_unknown, PatientAvatar.drawable("OTHER", 5))
    }

    @Test fun oddPatientNumber_noCrash() =
        assertTrue(PatientAvatar.drawable("MALE", -7) in male)
}
