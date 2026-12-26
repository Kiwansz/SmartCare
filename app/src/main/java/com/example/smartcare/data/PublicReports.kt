package com.example.smartcare.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// Public, anonymous report data: the reviews summary (get_feedback_summary) and Clinic
// Insights (get_public_clinic_stats). The database already hides groups under 5; these
// classes only read what it returns. Parsing is pure, so it is unit tested.

/** One group of a breakdown. [n] and [pct] are null when the group is hidden (under 5). */
data class SafeGroup(val key: String, val n: Int?, val pct: Double?, val hidden: Boolean)

/** A breakdown that is safe to show. [enough] = false means "not enough data yet". */
data class SafeBreakdown(val enough: Boolean, val items: List<SafeGroup>) {
    companion object {
        val EMPTY = SafeBreakdown(false, emptyList())
    }
}

data class PublicComment(val rating: Int, val comment: String, val month: String)

data class FeedbackSummary(
    val enough: Boolean,
    val average: Double?,
    val reviewCount: Int,
    val stars: SafeBreakdown,
    val comments: List<PublicComment>
)

/** A single count on a public screen: null when it is under 5. */
data class SmallCount(val n: Int?)

/** Completed visits in one calendar month ("2026-09"). [n] is null when hidden (1-4). */
data class MonthCount(val month: String, val n: Int?)

data class ClinicStats(
    val period: String,
    val clinicName: String?,
    val address: String?,
    val phone: String?,
    val generalDoctors: Int,
    val specialistDoctors: Int,
    val visitsThisMonth: SmallCount,
    val visitsLastMonth: SmallCount,
    val complaints: SafeBreakdown,
    val complaintsApproximate: Boolean,
    val ageGroups: SafeBreakdown,
    val gender: SafeBreakdown,
    val ratingEnough: Boolean,
    val ratingAverage: Double?,
    val reviewCount: Int?,
    val busiestDays: SafeBreakdown,
    val busiestHours: SafeBreakdown,
    /** Each month of the period, oldest first (January to now for "This year"). Empty from an older server. */
    val visitsByMonth: List<MonthCount> = emptyList(),
    val visitsInPeriod: SmallCount = SmallCount(null)
) {
    /** True when there is nothing worth drawing yet (a new clinic, or a very quiet period). */
    val isEmpty: Boolean
        get() = !complaints.enough && !ageGroups.enough && !gender.enough && !busiestDays.enough &&
            !ratingEnough && visitsThisMonth.n == null && visitsLastMonth.n == null
}

/** How a reason's share changed against the window before. Null when it cannot be said. */
enum class Trend { UP, DOWN, SAME }

/** One reason for visit in the "Most common right now" card. [pct] is null when hidden. */
data class TrendReason(val key: String, val pct: Double?, val hidden: Boolean, val trend: Trend?)

/** get_public_reason_trend(): the last [windowDays] days (30, or 60/90 when quiet), ranked. */
data class ReasonTrend(val enough: Boolean, val windowDays: Int, val items: List<TrendReason>) {
    /** The reasons that may be shown, most common first. */
    val shown: List<TrendReason> get() = items.filter { !it.hidden && it.pct != null }.sortedByDescending { it.pct }
    val anyHidden: Boolean get() = items.any { it.hidden }

    companion object {
        val EMPTY = ReasonTrend(false, 30, emptyList())
    }
}

object PublicReports {

