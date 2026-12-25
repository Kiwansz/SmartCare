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
    fun `completed visits per month are read for the whole period`() {
        val s = PublicReports.parseClinicStats(json("""
            {"period": "YEAR",
             "visits": {"this_month": {"n": 14, "hidden": false}, "last_month": {"n": 36, "hidden": false},
                "period_total": {"n": 142, "hidden": false},
                "by_month": [{"month": "2026-01", "n": 0, "hidden": false},
                             {"month": "2026-02", "n": null, "hidden": true},
                             {"month": "bad", "n": 3, "hidden": false},
                             {"month": "2026-12", "n": 14, "hidden": false}]}}
        """))
        assertEquals(listOf(MonthCount("2026-01", 0), MonthCount("2026-02", null), MonthCount("2026-12", 14)), s.visitsByMonth)
        assertEquals(142, s.visitsInPeriod.n)
    }

    @Test
    fun `an older server without the monthly figures still works`() {
        val s = PublicReports.parseClinicStats(json("""{"period": "YEAR", "visits": {"this_month": {"n": 9, "hidden": false}}}"""))
        assertTrue(s.visitsByMonth.isEmpty())
        assertNull(s.visitsInPeriod.n)
        assertEquals(9, s.visitsThisMonth.n)
    }

    @Test
    fun `missing or broken data gives empty stats`() {
        val s = PublicReports.parseClinicStats(json("""{"unexpected": 1}"""))
        assertTrue(s.isEmpty)
        assertEquals(0, s.generalDoctors)
        assertFalse(PublicReports.parseBreakdown(json("""[]""")).enough)
    }

    // ---------- Most common right now ----------

    @Test
    fun `trend shows only visible reasons, most common first, with their direction`() {
        val t = PublicReports.parseReasonTrend(json("""
            {"enough": true, "window_days": 30, "items": [
               {"key": "COUGH_FLU", "pct": 21.7, "trend": "DOWN", "hidden": false},
               {"key": "FEVER", "pct": 43.5, "trend": "UP", "hidden": false},
               {"key": "SKIN", "pct": null, "trend": null, "hidden": true},
               {"key": "STOMACH", "pct": 25.0, "trend": "SAME", "hidden": false},
               {"key": "INJURY", "pct": null, "trend": null, "hidden": true}]}
        """))
        assertTrue(t.enough)
        assertEquals(30, t.windowDays)
        assertEquals(listOf("FEVER", "STOMACH", "COUGH_FLU"), t.shown.map { it.key })
        assertEquals(listOf(Trend.UP, Trend.SAME, Trend.DOWN), t.shown.map { it.trend })
        assertTrue(t.anyHidden)
    }

    @Test
    fun `a hidden reason never carries a number or a direction`() {
        val t = PublicReports.parseReasonTrend(json("""
            {"enough": true, "window_days": 60, "items": [
               {"key": "FEVER", "pct": 50.0, "trend": "UP", "hidden": false},
               {"key": "SKIN", "pct": 4.0, "trend": "UP", "hidden": true}]}
        """))
        val skin = t.items.first { it.key == "SKIN" }
        assertNull(skin.pct)
        assertNull(skin.trend)
        assertEquals(listOf("FEVER"), t.shown.map { it.key })
        assertEquals(60, t.windowDays)
    }

    @Test
    fun `no trend when the earlier window was too small, and not-enough states`() {
        val noTrend = PublicReports.parseReasonTrend(json("""
            {"enough": true, "window_days": 90, "items": [{"key": "FEVER", "pct": 40.0, "trend": null, "hidden": false}]}
        """))
        assertNull(noTrend.shown.single().trend)

        assertFalse(PublicReports.parseReasonTrend(json("""{"enough": false, "window_days": 90}""")).enough)
        assertFalse(PublicReports.parseReasonTrend(null).enough)
        // Everything hidden: nothing to show, so treated as not enough.
        assertFalse(PublicReports.parseReasonTrend(json("""
            {"enough": true, "window_days": 30, "items": [{"key": "FEVER", "pct": null, "hidden": true}]}
        """)).enough)
    }

    // ---------- Best time to come ----------

    private fun breakdown(vararg items: SafeGroup) = SafeBreakdown(true, items.toList())
    private fun g(key: String, pct: Double?) = SafeGroup(key, if (pct == null) null else 1, pct, pct == null)

    @Test
    fun `quietest picks the smallest shown groups, in day order`() {
        val days = breakdown(g("1", 25.0), g("2", 12.0), g("3", 20.0), g("4", 19.0), g("5", 14.0), g("6", 13.0))
        // Tuesday (12%) and Saturday (13%), listed Monday first.
        assertEquals(listOf("2", "6"), PublicReports.quietest(days, 2))
    }

    @Test
    fun `quietest never suggests a hidden hour such as a one-off 3 AM slot`() {
        val hours = breakdown(g("3", null), g("9", 18.6), g("10", 35.7), g("11", 20.2), g("12", null),
            g("14", 11.6), g("15", 8.5), g("16", 4.7), g("17", null))
        assertEquals(listOf("15", "16"), PublicReports.quietest(hours, 2))
    }

    @Test
    fun `quietest says nothing without enough data or without a real choice`() {
        assertTrue(PublicReports.quietest(SafeBreakdown.EMPTY, 2).isEmpty())
        assertTrue(PublicReports.quietest(breakdown(g("9", 60.0), g("10", 40.0)), 2).isEmpty())
        assertTrue(PublicReports.quietest(breakdown(g("9", 60.0), g("10", 40.0), g("11", null)), 2).isEmpty())
    }
}
