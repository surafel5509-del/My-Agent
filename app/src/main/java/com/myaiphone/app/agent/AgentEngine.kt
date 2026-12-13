package com.myaiphone.app.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.myaiphone.app.accessibility.AiAccessibilityService
import com.myaiphone.app.ai.AiClient
import com.myaiphone.app.ai.AiProvider
import com.myaiphone.app.data.AppSettings
import com.myaiphone.app.data.LocalDatabase
import com.myaiphone.app.security.SecretStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Conversation orchestration, context bounding, structured tool validation and confirmation flow. */
class AgentEngine(
    context: Context,
    private val settings: AppSettings,
    private val secrets: SecretStore,
    private val database: LocalDatabase,
    private val aiClient: AiClient
) {
    private val app = context.applicationContext
    private val contextManager = ConversationManager(database)
    private val phoneActions = PhoneActionManager(app)
    private val main = Handler(Looper.getMainLooper())
    private val actionExecutor = Executors.newSingleThreadExecutor()
    private val activeSession = AtomicReference<Session?>(null)

    interface Listener {
        fun onStarted() {}
        fun onDelta(text: String) {}
        fun onStreamReset() {}
        fun onStatus(text: String) {}
        fun onConfirmation(summary: String, answer: (Boolean) -> Unit) { answer(false) }
        fun onComplete() {}
        fun onError(message: String) {}
        fun onCancelled() {}
    }

    /** Returns false for an empty input or if an existing response is in progress. */
    fun sendMessage(conversationId: Long, rawText: String, listener: Listener): Boolean =
        startMessage(conversationId, rawText, persistUserMessage = true, listener = listener)

    fun retryLast(conversationId: Long, listener: Listener): Boolean {
        val lastUser = runCatching { database.messages(conversationId, 1000).lastOrNull { it.role == "user" }?.content }.getOrNull()
        if (lastUser.isNullOrBlank()) {
            post { listener.onError("There is no user message to retry in this conversation.") }
            return false
        }
        return startMessage(conversationId, lastUser, persistUserMessage = false, listener = listener)
    }

    private fun startMessage(conversationId: Long, rawText: String, persistUserMessage: Boolean, listener: Listener): Boolean {
        val text = rawText.trim().take(8000)
        if (text.isEmpty()) return false
        val provider = settings.provider
        val model = settings.selectedModel(provider)
        if (model == null) {
            post { listener.onError("Choose a model on the Models tab before sending.") }
            return false
        }
        val apiKey = try { secrets.read(provider) } catch (e: Exception) {
            post { listener.onError(e.message ?: "The saved key could not be read. Delete it and save it again.") }
            return false
        }
        if (apiKey.isNullOrBlank()) {
            post { listener.onError("Add a ${provider.displayName} API key in Settings before chatting.") }
            return false
        }
        val localConversationId = try { database.ensureConversation(conversationId) } catch (_: Exception) {
            post { listener.onError("The conversation could not be saved locally.") }
            return false
        }
        val session = Session(localConversationId, text, provider, model.id, apiKey, listener)
        if (!activeSession.compareAndSet(null, session)) {
            post { listener.onError("A response is already in progress. Stop it before sending another message.") }
            return false
        }
        try {
            settings.currentConversationId = localConversationId
            if (persistUserMessage) database.addMessage(localConversationId, "user", text)
        } catch (_: Exception) {
            finish(session)
            post { listener.onError("The conversation could not be saved locally.") }
            return false
        }
        val screen = if (ToolCatalog.requestUsesScreen(text)) AiAccessibilityService.currentScreenContext() else ""
        session.screenContext = screen
        post { if (isActive(session)) listener.onStarted() }
        if (screen.isNotBlank()) post { if (isActive(session)) listener.onStatus("Using accessible screen text because you asked about the current screen.") }
        request(session, actionCount = 0, streamIsFollowup = false)
        return true
    }

    fun cancel() {
        val session = activeSession.get() ?: return
        session.cancelled.set(true)
        session.call.getAndSet(null)?.cancel()
        activeSession.compareAndSet(session, null)
        val pending = session.pendingToolCall
        val pendingTool = session.pendingValidatedTool
        if (pending != null && pendingTool != null && !session.actionExecuting) {
            session.pendingToolCall = null
            session.pendingValidatedTool = null
            recordToolResult(session, pending.id, pending.name, pendingTool.summary, "Stopped by the user before confirmation. No phone action was executed.")
            runCatching { database.addMessage(session.conversationId, "assistant", "The phone action was stopped before it ran. No action was taken.") }
        }
        session.clearSensitiveReference()
        post { session.listener.onCancelled() }
    }

    fun isBusy(): Boolean = activeSession.get() != null

    private fun request(session: Session, actionCount: Int, streamIsFollowup: Boolean) {
        if (!isActive(session)) return
        val systemPrompt = systemPrompt()
        val overrideUser = if (session.screenContext.isNotBlank()) {
            session.userText + "\n\n[The user explicitly asked about this screen. Accessible text visible to MY AI PHONE (may be incomplete):\n" +
                session.screenContext.take(2500) + "]"
        } else null
        val messages = contextManager.buildMessages(session.conversationId, systemPrompt, overrideUser)
        val offerTools = ToolCatalog.shouldOfferTools(session.userText) && actionCount < MAX_ACTIONS_PER_TURN
        if (streamIsFollowup) post { if (isActive(session)) session.listener.onStreamReset() }
        val call = aiClient.streamChat(
            session.provider, session.apiKey, session.modelId, messages, offerTools,
            object : AiClient.StreamListener {
                override fun onDelta(text: String) {
                    post { if (isActive(session)) session.listener.onDelta(text) }
                }

                override fun onComplete(completion: AiClient.Completion) {
                    if (!isActive(session)) return
                    session.call.set(null)
                    handleCompletion(session, completion, offerTools, actionCount)
                }

                override fun onError(message: String) {
                    if (!isActive(session)) return
                    session.call.set(null)
                    if (streamIsFollowup && session.lastActionResult.isNotBlank()) {
                        val fallback = "Action result: ${session.lastActionResult}\nThe provider could not generate a follow-up response."
                        runCatching { database.addMessage(session.conversationId, "assistant", fallback) }
                        finish(session)
                        post { session.listener.onStreamReset(); session.listener.onComplete() }
                    } else {
                        finish(session)
                        post { session.listener.onError(message) }
                    }
                }
            }
        )
        session.call.set(call)
        if (!isActive(session)) call.cancel()
    }

    private fun handleCompletion(
        session: Session,
        completion: AiClient.Completion,
        toolsWereOffered: Boolean,
        actionCount: Int
    ) {
        if (completion.toolCalls.isEmpty()) {
            val content = completion.content.ifBlank { "The provider returned an empty response. Try again or choose another model." }
            runCatching { database.addMessage(session.conversationId, "assistant", content) }
            finish(session)
            post { session.listener.onComplete() }
            return
        }

        if (!toolsWereOffered || completion.toolCalls.size != 1 || actionCount >= MAX_ACTIONS_PER_TURN) {
            val safe = (completion.content.takeIf { it.isNotBlank() }?.plus("\n\nNo phone action was executed. Ask for one approved action at a time."))
                ?: "I received an unsupported or multi-action request. No phone action was executed. Ask for one approved action at a time."
            runCatching { database.addMessage(session.conversationId, "assistant", safe) }
            finish(session)
            post { session.listener.onComplete() }
            return
        }

        val remoteCall = completion.toolCalls.single()
        if (remoteCall.id.length > 200 || remoteCall.argumentsJson.length > 8000) {
            val safe = "The phone action request was too large to validate. No action was taken."
            runCatching { database.addMessage(session.conversationId, "assistant", safe) }
            finish(session)
            post { session.listener.onComplete() }
            return
        }
        val validated = ToolCatalog.validate(remoteCall.name, remoteCall.argumentsJson)
        if (validated == null) {
            val safe = "The requested phone action was not on the approved allowlist or its arguments were invalid. No action was taken."
            runCatching { database.addMessage(session.conversationId, "assistant", safe) }
            finish(session)
            post { session.listener.onComplete() }
            return
        }

        val calls = JSONArray().put(JSONObject()
            .put("id", remoteCall.id)
            .put("type", "function")
            .put("function", JSONObject().put("name", remoteCall.name).put("arguments", remoteCall.argumentsJson)))
        session.pendingToolCall = remoteCall
        session.pendingValidatedTool = validated
        try {
            database.addMessage(session.conversationId, "assistant", completion.content, calls.toString())
        } catch (_: Exception) {
            session.pendingToolCall = null
            session.pendingValidatedTool = null
            finish(session)
            post { session.listener.onError("The approved action could not be recorded. No action was taken.") }
            return
        }

        val confirmationAnswered = AtomicBoolean(false)
        val continueAction: (Boolean) -> Unit = answer@{ accepted ->
            if (!isActive(session) || !confirmationAnswered.compareAndSet(false, true)) return@answer
            if (!accepted) {
                recordToolResult(session, remoteCall.id, remoteCall.name, validated.summary, "Cancelled by the user. No phone action was executed.")
                session.pendingToolCall = null
                session.pendingValidatedTool = null
                runCatching { database.addMessage(session.conversationId, "assistant", "The phone action was cancelled. No action was taken.") }
                finish(session)
                post { session.listener.onStreamReset(); session.listener.onComplete() }
            } else {
                session.actionExecuting = true
                post { if (isActive(session)) session.listener.onStatus("Executing the approved phone action…") }
                actionExecutor.execute {
                    val result = phoneActions.execute(validated)
                    session.lastActionResult = result
                    recordToolResult(session, remoteCall.id, remoteCall.name, validated.summary, result)
                    session.pendingToolCall = null
                    session.pendingValidatedTool = null
                    session.actionExecuting = false
                    if (!isActive(session)) {
                        runCatching { database.addMessage(session.conversationId, "assistant", "Action result: $result") }
                        return@execute
                    }
                    post { if (isActive(session)) session.listener.onStatus("Phone action result: $result") }
                    request(session, actionCount + 1, streamIsFollowup = true)
                }
            }
        }

        if (validated.needsConfirmation) {
            post {
                if (isActive(session)) session.listener.onConfirmation(validated.summary, continueAction)
                else continueAction(false)
            }
        } else continueAction(true)
    }

    private fun recordToolResult(session: Session, callId: String, tool: String, summary: String, result: String) {
        runCatching {
            database.recordAction(session.conversationId, tool, summary, result)
            database.addMessage(session.conversationId, "tool", result, toolCallId = callId, toolName = tool)
        }
    }

    private fun systemPrompt(): String {
        val language = if (settings.language == "am") "Amharic" else "English"
        val displayName = settings.localDisplayName.trim().takeIf { it.isNotBlank() }
        return buildString {
            append("You are MY AI PHONE, a personal assistant running in a local Android app. Respond in ")
            append(language).append(" unless the user clearly prefers another language. Be accurate and concise. ")
            if (displayName != null) append("The user's optional local display name is ").append(displayName).append(". ")
            append("The app sends messages directly to the provider selected by the user. Never claim an action succeeded unless the phone tool result says so. ")
            append("Use an approved phone function only when the user explicitly requests a phone action. Never request passwords or API keys. ")
            append("Only the app can execute the fixed allowlisted functions; never produce shell commands, arbitrary code, or scripts. ")
            append("Use one phone action at a time. The app requires user confirmation for sensitive actions. After a tool result, accurately report the observed result and do not repeat a completed action. ")
            append("Accessible screen context is supplied only when the user explicitly asks about the current screen; do not infer or request unrelated screen data. ")
            append("Respect Android permission restrictions. A Settings page being opened is not proof that a setting changed. ")
            append("Do not claim free or unlimited provider access unless the app has verified catalog pricing; provider account limits may apply.")
        }
    }

    private fun isActive(session: Session): Boolean = activeSession.get() === session && !session.cancelled.get()

    private fun finish(session: Session) {
        activeSession.compareAndSet(session, null)
        session.call.getAndSet(null)?.cancel()
        session.clearSensitiveReference()
    }

    private fun post(action: () -> Unit) { main.post { action() } }

    private class Session(
        val conversationId: Long,
        val userText: String,
        val provider: AiProvider,
        val modelId: String,
        apiKeyValue: String,
        val listener: Listener
    ) {
        @Volatile var apiKey: String = apiKeyValue
        @Volatile var screenContext: String = ""
        @Volatile var lastActionResult: String = ""
        @Volatile var pendingToolCall: AiClient.ToolCall? = null
        @Volatile var pendingValidatedTool: ToolCatalog.ValidatedTool? = null
        @Volatile var actionExecuting: Boolean = false
        val call = AtomicReference<AiClient.RunningCall?>(null)
        val cancelled = AtomicBoolean(false)
        fun clearSensitiveReference() { apiKey = ""; screenContext = "" }
    }

    companion object {
        private const val MAX_ACTIONS_PER_TURN = 2
    }
}
