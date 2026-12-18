package com.myaiphone.agent

import com.myaiphone.R
import com.myaiphone.ai.FreeModelFilter
import com.myaiphone.ai.ModelInfo
import com.myaiphone.ai.Provider
import com.myaiphone.core.AppError
import com.myaiphone.core.ErrorKind
import com.myaiphone.core.Log
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.core.appError
import com.myaiphone.phone.ScreenController
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

data class UiMessage(
    val id: String,
    val role: String,
    val text: String,
    val actionSummary: String? = null,
    val failed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class PendingConfirmation(
    val id: String,
    val toolName: String,
    val summary: String
)

data class ChatUiState(
    val conversationId: String? = null,
    val title: String = "",
    val messages: List<UiMessage> = emptyList(),
    val streamingText: String = "",
    val isBusy: Boolean = false,
    val statusText: String? = null,
    val error: AppError? = null,
    val confirmation: PendingConfirmation? = null,
    val provider: Provider = Provider.current()
)

/**
 * Application-scoped conversation brain shared by the full app and the floating
 * bubble, so the floating assistant always remembers the last conversation.
 */
class AssistantController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sendMutex = Mutex()

    private val _state = MutableStateFlow(ChatUiState(provider = Provider.current()))
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var sendJob: Job? = null
    private var pendingDeferred: CompletableDeferred<Boolean>? = null
    private var observingId: String? = null

    private val db get() = ServiceLocator.database
    private val repo get() = ServiceLocator.conversations
    private val cloud get() = ServiceLocator.cloud

    init {
        scope.launch { restore() }
    }

    private suspend fun restore() {
        val lastId = Prefs.lastConversationId()
        val existing = lastId?.let { repo.conversation(it) }
        if (existing != null) {
            open(existing.id)
        } else {
            _state.update { it.copy(provider = Provider.current()) }
        }
    }

    fun refreshSelection() {
        _state.update { it.copy(provider = Provider.current()) }
    }

    fun open(conversationId: String) {
        if (observingId == conversationId) return
        observingId = conversationId
        Prefs.setLastConversationId(conversationId)
        val entity = scope.launch {
            repo.conversation(conversationId)?.let { conv ->
                _state.update { it.copy(conversationId = conv.id, title = conv.title) }
            }
            repo.observeMessages(conversationId).collect { rows ->
                val ui = rows.map { m ->
                    UiMessage(
                        id = m.id,
                        role = m.role,
                        text = m.content,
                        actionSummary = m.actionSummary,
                        failed = m.failed,
                        createdAt = m.createdAt
                    )
                }
                _state.update { it.copy(messages = ui) }
            }
        }
        // Cancel the previous collector so conversations don't leak observers.
        observerJob?.cancel()
        observerJob = entity
    }

    private var observerJob: Job? = null

    fun newConversation() {
        sendJob?.cancel()
        observerJob?.cancel()
        observingId = null
        Prefs.setLastConversationId(null)
        _state.update {
            it.copy(
                conversationId = null,
                title = "",
                messages = emptyList(),
                streamingText = "",
                error = null,
                statusText = null,
                isBusy = false,
                confirmation = null
            )
        }
    }

    fun selectProvider(provider: Provider) {
        Prefs.setProvider(provider.id)
        _state.update { it.copy(provider = provider, error = null) }
    }

    fun selectModel(model: ModelInfo) {
        Prefs.setProvider(model.provider.ifBlank { _state.value.provider.id })
        Prefs.setModel(model.id, model.displayName)
        _state.update { it.copy(provider = Provider.fromId(model.provider), error = null) }
        scope.launch(Dispatchers.IO) { runCatching { com.myaiphone.data.repo.AccountSync.pushLocalSettings() } }
    }

    fun currentModelId(): String? = Prefs.modelId()

    fun currentModelLabel(): String? = Prefs.modelLabel()

    fun clearError() = _state.update { it.copy(error = null) }

    fun respondToConfirmation(approved: Boolean) {
        val pending = pendingDeferred
        _state.update { it.copy(confirmation = null) }
        pendingDeferred = null
        pending?.complete(approved)
    }

    fun stop() {
        sendJob?.cancel()
        sendJob = null
        pendingDeferred?.complete(false)
        pendingDeferred = null
        _state.update { it.copy(isBusy = false, statusText = null, confirmation = null) }
    }

    /**
     * Picks the best verified free model for the active provider and selects it.
     * Returns null when no verified free model exists (nothing is switched).
     */
    suspend fun pickVerifiedFreeModel(forceRefresh: Boolean = false): Result<ModelInfo?> =
        withContext(Dispatchers.IO) {
            val provider = _state.value.provider
            try {
                val catalog = ServiceLocator.models.catalog(provider, forceRefresh)
                val free = FreeModelFilter.defaultFreeSelection(catalog, Prefs.freeModelId(provider.id))
                    ?: return@withContext Result.success(null)
                Prefs.setFreeModelId(provider.id, free.id)
                Prefs.setProvider(provider.id)
                Prefs.setModel(free.id, free.displayName)
                withContext(Dispatchers.Main.immediate) { selectModel(free) }
                Result.success(free)
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (_state.value.isBusy) return

        sendJob = scope.launch {
            sendMutex.withLock { runTurn(trimmed) }
        }
    }

    private suspend fun runTurn(userText: String) {
        val provider = Provider.current()
        val conversationId = _state.value.conversationId
            ?: repo.create(
                title = userText.take(48),
                provider = provider.id,
                modelId = Prefs.modelId().orEmpty()
            ).also { open(it.id) }.id

        // Capture history before persisting the new user message (avoids duplication).
        val history = withContext(Dispatchers.IO) { repo.wireHistory(conversationId) }

        val model = withContext(Dispatchers.IO) {
            ServiceLocator.models.resolveModel(
                provider = provider,
                preferredId = Prefs.modelId(),
                preferredFreeId = Prefs.freeModelId(provider.id),
                autoFree = Prefs.autoFreeModel()
            )
        }.getOrElse { t ->
            _state.update {
                it.copy(
                    error = appError(
                        if (t is java.io.IOException) ErrorKind.NETWORK else ErrorKind.CONFIG,
                        t.message ?: "Could not choose a model"
                    ),
                    isBusy = false
                )
            }
            return
        }

        if (Prefs.modelId() != model.id) {
            Prefs.setProvider(provider.id)
            Prefs.setModel(model.id, model.displayName)
        }

        val userMessage = withContext(Dispatchers.IO) {
            repo.addMessage(conversationId, "USER", userText)
        }
        _state.update {
            it.copy(
                conversationId = conversationId,
                messages = it.messages + UiMessage(userMessage.id, "USER", userText, createdAt = userMessage.createdAt),
                isBusy = true,
                streamingText = "",
                statusText = null,
                error = null
            )
        }
        withContext(Dispatchers.IO) { repo.touch(conversationId, provider.id, model.id) }
        pushToCloud(conversationId)

        val screen = if (Prefs.toolsEnabled() && ScreenController.isEnabled()) {
            withContext(Dispatchers.IO) { ScreenController.snapshotOrNull() }
        } else null

        val language = when (Prefs.appLanguage()) {
            com.myaiphone.core.AppLanguage.AMHARIC -> "am"
            else -> "auto"
        }

        var assistantText = StringBuilder()
        var lastActions = emptyList<ActionRecord>()

        try {
            ServiceLocator.agent.run(
                config = AgentConfig(
                    provider = provider,
                    model = model.id,
                    toolsEnabled = Prefs.toolsEnabled(),
                    language = language
                ),
                history = history,
                userText = userText,
                screenContext = screen,
                confirm = { def, args -> awaitConfirmation(def, args) },
                onEvent = { event ->
                    when (event) {
                        is AgentEvent.Delta -> {
                            assistantText.append(event.text)
                            _state.update { it.copy(streamingText = assistantText.toString(), statusText = null) }
                        }
                        is AgentEvent.ToolStarted -> _state.update {
                            it.copy(statusText = event.summary, streamingText = assistantText.toString())
                        }
                        is AgentEvent.ToolFinished -> _state.update {
                            it.copy(statusText = if (event.success) event.message else event.message)
                        }
                        is AgentEvent.AwaitingConfirmation -> _state.update {
                            it.copy(statusText = event.summary)
                        }
                        is AgentEvent.Step -> if (event.index > 1) {
                            val label = ServiceLocator.context().getString(
                                R.string.agent_step_progress,
                                event.index,
                                event.total
                            )
                            _state.update { it.copy(statusText = label) }
                        }
                        is AgentEvent.Retry -> {
                            val label = ServiceLocator.context().getString(
                                R.string.agent_reconnecting,
                                event.attempt,
                                AgentEngine.MAX_RETRIES
                            )
                            _state.update { it.copy(statusText = label) }
                        }
                        is AgentEvent.Completed -> lastActions = event.actions
                        is AgentEvent.Failed -> _state.update { it.copy(error = event.error) }
                        AgentEvent.Stopped -> _state.update {
                            it.copy(statusText = null)
                        }
                    }
                }
            )
        } catch (t: kotlinx.coroutines.CancellationException) {
            Log.d("generation cancelled")
        } catch (t: Throwable) {
            Log.w("agent run failed", t)
            _state.update { it.copy(error = appError(ErrorKind.UNKNOWN, t.message ?: "Unexpected error")) }
        }

        val finalText = assistantText.toString().trim()
        if (finalText.isNotEmpty()) {
            val summary = lastActions.takeIf { it.isNotEmpty() }?.joinToString("\n") { a ->
                (if (a.success) "✓ " else "✗ ") + a.summary + " — " + a.detail
            }
            val saved = withContext(Dispatchers.IO) {
                repo.addMessage(
                    conversationId,
                    "ASSISTANT",
                    finalText,
                    actionSummary = summary,
                    failed = false
                )
            }
            _state.update { st ->
                st.copy(
                    messages = st.messages + UiMessage(saved.id, "ASSISTANT", finalText, summary, false, saved.createdAt),
                    streamingText = "",
                    isBusy = false,
                    statusText = null,
                    title = if (st.title.isBlank()) userText.take(48) else st.title
                )
            }
            withContext(Dispatchers.IO) { repo.touch(conversationId, provider.id, model.id) }
            pushToCloud(conversationId)
        } else {
            _state.update { it.copy(isBusy = false, streamingText = "", statusText = null) }
        }
    }

    private suspend fun awaitConfirmation(def: ToolDefinition, args: ToolArguments): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingDeferred = deferred
        _state.update {
            it.copy(
                confirmation = PendingConfirmation(
                    id = UUID.randomUUID().toString(),
                    toolName = def.name,
                    summary = def.summarize(args)
                )
            )
        }
        val approved = deferred.await()
        _state.update { it.copy(confirmation = null) }
        return approved
    }

    private fun pushToCloud(conversationId: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val conv = repo.conversation(conversationId) ?: return@runCatching
                val messages = ServiceLocator.database.messages().all(conversationId)
                ServiceLocator.cloud.syncConversation(conv, messages)
                val logs = ServiceLocator.database.actionLogs().observeRecent().first()
                logs.take(20).forEach { ServiceLocator.cloud.pushActionLog(it) }
            }.onFailure { Log.w("cloud sync skipped", it) }
        }
    }

    suspend fun deleteConversation(id: String) = withContext(Dispatchers.IO) {
        repo.delete(id)
        cloud.deleteConversation(id)
        if (Prefs.lastConversationId() == id) {
            Prefs.setLastConversationId(null)
            withContext(Dispatchers.Main.immediate) { newConversation() }
        }
    }

    suspend fun renameConversation(id: String, title: String) = withContext(Dispatchers.IO) {
        repo.rename(id, title)
        if (_state.value.conversationId == id) {
            _state.update { it.copy(title = title) }
        }
    }

    suspend fun deleteEverything() = withContext(Dispatchers.IO) {
        repo.deleteAll()
        ServiceLocator.database.actionLogs().deleteAll()
        cloud.deleteAllConversations()
        withContext(Dispatchers.Main.immediate) { newConversation() }
    }
}
