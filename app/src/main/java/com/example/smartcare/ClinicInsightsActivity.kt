package com.example.smartcare

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.ClinicInsightsRepository
import com.example.smartcare.data.ClinicStats
import com.example.smartcare.data.PublicReports
import com.example.smartcare.data.ReasonTrend
import com.example.smartcare.data.SafeBreakdown
import com.example.smartcare.data.Trend
import com.example.smartcare.ui.ApptKit
import com.example.smartcare.ui.BarListView
import com.example.smartcare.ui.CardKit
import com.example.smartcare.ui.DonutView
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Clinic Insights (Part B): anonymous, grouped clinic figures from get_public_clinic_stats()
 * and get_public_reason_trend(). Opens before login (role picker link) and from the patient
 * home tile. Diagnosis (illness) data is not shown here.
 *
 * Patient-first order: what is common right now (with a tip), the best time to come, then
 * the figures for the chosen period. Age and gender are last.
 */
class ClinicInsightsActivity : BaseActivity() {

    companion object {
        /** True when opened by a logged-in patient (home tile): shows the Book button. */
        const val EXTRA_CAN_BOOK = "can_book"
        private const val STATE_PERIOD = "period"
        private const val TOP_REASONS = 3
        private const val QUIET_DAYS = 2
        private const val QUIET_HOURS = 2
        val PERIODS = listOf(
            PublicReports.PERIOD_MONTH to R.string.insights_period_month,
            PublicReports.PERIOD_3_MONTHS to R.string.insights_period_3_months,
            PublicReports.PERIOD_YEAR to R.string.insights_period_year
        )
    }

