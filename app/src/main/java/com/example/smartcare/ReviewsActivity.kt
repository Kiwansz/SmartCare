package com.example.smartcare

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import com.example.smartcare.data.FeedbackRepository
import com.example.smartcare.data.FeedbackSummary
import com.example.smartcare.data.PublicComment
import com.example.smartcare.ui.ApptKit
import com.example.smartcare.ui.BarListView
import com.example.smartcare.ui.CardKit
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Public reviews (Part A): average rating, star bars and the latest approved comments.
 * Data comes from get_feedback_summary(), which never returns names or ids.
 * Works without logging in.
 */
class ReviewsActivity : BaseActivity() {

    private lateinit var progress: View
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_reviews)
        setupHeader(R.string.reviews_title, R.string.reviews_sub)
        progress = findViewById(R.id.progress)
        list = findViewById(R.id.listContainer)
        load()
    }

    private fun load() {
        list.removeAllViews()
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            FeedbackRepository.getSummary()
                .onSuccess { show(it) }
                .onFailure { showError() }
            progress.visibility = View.GONE
        }
    }

    private fun show(summary: FeedbackSummary) {
        list.removeAllViews()
        if (!summary.enough) {
            list.addView(ApptKit.emptyState(this, R.drawable.ic_sc_user,
                getString(R.string.reviews_not_enough_title), getString(R.string.reviews_not_enough_sub)))
            return
        }

        // Average and star bars
        val card = CardKit.card(this)
        card.addView(TextView(this).apply {
            text = String.format(Locale.getDefault(), "%.1f", summary.average ?: 0.0)
            textSize = 40f
            typeface = ResourcesCompat.getFont(this@ReviewsActivity, R.font.figtree_bold)
            setTextColor(ContextCompat.getColor(this@ReviewsActivity, R.color.ink))
        })
        card.addView(subText("${stars(Math.round(summary.average ?: 0.0).toInt())}  ${getString(R.string.reviews_average_of)}").apply {
            contentDescription = getString(R.string.reviews_rating_desc, Math.round(summary.average ?: 0.0).toInt())
        })
        card.addView(subText(resources.getQuantityString(R.plurals.reviews_count, summary.reviewCount, summary.reviewCount)))

        card.addView(heading(R.string.reviews_stars_heading))
        if (summary.stars.enough) {
            val max = summary.stars.items.maxOfOrNull { it.n ?: 0 }?.coerceAtLeast(1) ?: 1
            card.addView(BarListView(this).apply {
                setRows(summary.stars.items.map { g ->
                    val star = g.key.toIntOrNull() ?: 0
                    BarListView.Row(
                        label = if (star == 1) getString(R.string.reviews_star_label_one)
                                else getString(R.string.reviews_star_label, star),
                        fraction = g.n?.let { it.toFloat() / max },
                        value = g.n?.toString() ?: getString(R.string.reports_small)
                    )
                })
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        } else {
            card.addView(subText(getString(R.string.reviews_stars_not_enough)))
        }
        addCard(card)

        // Comments
        list.addView(heading(R.string.reviews_comments_heading).apply { setPadding(dp(4), dp(8), 0, dp(8)) })
        if (summary.comments.isEmpty()) {
            list.addView(subText(getString(R.string.reviews_no_comments)).apply { setPadding(dp(4), 0, 0, dp(12)) })
        } else {
            summary.comments.forEach { addCard(commentCard(it)) }
        }

        list.addView(subText(getString(R.string.reviews_footer)).apply { setPadding(dp(4), dp(8), dp(4), 0) })
    }

    private fun commentCard(c: PublicComment): LinearLayout = CardKit.card(this).apply {
        addView(TextView(this@ReviewsActivity).apply {
            text = stars(c.rating)
            contentDescription = getString(R.string.reviews_rating_desc, c.rating)
            textSize = 15f
            setTextColor(themeColor(R.attr.scMain) ?: ContextCompat.getColor(this@ReviewsActivity, R.color.sky_main))
        })
        addView(TextView(this@ReviewsActivity).apply {
            text = c.comment
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@ReviewsActivity, R.color.ink))
            setPadding(0, dp(4), 0, dp(4))
        })
        addView(subText(c.month))
    }

    private fun showError() {
        list.removeAllViews()
        list.addView(ApptKit.emptyState(this, R.drawable.ic_sc_loop,
            getString(R.string.reviews_error_title), getString(R.string.clinic_error_generic)))
        list.addView(CardKit.button(this, getString(R.string.reviews_retry)) { load() })
    }

    private fun stars(rating: Int): String {
        val r = rating.coerceIn(0, 5)
        return "★".repeat(r) + "☆".repeat(5 - r)
    }

    private fun heading(res: Int) = TextView(this).apply {
        setText(res)
        textSize = 15f
        typeface = ResourcesCompat.getFont(this@ReviewsActivity, R.font.figtree_bold)
        setTextColor(ContextCompat.getColor(this@ReviewsActivity, R.color.ink))
        setPadding(0, dp(14), 0, dp(6))
        isFocusable = true
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    private fun subText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(ContextCompat.getColor(this@ReviewsActivity, R.color.ink_sub))
    }

    private fun addCard(card: View) {
        list.addView(card, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) })
    }
}
