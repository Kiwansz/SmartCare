package com.example.smartcare.chat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.viewModels
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.smartcare.BaseActivity
import com.example.smartcare.MyAppointmentsActivity
import com.example.smartcare.R
import kotlinx.coroutines.launch

/** SmartCare Assistant: the patient's chat screen (Module 6). Opened from the home "Ask SmartCare" tile. */
class ChatActivity : BaseActivity(), ChatListener {

    private val vm: ChatViewModel by viewModels()
    private lateinit var adapter: ChatAdapter
    private lateinit var list: RecyclerView
    private lateinit var input: EditText
    private lateinit var send: ImageButton
    private lateinit var status: TextView
    private lateinit var statusDot: View
    private var lastShownId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat)

        findViewById<ImageButton>(R.id.chatBack).setOnClickListener { finish() }
        list = findViewById(R.id.chatList)
        input = findViewById(R.id.chatInput)
        send = findViewById(R.id.chatSend)
        status = findViewById(R.id.chatStatus)
        statusDot = findViewById(R.id.chatStatusDot)

        adapter = ChatAdapter(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.itemAnimator = null

        input.doAfterTextChanged { updateSend() }
        send.setOnClickListener { sendTyped() }
        // One line of input that wraps up to 4 lines; Enter and the keyboard's Send key both send.
        input.setHorizontallyScrolling(false)
        input.maxLines = 4
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
            when {
                actionId == EditorInfo.IME_ACTION_SEND -> { sendTyped(); true }
                enter && event?.action == KeyEvent.ACTION_DOWN -> { sendTyped(); true }
                enter -> true
                else -> false
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { render(it) }
            }
        }
    }

    private fun render(state: ChatViewModel.UiState) {
        val items = if (state.busy && state.inputEnabled) state.items + TypingItem else state.items
        // Scroll down whenever the last item changes (new message, typing dots, error card).
        val moved = items.lastOrNull()?.id != lastShownId
        lastShownId = items.lastOrNull()?.id
        adapter.submitList(items) {
            if (moved && items.isNotEmpty()) list.smoothScrollToPosition(items.size - 1)
        }
        input.isEnabled = state.inputEnabled
        status.setText(if (state.offline) R.string.chat_status_offline else R.string.chat_status)
        statusDot.backgroundTintList = android.content.res.ColorStateList.valueOf(
            getColor(if (state.offline) R.color.chat_send_off else R.color.chat_online))
        updateSend()
    }

    private fun updateSend() {
        val state = vm.state.value
        send.isEnabled = state.inputEnabled && !state.busy && input.text.toString().isNotBlank()
    }

    private fun sendTyped() {
        val text = input.text.toString()
        if (text.isBlank() || !send.isEnabled) return
        input.text.clear()
        vm.send(text)
    }

    // ----- ChatListener -----

    override fun onChip(chip: ChipOption) = vm.tap(chip)
    override fun onDoctor(item: DoctorsItem, doctor: DoctorOption) = vm.pickDoctor(item, doctor)
    override fun onAppointment(item: AppointmentsItem, appointment: ApptOption) = vm.pickAppointment(item, appointment)
    override fun onConfirmCard(item: ConfirmItem, confirm: Boolean) = vm.answerCard(item, confirm)
    override fun onRetry(item: ErrorItem) = vm.retry(item)

    override fun onOpenMyAppointments() {
        startActivity(Intent(this, MyAppointmentsActivity::class.java))
    }

    override fun onOpenMyRecords() {
        startActivity(Intent(this, com.example.smartcare.MedicalRecordsActivity::class.java))
    }

    /** Opens the phone app with the number filled in; the patient presses call themselves. */
    override fun onCall(number: String) {
        try {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number.filter { it.isDigit() || it == '+' })))
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.chat_no_dialer, number))
        }
    }
}