    private lateinit var filterRow: LinearLayout
    private lateinit var progress: View
    private lateinit var list: LinearLayout
    private var period = PublicReports.PERIOD_3_MONTHS
    private var trend: ReasonTrend? = null   // fetched once; it does not depend on the period
    private var loading: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_clinic_insights)
        setupHeader(R.string.insights_title, R.string.insights_sub)
        filterRow = findViewById(R.id.filterRow)
        progress = findViewById(R.id.progress)
        list = findViewById(R.id.listContainer)
        period = savedInstanceState?.getString(STATE_PERIOD)?.takeIf { p -> PERIODS.any { it.first == p } }
            ?: PublicReports.PERIOD_3_MONTHS
        drawChips()
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PERIOD, period)
    }

    private fun drawChips() {
        filterRow.removeAllViews()
        PERIODS.forEachIndexed { i, (value, label) ->
            val chip = CardKit.filterChip(this, getString(label), value == period) {
                if (value != period) {
                    period = value
                    drawChips()
                    load()
                }
            }
            filterRow.addView(chip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { if (i > 0) marginStart = dp(8) })
        }
    }

    private fun load() {
        loading?.cancel()
        list.removeAllViews()
        progress.visibility = View.VISIBLE
        val asked = period
        loading = lifecycleScope.launch {
            // A failed trend only hides its card; it is tried again on the next load.
            val trendCall = if (trend == null) async { ClinicInsightsRepository.getReasonTrend().getOrNull() } else null
            val stats = ClinicInsightsRepository.getStats(asked)
            trendCall?.await()?.let { trend = it }
            if (asked == period) {
                stats.onSuccess { show(it) }.onFailure { showError() }
            }
            progress.visibility = View.GONE
        }
    }

    private fun show(s: ClinicStats) {
        list.removeAllViews()

        // 1. Most common right now (last 30 days, its own window)
        trend?.let { addCard(trendCard(it)) }

        if (s.isEmpty) {
            list.addView(ApptKit.emptyState(this, R.drawable.ic_sc_pulse,
                getString(R.string.insights_not_enough), getString(R.string.insights_not_enough_sub)))
            addCard(clinicCard(s))
            footer()
            return
        }

        // 2. Best time to come
        quietCard(s)?.let { addCard(it) }

        // 3. Common reasons for the chosen period (ranked)
        addCard(card(R.string.insights_reasons_heading).apply {
            if (!s.complaints.enough) addView(sub(getString(R.string.insights_section_not_enough)))
            else {
                val ranked = s.complaints.items.sortedWith(compareBy({ it.hidden }, { -(it.n ?: 0) }))
                addView(bars(ranked.map { g ->
                    BarListView.Row(complaintLabel(g.key), g.pct?.let { (it / (ranked.first().pct ?: 100.0)).toFloat() },
                        pctText(g.pct))
                }))
                if (s.complaintsApproximate) addView(sub(getString(R.string.insights_reasons_approx)))
            }
        })

        // 4. Busiest days and hours
        addCard(card(R.string.insights_days_heading).apply {
            if (!s.busiestDays.enough) addView(sub(getString(R.string.insights_section_not_enough)))
            else {
                val max = s.busiestDays.items.maxOf { it.pct ?: 0.0 }.coerceAtLeast(1.0)
                addView(bars(s.busiestDays.items.sortedBy { it.key.toIntOrNull() ?: 0 }.map { g ->
                    BarListView.Row(dayLabel(g.key), g.pct?.let { (it / max).toFloat() }, pctText(g.pct))
                }))
            }
        })
        addCard(card(R.string.insights_hours_heading).apply {
            val shown = s.busiestHours.items.filter { !it.hidden }.sortedBy { it.key.toIntOrNull() ?: 0 }
            if (!s.busiestHours.enough || shown.isEmpty()) addView(sub(getString(R.string.insights_section_not_enough)))
            else {
                val max = shown.maxOf { it.pct ?: 0.0 }.coerceAtLeast(1.0)
                addView(bars(shown.map { g -> BarListView.Row(hourLabel(g.key), g.pct?.let { (it / max).toFloat() }, pctText(g.pct)) }))
                if (s.busiestHours.items.any { it.hidden }) addView(sub(getString(R.string.insights_hours_other)))
            }
        })

        // 5. Completed visits: this month vs last month, or every month of a longer period
        addCard(card(R.string.insights_visits_heading).apply {
            if (s.period != PublicReports.PERIOD_MONTH && s.visitsByMonth.size > 1) {
                addView(stat(s.visitsInPeriod.n,
                    if (s.period == PublicReports.PERIOD_YEAR) R.string.insights_visits_year_total else R.string.insights_visits_3_months_total))
                addView(sub(getString(R.string.insights_visits_per_month)).apply { setPadding(0, dp(12), 0, dp(4)) })
                val max = s.visitsByMonth.maxOf { it.n ?: 0 }.coerceAtLeast(1)
                addView(bars(s.visitsByMonth.map { m ->
                    BarListView.Row(monthLabel(m.month), m.n?.let { it.toFloat() / max }, m.n?.toString() ?: getString(R.string.reports_small))
                }))
            } else {
                addView(LinearLayout(this@ClinicInsightsActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(stat(s.visitsThisMonth.n, R.string.insights_this_month), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    addView(stat(s.visitsLastMonth.n, R.string.insights_last_month), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                })
            }
        })

        // 6. Rating
        addCard(card(R.string.insights_rating_heading).apply {
            if (s.ratingEnough && s.ratingAverage != null && s.reviewCount != null) {
                addView(body(getString(R.string.insights_rating_value, s.ratingAverage, s.reviewCount)))
            } else {
                addView(sub(getString(R.string.reviews_not_enough_title)))
            }
            addView(CardKit.button(this@ClinicInsightsActivity, getString(R.string.insights_see_reviews), CardKit.ButtonStyle.OUTLINED) {
                startActivity(Intent(this@ClinicInsightsActivity, ReviewsActivity::class.java))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        })

        // 7. Clinic facts
        addCard(clinicCard(s))

        // 8. Age and gender (percentages only), last: useful to the clinic more than to a patient
        addCard(card(R.string.insights_more_heading).apply {
            addView(sub(getString(R.string.insights_age_heading)).apply { setPadding(0, 0, 0, dp(4)) })
            addView(donut(s.ageGroups, R.string.insights_age_heading, ::ageLabel))
            addView(sub(getString(R.string.insights_gender_heading)).apply { setPadding(0, dp(12), 0, dp(4)) })
            addView(donut(s.gender, R.string.insights_gender_heading, ::genderLabel))
        })

        footer()
    }

    private fun clinicCard(s: ClinicStats) = card(R.string.insights_clinic_heading).apply {
        s.clinicName?.let { addView(body(it, bold = true)) }
        s.address?.let { addView(sub(it)) }
        s.phone?.let { addView(sub(it)) }
        addView(sub(getString(R.string.insights_doctors, s.generalDoctors, s.specialistDoctors)))
    }

    /** Top reasons of the last 30 days with Up / Down / Steady, and a tip for the first one. */
    private fun trendCard(t: ReasonTrend) = card(R.string.insights_now_heading).apply {
        addView(sub(getString(R.string.insights_now_window, t.windowDays)).apply { setPadding(0, 0, 0, dp(6)) })
        val shown = t.shown.take(TOP_REASONS)
        if (!t.enough || shown.isEmpty()) {
            addView(sub(getString(R.string.insights_now_not_enough)))
            return@apply
        }
        shown.forEachIndexed { i, r ->
            val label = complaintLabel(r.key)
            val pct = pctText(r.pct)
            addView(LinearLayout(this@ClinicInsightsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
                addView(body(label, bold = i == 0).apply { if (i == 0) textSize = 16f },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(body(pct, bold = true).apply { setPadding(dp(8), 0, dp(8), 0) })
                r.trend?.let { addView(trendBadge(it)) }
                contentDescription = when (r.trend) {
                    Trend.UP -> getString(R.string.insights_trend_desc_up, label, pct, t.windowDays)
                    Trend.DOWN -> getString(R.string.insights_trend_desc_down, label, pct, t.windowDays)
                    Trend.SAME -> getString(R.string.insights_trend_desc_same, label, pct, t.windowDays)
                    null -> getString(R.string.insights_now_top, label, pct)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                for (c in 0 until childCount) getChildAt(c).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        if (t.anyHidden) addView(sub(getString(R.string.insights_now_hidden)))

        // Tip for the most common reason.
        addView(LinearLayout(this@ClinicInsightsActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@ClinicInsightsActivity, R.drawable.bg_chat_notice)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(body(getString(R.string.insights_tip_heading) + ": " + complaintLabel(shown.first().key), bold = true))
            addView(body(getString(tipFor(shown.first().key))).apply { setPadding(0, dp(4), 0, 0); textSize = 13f })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        addView(sub(getString(R.string.insights_now_note)).apply { setPadding(0, dp(8), 0, 0) })
    }

    private fun trendBadge(t: Trend) = TextView(this).apply {
        text = when (t) {
            Trend.UP -> "\u25B2 " + getString(R.string.insights_trend_up)
            Trend.DOWN -> "\u25BC " + getString(R.string.insights_trend_down)
            Trend.SAME -> "\u2013 " + getString(R.string.insights_trend_same)
        }
        textSize = 12f
        typeface = ResourcesCompat.getFont(this@ClinicInsightsActivity, R.font.figtree_semibold)
        setTextColor(if (t == Trend.UP) themeColor(R.attr.scMain) ?: ContextCompat.getColor(this@ClinicInsightsActivity, R.color.sky_main)
            else ContextCompat.getColor(this@ClinicInsightsActivity, R.color.ink_sub))
        minWidth = dp(64)
        gravity = Gravity.END
    }

    /** Quieter days and hours of the chosen period, with Book when a patient is logged in. Null when there is nothing to say. */
    private fun quietCard(s: ClinicStats): View? {
        val days = PublicReports.quietest(s.busiestDays, QUIET_DAYS)
        val hours = PublicReports.quietest(s.busiestHours, QUIET_HOURS)
        if (days.isEmpty() && hours.isEmpty()) return null
        return card(R.string.insights_quiet_heading).apply {
            if (days.isNotEmpty()) addView(body(getString(R.string.insights_quiet_days, days.joinToString(", ") { dayLabel(it) })))
            if (hours.isNotEmpty()) addView(body(getString(R.string.insights_quiet_hours, hours.joinToString(", ") { hourLabel(it) })))
            addView(sub(getString(R.string.insights_quiet_sub)).apply { setPadding(0, dp(4), 0, 0) })
            if (intent.getBooleanExtra(EXTRA_CAN_BOOK, false)) {
                addView(CardKit.button(this@ClinicInsightsActivity, getString(R.string.insights_quiet_book)) {
                    startActivity(Intent(this@ClinicInsightsActivity, PatientAppointmentsActivity::class.java))
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
            }
        }
    }

    private fun showError() {
        list.removeAllViews()
        list.addView(ApptKit.emptyState(this, R.drawable.ic_sc_loop,
            getString(R.string.insights_error_title), getString(R.string.clinic_error_generic)))
        list.addView(CardKit.button(this, getString(R.string.reviews_retry)) { load() })
    }

    private fun footer() {
        list.addView(sub(getString(R.string.insights_footer)).apply { setPadding(dp(4), dp(4), dp(4), 0) })
    }

    // ---------- labels ----------

    /** "2026-09" -> "Sep". */
    private fun monthLabel(yearMonth: String): String {
        val m = yearMonth.substringAfter('-').toIntOrNull()?.takeIf { it in 1..12 } ?: return yearMonth
        return DateFormatSymbols(Locale.ENGLISH).shortMonths[m - 1]
    }

    private fun pctText(pct: Double?) = if (pct == null) getString(R.string.reports_small)
        else getString(R.string.insights_pct, pct)

    private fun complaintLabel(code: String) = getString(when (code) {
        "FEVER" -> R.string.cat_FEVER
        "COUGH_FLU" -> R.string.cat_COUGH_FLU
        "HEADACHE" -> R.string.cat_HEADACHE
        "STOMACH" -> R.string.cat_STOMACH
        "CHEST_BREATHING" -> R.string.cat_CHEST_BREATHING
        "MUSCLE_JOINT" -> R.string.cat_MUSCLE_JOINT
        "SKIN" -> R.string.cat_SKIN
        "EYE_EAR" -> R.string.cat_EYE_EAR
        "URINARY" -> R.string.cat_URINARY
        "INJURY" -> R.string.cat_INJURY
        "CHECKUP" -> R.string.cat_CHECKUP
        else -> R.string.cat_OTHER
    })

    private fun tipFor(code: String) = when (code) {
        "FEVER" -> R.string.tip_FEVER
        "COUGH_FLU" -> R.string.tip_COUGH_FLU
        "HEADACHE" -> R.string.tip_HEADACHE
        "STOMACH" -> R.string.tip_STOMACH
        "CHEST_BREATHING" -> R.string.tip_CHEST_BREATHING
        "MUSCLE_JOINT" -> R.string.tip_MUSCLE_JOINT
        "SKIN" -> R.string.tip_SKIN
        "EYE_EAR" -> R.string.tip_EYE_EAR
        "URINARY" -> R.string.tip_URINARY
        "INJURY" -> R.string.tip_INJURY
        "CHECKUP" -> R.string.tip_CHECKUP
        else -> R.string.tip_OTHER
    }

    private fun ageLabel(key: String) = getString(when (key) {
        "0-12" -> R.string.age_0_12
        "13-17" -> R.string.age_13_17
        "18-39" -> R.string.age_18_39
        "40-59" -> R.string.age_40_59
        "60+" -> R.string.age_60
        else -> R.string.age_unknown
    })

    private fun genderLabel(key: String) = getString(when (key) {
        "FEMALE" -> R.string.ins_gender_female
        "MALE" -> R.string.ins_gender_male
        "OTHER" -> R.string.ins_gender_other
        else -> R.string.ins_gender_not_stated
    })

    /** ISO day (1 = Monday) to the phone's own day name. */
    private fun dayLabel(key: String): String {
        val iso = key.toIntOrNull() ?: return key
        return DateFormatSymbols.getInstance().weekdays[iso % 7 + 1]
    }

    /** "14" -> "2 PM" (or "14:00" on 24-hour phones' locale style). */
    private fun hourLabel(key: String): String {
        val hour = key.toIntOrNull() ?: return key
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0) }
        return SimpleDateFormat("h a", Locale.getDefault()).format(cal.time)
    }

    // ---------- views ----------

    private fun card(@StringRes heading: Int): LinearLayout = CardKit.card(this).apply {
        addView(TextView(this@ClinicInsightsActivity).apply {
            setText(heading)
            textSize = 15f
            typeface = ResourcesCompat.getFont(this@ClinicInsightsActivity, R.font.figtree_bold)
            setTextColor(ContextCompat.getColor(this@ClinicInsightsActivity, R.color.ink))
            setPadding(0, 0, 0, dp(8))
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        })
    }

    private fun body(text: String, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = 14f
        if (bold) typeface = ResourcesCompat.getFont(this@ClinicInsightsActivity, R.font.figtree_semibold)
        setTextColor(ContextCompat.getColor(this@ClinicInsightsActivity, R.color.ink))
    }

    private fun sub(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(ContextCompat.getColor(this@ClinicInsightsActivity, R.color.ink_sub))
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun stat(n: Int?, @StringRes label: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@ClinicInsightsActivity).apply {
            text = n?.toString() ?: getString(R.string.reports_small)
            textSize = 26f
            typeface = ResourcesCompat.getFont(this@ClinicInsightsActivity, R.font.figtree_bold)
            setTextColor(themeColor(R.attr.scMain) ?: ContextCompat.getColor(this@ClinicInsightsActivity, R.color.sky_main))
        })
        addView(sub(getString(label)))
    }

    private fun bars(rows: List<BarListView.Row>) = BarListView(this).apply {
        setRows(rows)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    /** Donut plus legend (colour square, name, percentage or "<5"). */
    private fun donut(b: SafeBreakdown, @StringRes title: Int, label: (String) -> String): View {
        if (!b.enough) return sub(getString(R.string.insights_section_not_enough))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val description = getString(title) + ": " + b.items.joinToString("; ") { "${label(it.key)} ${pctText(it.pct)}" }
        row.addView(DonutView(this).apply {
            setSlices(b.items.map { DonutView.Slice(it.pct) }, description)
        })
        val legend = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        b.items.forEachIndexed { i, g ->
            legend.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(3), 0, dp(3))
                addView(View(this@ClinicInsightsActivity).apply {
                    setBackgroundColor(if (g.hidden) ContextCompat.getColor(this@ClinicInsightsActivity, R.color.line)
                        else DonutView.color(this@ClinicInsightsActivity, i))
                }, LinearLayout.LayoutParams(dp(12), dp(12)))
                addView(body(label(g.key)).apply { setPadding(dp(8), 0, dp(8), 0) },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(sub(pctText(g.pct)))
            })
        }
        row.addView(legend, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    private fun addCard(card: View) {
        list.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
    }
}
