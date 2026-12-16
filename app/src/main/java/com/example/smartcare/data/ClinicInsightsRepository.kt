package com.example.smartcare.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Clinic Insights (public): anonymous, grouped figures. Works with the anon key, before login. */
object ClinicInsightsRepository {

    /** [period] is one of PublicReports.PERIOD_MONTH, PERIOD_3_MONTHS, PERIOD_YEAR. */
    suspend fun getStats(period: String): Result<ClinicStats> = runCatching {
        PublicReports.parseClinicStats(
            rpcCall("get_public_clinic_stats", buildJsonObject { put("p_period", period) })
        )
    }

    /** Reasons for visit in the last 30 days and whether each is going up or down. */
    suspend fun getReasonTrend(): Result<ReasonTrend> = runCatching {
        PublicReports.parseReasonTrend(rpcCall("get_public_reason_trend"))
    }
}
