package com.example.smartcare.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.smartcare.data.AuthRepository
import com.example.smartcare.data.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Keeps the conversation while the screen rotates. One request at a time: while the bot is
 * "typing", sending and tapping are switched off. Raw errors are never shown.
 */
class ChatViewModel(app: Application) : AndroidViewModel(app) {

    data class UiState(
        val items: List<ChatItem> = emptyList(),
        val busy: Boolean = false,
        val inputEnabled: Boolean = true,
        /** The last message failed for lack of connection; the header shows Offline until one works. */
        val offline: Boolean = false,
    )

    private val clinicZone = ZoneId.of("Asia/Kuala_Lumpur")
    private fun clinicNow(): LocalDateTime = LocalDateTime.now(clinicZone)

    private val log = ChatLog()

    private val engine = ChatEngine(
        SupabaseChatBackend(sessionId = log::session, now = ::clinicNow),
        now = ::clinicNow,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** What to run again when the patient taps Retry. */
    private sealed interface Request {
        data class Text(val text: String) : Request
        data class Action(val action: ChatAction, val label: String) : Request
    }

    private var lastRequest: Request? = null

    init {
        _state.value = UiState(items = engine.opening(), busy = true)
        viewModelScope.launch {
            // Patients only. If the account cannot be checked (offline), carry on: the
            // database checks the role again on every real action.
            val result = AuthRepository.loadCurrentAccount()
            val account = result.getOrNull()
            if (result.isSuccess && account == null) {
                lock("Please log in again to use the SmartCare Assistant.")
                return@launch
            }
            if (account != null && account.role != "PATIENT") {
                lock("The SmartCare Assistant is available for patients only.")
                return@launch
            }
            engine.preload()
            runCatching { log.session() } // opens the chat record now; retried on first message if offline
            // The bot speaks first: name, next appointment, open follow-ups. Never fails.
            val hello = engine.welcome()
            _state.value = _state.value.copy(items = _state.value.items + hello, busy = false)
        }
    }

    private fun lock(message: String) {
        _state.value = UiState(items = listOf(DayItem("Today"), BotItem(message)), busy = false, inputEnabled = false)
    }

    fun send(raw: String) {
        val text = raw.trim().take(300)
        if (text.isEmpty() || !canAct()) return
        addUser(text)
        run(Request.Text(text))
    }

    fun tap(chip: ChipOption) {
        if (!chip.enabled || !canAct()) return
        addUser(chip.label)
        run(Request.Action(chip.action, chip.label))
    }

    /** Confirm / decline buttons on a confirm card. */
    fun answerCard(item: ConfirmItem, confirm: Boolean) {
        if (!item.active || !canAct()) return
        val label = if (confirm) item.confirmLabel else item.declineLabel
        addUser(label)
        run(Request.Action(if (confirm) ChatAction.Confirm else ChatAction.Decline, label))
    }

    fun pickDoctor(item: DoctorsItem, doctor: DoctorOption) {
        if (!item.active || !canAct()) return
        addUser(doctor.name)
        run(Request.Action(ChatAction.PickDoctor(doctor.doctorId), doctor.name))
    }

    fun pickAppointment(item: AppointmentsItem, appointment: ApptOption) {
        if (!item.active || !canAct()) return
        val label = "${ChatEngine.dayShort(appointment.start.toLocalDate())}, ${ChatEngine.time(appointment.start)}"
        addUser(label)
        run(Request.Action(ChatAction.PickAppointment(appointment.appointmentId), label))
    }

    fun retry(item: ErrorItem) {
        val request = lastRequest
        if (!item.active || request == null || !canAct()) return
        switchOffLiveItems()
        run(request)
    }

    private fun canAct() = !_state.value.busy && _state.value.inputEnabled

    private fun addUser(text: String) {
        switchOffLiveItems()
        val time = clinicNow().format(DateTimeFormatter.ofPattern("HH:mm"))
        _state.value = _state.value.copy(items = _state.value.items + UserItem(text, time))
    }

    /** Old chips, cards and Retry stop working once the chat moves on. */
    private fun switchOffLiveItems() {
        _state.value = _state.value.copy(items = _state.value.items.map { if (it is ChatItem.Live && it.active) it.off() else it })
    }

    private fun run(request: Request) {
        lastRequest = request
        _state.value = _state.value.copy(busy = true)
        val userText = when (request) {
            is Request.Text -> request.text
            is Request.Action -> request.label
        }
        viewModelScope.launch {
            var offline = false
            val turn: ChatEngine.Turn = try {
                when (request) {
                    is Request.Text -> engine.onText(request.text)
                    is Request.Action -> engine.onAction(request.action)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                offline = e is IOException
                failedTurn(e)
            }
            _state.value = _state.value.copy(items = _state.value.items + turn.items, busy = false, offline = offline)
            log.turn(userText, turn)
        }
    }

    /**
     * Never the raw error: no connection, too many messages, logged out, or the generic
     * message, always with the menu chips so the patient can carry on.
     */
    private fun failedTurn(e: Exception): ChatEngine.Turn {
        // Debug builds only: the kind of error, never its text (it can hold URLs and headers).
        if (com.example.smartcare.BuildConfig.DEBUG) {
            android.util.Log.w("SmartCareChat", "turn failed: ${e.javaClass.simpleName} ${(e as? ChatServiceException)?.code.orEmpty()}")
        }
        val (title, text, outcome) = when {
            e is IOException -> Triple("No connection", ChatErrors.NO_INTERNET, "ERROR_NETWORK")
            e is ChatServiceException && e.code == "RATE_LIMITED" ->
                Triple("Too many messages", "Please wait a moment and try again.", "ERROR_RATE_LIMITED")
            e is ChatServiceException && e.code == "UNAUTHORIZED" ->
                Triple("Please log in again", "Your login has expired. Log out and log in again.", "ERROR_UNAUTHORIZED")
            else -> Triple("Something went wrong", e.userMessage(ChatErrors.GENERIC), "ERROR_SERVICE")
        }
        return ChatEngine.Turn(listOf(ErrorItem(title, text), ChipsItem(ChatEngine.fallbackChips())), outcome)
    }
}
