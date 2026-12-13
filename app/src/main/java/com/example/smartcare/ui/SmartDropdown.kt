package com.example.smartcare.ui

import android.content.Context
import android.os.Parcelable
import android.util.AttributeSet
import android.util.SparseArray
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.smartcare.R
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout

/**
 * Pick-one list with the same look as [SmartField] (label inside the box, inline error),
 * built on the Material exposed dropdown. No keyboard opens.
 *
 * XML: app:sdLabel, app:sdHelper. Code: [setOptions], [selected], [selectedIndex], [error],
 * [setOnSelectionChangedListener].
 *
 * The screen that uses it saves and restores the selection itself (it does not save
 * its own state), so the screen can also update anything that depends on the choice.
 */
class SmartDropdown @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private val box: FrameLayout
    val inputLayout: TextInputLayout
    private val input: MaterialAutoCompleteTextView
    private val message: TextView
    private var helper: CharSequence? = null
    private var options: List<String> = emptyList()
    private var listener: ((String?) -> Unit)? = null

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.view_smart_dropdown, this, true)
        box = findViewById(R.id.sdBox)
        inputLayout = findViewById(R.id.sdLayout)
        input = findViewById(R.id.sdInput)
        message = findViewById(R.id.sdMessage)

        val a = context.obtainStyledAttributes(attrs, R.styleable.SmartDropdown)
        try {
            inputLayout.hint = a.getString(R.styleable.SmartDropdown_sdLabel)
            helper = a.getString(R.styleable.SmartDropdown_sdHelper)
        } finally {
            a.recycle()
        }
        showMessage(helper, isError = false)

        input.setOnItemClickListener { _, _, position, _ ->
            error = null
            listener?.invoke(options.getOrNull(position))
        }
        // The list opens on tap; make sure a keyboard left open by another field closes.
        input.setOnFocusChangeListener { view, focused -> if (focused) hideKeyboard(view) }
        input.setOnClickListener { view -> hideKeyboard(view) }
    }

    fun setOptions(list: List<String>) {
        val keep = selected
        options = list
        input.setSimpleItems(list.toTypedArray())
        selected = keep
    }

    /** The chosen option, or null when nothing (or something not in the list) is shown. */
    var selected: String?
        get() = input.text?.toString()?.takeIf { it in options }
        set(value) = input.setText(value?.takeIf { it in options }.orEmpty(), false)

    /** Position of [selected] in the options, or -1. */
    var selectedIndex: Int
        get() = selected?.let(options::indexOf) ?: -1
        set(value) {
            selected = options.getOrNull(value)
        }

    fun setOnSelectionChangedListener(block: ((String?) -> Unit)?) {
        listener = block
    }

    /** Inline error under the box (null clears it and shows the helper again). */
    var error: CharSequence? = null
        set(value) {
            field = value
            box.background = ContextCompat.getDrawable(
                context, if (value != null) R.drawable.bg_field_error else R.drawable.bg_field
            )
            showMessage(value ?: helper, isError = value != null)
        }

    private fun showMessage(text: CharSequence?, isError: Boolean) {
        message.text = text
        message.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        message.setTextColor(ContextCompat.getColor(context, if (isError) R.color.danger else R.color.ink_sub))
    }

    private fun hideKeyboard(view: View) {
        context.getSystemService(InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    // The owning screen restores the selection, so children never restore stale text.
    override fun dispatchSaveInstanceState(container: SparseArray<Parcelable>) =
        dispatchFreezeSelfOnly(container)

    override fun dispatchRestoreInstanceState(container: SparseArray<Parcelable>) =
        dispatchThawSelfOnly(container)
}
