package com.example.smartcare.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicReportsTest {

    private fun json(s: String) = Json.parseToJsonElement(s)

    @Test
    fun `too few reviews gives the not-enough state`() {
        val s = PublicReports.parseFeedbackSummary(json("""{"enough": false}"""))
        assertFalse(s.enough)
        assertTrue(s.comments.isEmpty())
        assertNull(s.average)
    }

    @Test
    fun `summary keeps hidden star groups hidden`() {
        val s = PublicReports.parseFeedbackSummary(json("""
            {"enough": true, "average": 3.9, "review_count": 60,
             "stars": {"enough": true, "items": [
                {"key": "5", "n": 25, "pct": 41.7, "hidden": false},
                {"key": "2", "n": null, "pct": null, "hidden": true},
                {"key": "1", "n": 3, "pct": 5.0, "hidden": true}]},
             "comments": [
                {"rating": 4, "comment": "  Nurse was very helpful.  ", "month": "November 2026"},
                {"rating": 5, "comment": "   ", "month": "October 2026"}]}
        """))
        assertTrue(s.enough)
        assertEquals(3.9, s.average!!, 0.001)
        assertEquals(60, s.reviewCount)
        assertEquals(25, s.stars.items[0].n)
        assertNull(s.stars.items[1].n)
        // Even if a number slipped through, a hidden group never shows it.
        assertNull(s.stars.items[2].n)
        assertNull(s.stars.items[2].pct)
        assertEquals(listOf(PublicComment(4, "Nurse was very helpful.", "November 2026")), s.comments)
    }

    @Test
    fun `clinic stats are read safely`() {
        val s = PublicReports.parseClinicStats(json("""
            {"period": "3_MONTHS",
             "clinic": {"name": "SmartCare Clinic", "phone": "05-1234567", "address": ""},
             "doctors": {"general": 4, "specialist": 2},
             "visits": {"this_month": {"n": 12, "hidden": false}, "last_month": {"n": null, "hidden": true}},
             "complaints": {"enough": true, "approximate": true,
                "items": [{"key": "FEVER", "n": 14, "pct": 18.2, "hidden": false}]},
             "age_groups": {"enough": true, "items": [{"key": "13-17", "pct": null, "hidden": true}]},
             "gender": {"enough": false, "items": []},
             "rating": {"enough": true, "average": 3.8, "review_count": 42},
             "busiest_days": {"enough": true, "items": [{"key": "4", "n": 22, "pct": 23.7, "hidden": false}]},
             "busiest_hours": {"enough": true, "items": []}}
        """))
        assertEquals("SmartCare Clinic", s.clinicName)
        assertNull(s.address)
        assertEquals(4, s.generalDoctors)
        assertEquals(12, s.visitsThisMonth.n)
        assertNull(s.visitsLastMonth.n)
        assertTrue(s.complaintsApproximate)
        assertTrue(s.ageGroups.items[0].hidden)
        assertFalse(s.gender.enough)
        assertFalse(s.busiestHours.enough) // enough but no items
        assertEquals(42, s.reviewCount)
        assertFalse(s.isEmpty)
    }

    @Test
    fun `missing or broken data gives empty stats`() {
        val s = PublicReports.parseClinicStats(json("""{"unexpected": 1}"""))
        assertTrue(s.isEmpty)
        assertEquals(0, s.generalDoctors)
        assertFalse(PublicReports.parseBreakdown(json("""[]""")).enough)
    }
}
