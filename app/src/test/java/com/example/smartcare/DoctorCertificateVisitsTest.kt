package com.example.smartcare

import com.example.smartcare.data.DoctorCertificateVisit
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DoctorCertificateVisitsTest {
    private val older = DoctorCertificateVisit(1, "Fictional Patient A", LocalDateTime.of(2026, 12, 2, 9, 30), false)
    private val newer = DoctorCertificateVisit(2, "Fictional Patient B", LocalDateTime.of(2026, 12, 2, 16, 30), true)
    private val visits = listOf(older, newer)

    @Test
    fun newestVisitAppearsFirstEvenOnTheSameDate() {
        assertEquals(listOf(newer, older), visibleCertificateVisits(visits, "", CertificateVisitFilter.ALL))
    }

    @Test
    fun patientSearchIsTrimmedAndCaseInsensitive() {
        assertEquals(listOf(older), visibleCertificateVisits(visits, "  patient a  ", CertificateVisitFilter.ALL))
        assertTrue(visibleCertificateVisits(visits, "missing", CertificateVisitFilter.ALL).isEmpty())
    }

    @Test
    fun issuanceStatusSeparatesPendingAndIssuedAndCombinesWithSearch() {
        assertEquals(listOf(older), visibleCertificateVisits(visits, "", CertificateVisitFilter.PENDING))
        assertEquals(listOf(newer), visibleCertificateVisits(visits, "", CertificateVisitFilter.ISSUED))
        assertTrue(visibleCertificateVisits(visits, "patient a", CertificateVisitFilter.ISSUED).isEmpty())
    }
}
