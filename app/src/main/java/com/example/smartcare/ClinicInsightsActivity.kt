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
import com.example.smartcare.data.SafeBreakdown
import com.example.smartcare.ui.ApptKit
import com.example.smartcare.ui.BarListView
import com.example.smartcare.ui.CardKit
import com.example.smartcare.ui.DonutView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Clinic Insights (Part B): anonymous, grouped clinic figures from get_public_clinic_stats().
 * Opens before login (role picker link) and from the patient home tile.
 * Diagnosis (illness) data is not shown here.
 */
class ClinicInsightsActivity : BaseActivity() {

    private companion object {
        const val STATE_PERIOD = "period"
        val PERIODS = listOf(
            PublicReports.PERIOD_MONTH to R.string.insights_period_month,
            PublicReports.PERIOD_3_MONTHS to R.string.insights_period_3_months,
            PublicReports.PERIOD_YEAR to R.string.insights_period_year
        )
    }

    private lateinit var filterRow: LinearLayout
    private lateinit var progress: View
    private lateinit var list: LinearLayout
    private var period = PublicReports.PERIOD_MONTH
    private var loading: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_clinic_insights)
        setupHeader(R.string.insights_title, R.string.insights_sub)
        filterRow = findViewById(R.id.filterRow)
        progress = findViewById(R.id.progress)
        list = findViewById(R.id.listContainer)
        period = savedInstanceState?.getString(STATE_PERIOD)?.takeIf { p -> PERIODS.any { it.first == p } }
            ?: PublicReports.PERIOD_MONTH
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
            ClinicInsightsRepository.getStats(asked)
                .onSuccess { if (asked == period) show(it) }
                .onFailure { if (asked == period) showError() }
            progress.visibility = View.GONE
        }
    }

    private fun show(s: ClinicStats) {
        list.removeAllViews()

        // 1. Clinic facts
        addCard(card(R.string.insights_clinic_heading).apply {
            s.clinicName?.let { addView(body(it, bold = true)) }
            s.address?.let { addView(sub(it)) }
            s.phone?.let { addView(sub(it)) }
            addView(sub(getString(R.string.insights_doctors, s.generalDoctors, s.specialistDoctors)))
        })

        if (s.isEmpty) {
            list.addView(ApptKit.emptyState(this, R.drawable.ic_sc_pulse,
                getString(R.string.insights_not_enough), getString(R.string.insights_not_enough_sub)))
            footer()
            return
        }

        // 2. Visits this month vs last month
        addCard(card(R.string.insights_visits_heading).apply {
            addView(LinearLayout(this@ClinicInsightsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(stat(s.visitsThisMonth.n, R.string.insights_this_month), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(stat(s.visitsLastMonth.n, R.string.insights_last_month), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        })

        // 3. Common reasons (ranked)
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

        // 4 and 5. Age and gender donuts (percentages only)
        addCard(card(R.string.insights_age_heading).apply { addView(donut(s.ageGroups, R.string.insights_age_heading, ::ageLabel)) })
        addCard(card(R.string.insights_gender_heading).apply { addView(donut(s.gender, R.string.insights_gender_heading, ::genderLabel)) })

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

        // 7. Busiest days and hours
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

        footer()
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
