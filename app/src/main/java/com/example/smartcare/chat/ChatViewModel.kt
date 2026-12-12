package com.example.smartcare.chat

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.smartcare.data.AuthRepository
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
    )

    private val clinicZone = ZoneId.of("Asia/Kuala_Lumpur")
    private fun clinicNow(): LocalDateTime = LocalDateTime.now(clinicZone)

    // Step 4: pretend bot. The next step swaps in the Supabase backend here.
    private val engine = ChatEngine(
        FakeChatBackend(now = ::clinicNow, isOnline = ::isOnline),
        now = ::clinicNow,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** What to run again when the patient taps Retry. */
    private sealed interface Request {
        data class Text(val text: String) : Request
        data class Action(val action: ChatAction) : Request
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
            _state.value = _state.value.copy(busy = false)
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
        run(Request.Action(chip.action))
    }

    /** Confirm / decline buttons on a confirm card. */
    fun answerCard(item: ConfirmItem, confirm: Boolean) {
        if (!item.active || !canAct()) return
        addUser(if (confirm) item.confirmLabel else item.declineLabel)
        run(Request.Action(if (confirm) ChatAction.Confirm else ChatAction.Decline))
    }

    fun pickDoctor(item: DoctorsItem, doctor: DoctorOption) {
        if (!item.active || !canAct()) return
        addUser(doctor.name)
        run(Request.Action(ChatAction.PickDoctor(doctor.doctorId)))
    }

    fun pickAppointment(item: AppointmentsItem, appointment: ApptOption) {
        if (!item.active || !canAct()) return
        addUser("${ChatEngine.dayShort(appointment.start.toLocalDate())}, ${ChatEngine.time(appointment.start)}")
        run(Request.Action(ChatAction.PickAppointment(appointment.appointmentId)))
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
        viewModelScope.launch {
            val newItems: List<ChatItem> = try {
                val turn = when (request) {
                    is Request.Text -> engine.onText(request.text)
                    is Request.Action -> engine.onAction(request.action)
                }
                turn.items
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                listOf(ErrorItem("No connection", ChatErrors.NO_INTERNET))
            } catch (e: Exception) {
                listOf(ErrorItem("Something went wrong", ChatErrors.GENERIC))
            }
            _state.value = _state.value.copy(items = _state.value.items + newItems, busy = false)
        }
    }

    private fun isOnline(): Boolean {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
