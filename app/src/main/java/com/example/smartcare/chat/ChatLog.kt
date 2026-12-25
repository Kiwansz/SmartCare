package com.example.smartcare.chat

import com.example.smartcare.data.rpcCall
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * Saves the chat through the database functions start_chat_session and log_chat_message
 * (supabase/chatbot_module.sql). The database hides 8+ digit numbers and emails before
 * saving. Labels (intent, confidence, outcome, source) go on the patient's message, the way
 * the Reports dashboard reads them; bot messages are text only. Saving never blocks or
 * breaks the chat: a failed save is skipped.
 */
class ChatLog {

    private val lock = Mutex()
    private var sessionId: Int? = null

    /** The open chat's id, started on first use. Throws if it cannot be started. */
    suspend fun session(): Int = lock.withLock {
        sessionId ?: start().also { sessionId = it }
    }

    private suspend fun start(): Int =
        (rpcCall("start_chat_session") as? JsonPrimitive)?.intOrNull
            ?: throw IllegalStateException("No chat id")

    /** One turn: what the patient said or tapped, and the bot's answer. */
    suspend fun turn(userText: String?, turn: ChatEngine.Turn) {
        runCatching {
            val id = session()
            lock.withLock {
                if (!userText.isNullOrBlank()) {
                    log(id, "USER", userText.take(300), turn.intent, turn.confidence, turn.outcome, turn.source)
                }
                botText(turn.items)?.let { log(id, "BOT", it) }
            }
        }
    }

    private suspend fun log(
        id: Int, sender: String, text: String,
        intent: String? = null, confidence: Double? = null, outcome: String? = null, source: String? = null,
    ) {
        rpcCall("log_chat_message", buildJsonObject {
            put("p_session_id", id)
            put("p_sender", sender)
            put("p_text", text)
            put("p_intent", intent?.takeIf { it in LOGGED_INTENTS })
            put("p_confidence", confidence?.coerceIn(0.0, 1.0))
            put("p_outcome", outcome?.takeIf { OUTCOME.matches(it) })
            put("p_source", source)
        })
    }

    companion object {
        private val LOGGED_INTENTS = setOf(
            "BOOK", "CANCEL", "VIEW_APPOINTMENTS", "CLINIC_INFO", "FAQ", "GREETING", "FALLBACK",
            "RESCHEDULE", "HUMAN_HELP",
        )
        private val OUTCOME = Regex("^[A-Z_]{1,40}$")

        /**
         * The bot's words for the log: bubble and card text, never a check-in code, and never
         * the contents of a record card (diagnosis, medicine, MC): only its title.
         * Null when the turn said nothing.
         */
        fun botText(items: List<ChatItem>): String? {
            val parts = items.mapNotNull {
                when (it) {
                    is BotItem -> it.text
                    is NoticeItem -> it.text
                    is SafetyItem -> "${it.title}. ${it.text}"
                    is ConfirmItem -> it.title + " " + it.rows.joinToString(", ") { r -> "${r.label}: ${r.value}" }
                    is SuccessItem -> "${it.title}: ${it.detail}"
                    is ErrorItem -> it.title
                    is RecordItem -> "[${it.title}]"
                    else -> null
                }
            }
            return parts.joinToString("\n").take(2000).ifBlank { null }
        }
    }
}
