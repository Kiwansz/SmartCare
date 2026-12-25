package com.example.smartcare.chat

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.smartcare.R
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlin.math.min

/** Everything the list can ask the screen (and the ViewModel) to do. */
interface ChatListener {
    fun onChip(chip: ChipOption)
    fun onDoctor(item: DoctorsItem, doctor: DoctorOption)
    fun onAppointment(item: AppointmentsItem, appointment: ApptOption)
    fun onConfirmCard(item: ConfirmItem, confirm: Boolean)
    fun onRetry(item: ErrorItem)
    fun onOpenMyAppointments()
    fun onOpenMyRecords()
    fun onCall(number: String)
}

class ChatAdapter(private val listener: ChatListener) : ListAdapter<ChatItem, ChatAdapter.Holder>(DIFF) {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        var animators: List<ValueAnimator> = emptyList()
    }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int) = getItem(position).id

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is DayItem -> R.layout.item_chat_day
        is UserItem -> R.layout.item_chat_user
        is BotItem -> R.layout.item_chat_bot
        is ChipsItem -> R.layout.item_chat_chips
        is DoctorsItem, is AppointmentsItem -> R.layout.item_chat_options
        is ConfirmItem -> R.layout.item_chat_confirm
        is RecordItem -> R.layout.item_chat_record
        is SuccessItem -> R.layout.item_chat_success
        is NoticeItem -> R.layout.item_chat_notice
        is SafetyItem -> R.layout.item_chat_safety
        is ErrorItem -> R.layout.item_chat_error
        TypingItem -> R.layout.item_chat_typing
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(viewType, parent, false)
        val width = parent.resources.displayMetrics.widthPixels
        val bubbleMax = (width * 0.76).toInt()
        view.findViewById<TextView>(R.id.chatText)?.maxWidth = bubbleMax
        view.findViewById<View>(R.id.chatCard)?.let { it.layoutParams.width = cardWidth(parent) }
        return Holder(view)
    }

    private fun cardWidth(parent: View): Int {
        val d = parent.resources.displayMetrics
        return min((d.widthPixels * 0.84).toInt(), (380 * d.density).toInt())
    }

    override fun onViewRecycled(holder: Holder) {
        holder.animators.forEach { it.cancel() }
        holder.animators = emptyList()
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val v = holder.itemView
        when (val item = getItem(position)) {
            is DayItem -> v.findViewById<TextView>(R.id.chatDay).text = item.label
            is UserItem -> {
                v.findViewById<TextView>(R.id.chatText).text = item.text
                v.findViewById<TextView>(R.id.chatTime).text = item.time
            }
            is BotItem -> v.findViewById<TextView>(R.id.chatText).text = withBold(item.text, item.bold)
            is NoticeItem -> v.findViewById<TextView>(R.id.chatText).text = item.text
            is ChipsItem -> bindChips(v as ChipGroup, item)
            is DoctorsItem -> bindOptions(v as LinearLayout, item.active, item.doctors.map { d ->
                Option(R.drawable.ic_sc_user, d.name, slotsText(v, d)) { listener.onDoctor(item, d) }
            })
            is AppointmentsItem -> bindOptions(v as LinearLayout, item.active, item.appointments.map { a ->
                Option(
                    R.drawable.ic_sc_calendar,
                    "${ChatEngine.dayShort(a.start.toLocalDate())}, ${ChatEngine.time(a.start)}",
                    a.doctorName,
                ) { listener.onAppointment(item, a) }
            })
            is ConfirmItem -> bindConfirm(v, item)
            is RecordItem -> bindRecord(v, item)
            is SuccessItem -> bindSuccess(v, item)
            is SafetyItem -> bindSafety(v, item)
            is ErrorItem -> {
                v.findViewById<TextView>(R.id.errorTitle).text = item.title
                v.findViewById<TextView>(R.id.errorText).text = item.text
                v.findViewById<Button>(R.id.errorRetry).apply {
                    isEnabled = item.active
                    alpha = if (item.active) 1f else 0.45f
                    setOnClickListener { listener.onRetry(item) }
                }
            }
            TypingItem -> holder.animators = startTyping(v)
        }
    }

    private fun withBold(text: String, bold: String?): CharSequence {
        val start = bold?.let { text.indexOf(it) } ?: -1
        if (bold == null || start < 0) return text
        return SpannableString(text).apply {
            setSpan(StyleSpan(Typeface.BOLD), start, start + bold.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun slotsText(v: View, d: DoctorOption): String {
        val kind = d.specialty ?: "General"
        return if (d.freeSlots == 1) v.context.getString(R.string.chat_slot_free_one, kind)
        else v.context.getString(R.string.chat_slots_free, kind, d.freeSlots)
    }

    private fun bindChips(group: ChipGroup, item: ChipsItem) {
        group.removeAllViews()
        val inflater = LayoutInflater.from(group.context)
        for (option in item.chips) {
            val chip = inflater.inflate(R.layout.view_chat_chip, group, false) as Chip
            chip.text = option.label
            val usable = item.active && option.enabled
            if (!option.enabled) {
                // A full slot: grey and crossed out, still readable.
                chip.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(group.context, R.color.field_fill))
                chip.chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(group.context, R.color.line))
                chip.setTextColor(ContextCompat.getColor(group.context, R.color.ink_sub))
                chip.paintFlags = chip.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                chip.contentDescription = group.context.getString(R.string.chat_slot_full, option.label)
            }
            chip.isEnabled = usable
            chip.alpha = if (item.active) 1f else 0.45f
            chip.setOnClickListener {
                when (val action = option.action) {
                    is ChatAction.Call -> listener.onCall(action.number)
                    ChatAction.OpenMyAppointments -> listener.onOpenMyAppointments()
                    ChatAction.OpenMyRecords -> listener.onOpenMyRecords()
                    else -> listener.onChip(option)
                }
            }
            group.addView(chip)
        }
    }

    private class Option(val icon: Int, val title: String, val sub: String, val onClick: () -> Unit)

    private fun bindOptions(box: LinearLayout, active: Boolean, options: List<Option>) {
        box.removeAllViews()
        val inflater = LayoutInflater.from(box.context)
        for (o in options) {
            val row = inflater.inflate(R.layout.view_chat_option, box, false)
            row.layoutParams.width = cardWidth(box)
            row.findViewById<ImageView>(R.id.optionIcon).setImageResource(o.icon)
            row.findViewById<TextView>(R.id.optionTitle).text = o.title
            row.findViewById<TextView>(R.id.optionSub).text = o.sub
            row.isEnabled = active
            row.alpha = if (active) 1f else 0.45f
            row.setOnClickListener { o.onClick() }
            box.addView(row)
        }
    }

    private fun bindConfirm(v: View, item: ConfirmItem) {
        v.findViewById<TextView>(R.id.confirmTitle).text = item.title
        addRows(v.findViewById(R.id.confirmRows), item.rows)
        val yes = v.findViewById<Button>(R.id.confirmYes)
        val no = v.findViewById<Button>(R.id.confirmNo)
        yes.text = item.confirmLabel
        no.text = item.declineLabel
        for (b in listOf(yes, no)) {
            b.isEnabled = item.active
            b.alpha = if (item.active) 1f else 0.45f
        }
        yes.setOnClickListener { listener.onConfirmCard(item, true) }
        no.setOnClickListener { listener.onConfirmCard(item, false) }
    }

    private fun addRows(box: LinearLayout, rows: List<ConfirmRow>) {
        box.removeAllViews()
        val inflater = LayoutInflater.from(box.context)
        for (r in rows) {
            val row = inflater.inflate(R.layout.view_chat_confirm_row, box, false)
            row.findViewById<ImageView>(R.id.rowIcon).setImageResource(
                when (r.kind) {
                    ConfirmRow.Kind.DOCTOR -> R.drawable.ic_sc_user
                    ConfirmRow.Kind.DATE -> R.drawable.ic_sc_calendar
                    ConfirmRow.Kind.TIME -> R.drawable.ic_sc_clock
                    ConfirmRow.Kind.REASON -> R.drawable.ic_sc_info
                    ConfirmRow.Kind.DIAGNOSIS -> R.drawable.ic_sc_pulse
                    ConfirmRow.Kind.MEDICINE -> R.drawable.ic_sc_pill
                    ConfirmRow.Kind.MC -> R.drawable.ic_sc_file
                }
            )
            row.findViewById<TextView>(R.id.rowLabel).text = r.label
            row.findViewById<TextView>(R.id.rowValue).text = r.value
            box.addView(row)
        }
    }

    private fun bindRecord(v: View, item: RecordItem) {
        v.findViewById<TextView>(R.id.recordTitle).text = item.title
        addRows(v.findViewById(R.id.recordRows), item.rows)
        v.findViewById<TextView>(R.id.recordNote).apply {
            text = item.note.orEmpty()
            visibility = if (item.note.isNullOrBlank()) View.GONE else View.VISIBLE
        }
    }

    private fun bindSuccess(v: View, item: SuccessItem) {
        v.findViewById<TextView>(R.id.successTitle).text = item.title
        v.findViewById<TextView>(R.id.successDetail).text = item.detail
        val box = v.findViewById<LinearLayout>(R.id.successCode)
        box.removeAllViews()
        val code = item.code.orEmpty()
        v.findViewById<View>(R.id.successCodeLabel).visibility = if (code.isEmpty()) View.GONE else View.VISIBLE
        box.visibility = if (code.isEmpty()) View.GONE else View.VISIBLE
        box.contentDescription = v.context.getString(R.string.chat_code_description, code.toCharArray().joinToString(" "))
        val d = v.resources.displayMetrics.density
        // Short codes get the large 40dp boxes. Longer ones (book_appointment makes 10
        // characters) share the card width equally so they never run off the card.
        val short = code.length <= 6
        for (c in code) {
            box.addView(TextView(v.context).apply {
                text = c.toString()
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setBackgroundResource(R.drawable.bg_chat_code_box)
                setTextColor(ContextCompat.getColor(context, R.color.sky_header_dark))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (short) 24f else 18f)
                typeface = ResourcesCompat.getFont(context, R.font.figtree_bold)
                layoutParams = if (short) {
                    LinearLayout.LayoutParams((40 * d).toInt(), (52 * d).toInt())
                } else {
                    LinearLayout.LayoutParams(0, (44 * d).toInt(), 1f)
                }.apply {
                    marginStart = ((if (short) 3 else 2) * d).toInt()
                    marginEnd = ((if (short) 3 else 2) * d).toInt()
                }
            })
        }
        v.findViewById<Button>(R.id.successOpen).setOnClickListener { listener.onOpenMyAppointments() }
    }

    private fun bindSafety(v: View, item: SafetyItem) {
        v.findViewById<TextView>(R.id.safetyTitle).text = item.title
        v.findViewById<TextView>(R.id.safetyText).text = item.text
        v.findViewById<Button>(R.id.safety999).apply {
            visibility = if (item.emergency) View.VISIBLE else View.GONE
            setOnClickListener { listener.onCall("999") }
        }
        v.findViewById<com.google.android.material.button.MaterialButton>(R.id.safetyClinic).apply {
            val phone = item.clinicPhone
            visibility = if (phone != null) View.VISIBLE else View.GONE
            // Emergency: Call 999 is the red button and Call clinic is the outlined one.
            val colour = ContextCompat.getColor(context, if (item.emergency) R.color.chat_danger else R.color.white)
            setBackgroundResource(if (item.emergency) R.drawable.bg_chat_outline_pill else R.drawable.bg_chat_danger_pill)
            setTextColor(colour)
            iconTint = ColorStateList.valueOf(colour)
            setOnClickListener { if (phone != null) listener.onCall(phone) }
        }
    }

    private fun startTyping(v: View): List<ValueAnimator> =
        listOf(R.id.dot1, R.id.dot2, R.id.dot3).mapIndexed { i, id ->
            ObjectAnimator.ofFloat(v.findViewById(id), View.ALPHA, 1f, 0.3f).apply {
                duration = 450
                startDelay = i * 150L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<ChatItem>() {
            override fun areItemsTheSame(a: ChatItem, b: ChatItem) = a.id == b.id
            override fun areContentsTheSame(a: ChatItem, b: ChatItem) = a == b
        }
    }
}
