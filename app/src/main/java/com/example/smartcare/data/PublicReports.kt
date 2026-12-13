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
    val busiestHours: SafeBreakdown
) {
    /** True when there is nothing worth drawing yet (a new clinic, or a very quiet period). */
    val isEmpty: Boolean
        get() = !complaints.enough && !ageGroups.enough && !gender.enough && !busiestDays.enough &&
            !ratingEnough && visitsThisMonth.n == null && visitsLastMonth.n == null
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
            busiestHours = parseBreakdown(o["busiest_hours"])
        )
    }
}