    /** The periods Clinic Insights offers, as get_public_clinic_stats expects them. */
    const val PERIOD_MONTH = "MONTH"
    const val PERIOD_3_MONTHS = "3_MONTHS"
    const val PERIOD_YEAR = "YEAR"

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun JsonObject.dbl(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

    fun parseBreakdown(element: JsonElement?): SafeBreakdown {
        val o = element.obj() ?: return SafeBreakdown.EMPTY
        val items = (o["items"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { item ->
            val hidden = item.bool("hidden")
            SafeGroup(
                key = item.optStr("key").orEmpty(),
                n = if (hidden) null else item.optInt("n"),
                pct = if (hidden) null else item.dbl("pct"),
                hidden = hidden
            )
        }
        return SafeBreakdown(o.bool("enough") && items.isNotEmpty(), items)
    }

    fun parseFeedbackSummary(element: JsonElement?): FeedbackSummary {
        val o = element.obj()
        if (o == null || !o.bool("enough")) {
            return FeedbackSummary(false, null, 0, SafeBreakdown.EMPTY, emptyList())
        }
        val comments = (o["comments"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { c ->
            val text = c.optStr("comment")?.trim().orEmpty()
            if (text.isEmpty()) null
            else PublicComment(c.optInt("rating") ?: 0, text, c.optStr("month").orEmpty())
        }
        return FeedbackSummary(
            enough = true,
            average = o.dbl("average"),
            reviewCount = o.optInt("review_count") ?: 0,
            stars = parseBreakdown(o["stars"]),
            comments = comments
        )
    }

    private fun small(element: JsonElement?): SmallCount {
        val o = element.obj() ?: return SmallCount(null)
        return SmallCount(if (o.bool("hidden")) null else o.optInt("n"))
    }

    fun parseReasonTrend(element: JsonElement?): ReasonTrend {
        val o = element.obj() ?: return ReasonTrend.EMPTY
        val days = o.optInt("window_days") ?: 30
        if (!o.bool("enough")) return ReasonTrend(false, days, emptyList())
        val items = (o["items"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.map { item ->
            val hidden = item.bool("hidden")
            TrendReason(
                key = item.optStr("key").orEmpty(),
                pct = if (hidden) null else item.dbl("pct"),
                hidden = hidden,
                trend = if (hidden) null else when (item.optStr("trend")) {
                    "UP" -> Trend.UP
                    "DOWN" -> Trend.DOWN
                    "SAME" -> Trend.SAME
                    else -> null
                }
            )
        }
        return ReasonTrend(items.any { !it.hidden && it.pct != null }, days, items)
    }

    /**
     * The quietest [limit] keys of a busiest-days or busiest-hours breakdown, in their
     * natural order (Monday first, morning first). Only shown groups count: a hidden one
     * (under 5) is often an hour the clinic seldom opens, such as a one-off test slot at
     * 3 AM, so suggesting it would send patients to a closed clinic. Empty when there is
     * not enough data, or when every shown group would be "quiet" (nothing to choose).
     */
    fun quietest(b: SafeBreakdown, limit: Int): List<String> {
        val shown = b.items.filter { !it.hidden && it.pct != null }
        if (!b.enough || shown.size <= limit) return emptyList()
        return shown
            .sortedWith(compareBy({ it.pct }, { it.key.toIntOrNull() ?: 0 }))
            .take(limit)
            .map { it.key }
            .sortedBy { it.toIntOrNull() ?: 0 }
    }

    fun parseClinicStats(element: JsonElement?): ClinicStats {
        val o = element.obj() ?: JsonObject(emptyMap())
        val clinic = o["clinic"].obj()
        val doctors = o["doctors"].obj()
        val visits = o["visits"].obj()
        val rating = o["rating"].obj()
        val complaints = o["complaints"].obj()
        return ClinicStats(
            period = o.optStr("period").orEmpty(),
            clinicName = clinic?.optStr("name")?.takeIf { it.isNotBlank() },
            address = clinic?.optStr("address")?.takeIf { it.isNotBlank() },
            phone = clinic?.optStr("phone")?.takeIf { it.isNotBlank() },
            generalDoctors = doctors?.optInt("general") ?: 0,
            specialistDoctors = doctors?.optInt("specialist") ?: 0,
            visitsThisMonth = small(visits?.get("this_month")),
            visitsLastMonth = small(visits?.get("last_month")),
            complaints = parseBreakdown(complaints),
            complaintsApproximate = complaints?.bool("approximate") ?: false,
            ageGroups = parseBreakdown(o["age_groups"]),
            gender = parseBreakdown(o["gender"]),
            ratingEnough = rating?.bool("enough") ?: false,
            ratingAverage = rating?.dbl("average"),
            reviewCount = rating?.optInt("review_count"),
            busiestDays = parseBreakdown(o["busiest_days"]),
            busiestHours = parseBreakdown(o["busiest_hours"]),
            visitsByMonth = (visits?.get("by_month") as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { m ->
                val month = m.optStr("month")?.takeIf { Regex("\\d{4}-\\d{2}").matches(it) } ?: return@mapNotNull null
                MonthCount(month, small(m).n)
            },
            visitsInPeriod = small(visits?.get("period_total"))
        )
    }
}
