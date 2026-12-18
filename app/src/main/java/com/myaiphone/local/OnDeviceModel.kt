package com.myaiphone.local

import android.content.Context
import com.myaiphone.ai.ToolSpec
import com.myaiphone.core.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The single entry point for on-device inference.
 *
 * It never fabricates a result: when the archive is missing, the checksum fails, the
 * native library is absent, or the engine returns an error, that is exactly what
 * [interpret] reports.
 */
class OnDeviceModel(
    context: Context,
    private val store: ModelStore = ModelStore(context),
    private val runtime: CactusRuntime = CactusRuntime()
) : LocalBrain {

    private val _state = MutableStateFlow(ModelSnapshot())
    override val state: StateFlow<ModelSnapshot> = _state.asStateFlow()

    override val ready: Boolean get() = _state.value.state == ModelState.READY

    val isReady: Boolean get() = ready

    suspend fun refresh() {
        val base = store.snapshot()
        _state.value = base.copy(runtimeLoaded = runtime.isLoaded)
    }

    /** Copies a bundled archive, verifies it, then loads it into the engine. */
    suspend fun installAndLoad(): Result<ModelSnapshot> {
        store.ensureInstalledFromAssets()
        val base = store.snapshot()
        if (base.state != ModelState.INSTALLED) {
            _state.value = base
            return Result.failure(
                IllegalStateException(
                    when (base.state) {
                        ModelState.CORRUPT -> "needle3.cact failed its SHA-256 check"
                        else -> "needle3.cact is not in ${store.modelsDir().absolutePath}"
                    }
                )
            )
        }
        _state.value = base.copy(state = ModelState.LOADING, runtimeLoaded = runtime.isLibraryLoaded)
        val started = System.currentTimeMillis()
        val loaded = runtime.load(base.path!!)
        return loaded.fold(
            onSuccess = {
                val snapshot = base.copy(
                    state = ModelState.READY,
                    runtimeLoaded = true,
                    loadMillis = System.currentTimeMillis() - started
                )
                _state.value = snapshot
                Result.success(snapshot)
            },
            onFailure = { error ->
                Log.w("Needle 3 load failed", error)
                val state = if (error is UnsatisfiedLinkError || error.message?.contains("libcactus") == true) {
                    ModelState.RUNTIME_UNAVAILABLE
                } else {
                    ModelState.ERROR
                }
                val snapshot = base.copy(
                    state = state,
                    runtimeLoaded = runtime.isLibraryLoaded,
                    message = error.message ?: "The engine refused the archive"
                )
                _state.value = snapshot
                Result.failure(error)
            }
        )
    }

    suspend fun unload() {
        runtime.unload()
        _state.value = _state.value.copy(state = ModelState.INSTALLED, runtimeLoaded = false)
    }

    suspend fun deleteModel() {
        runtime.unload()
        store.delete()
        refresh()
    }

    override suspend fun interpret(
        turns: List<Pair<String, String>>,
        tools: List<ToolSpec>
    ): NeedleOutcome = interpret(turns, tools, 256)

    suspend fun interpret(
        turns: List<Pair<String, String>>,
        tools: List<ToolSpec>,
        maxTokens: Int
    ): NeedleOutcome {
        val snapshot = _state.value
        if (snapshot.state != ModelState.READY) {
            return NeedleOutcome.Unavailable(snapshot.state, snapshot.describe())
        }
        val result = runtime.complete(
            messagesJson = NeedleProtocol.messagesJson(turns),
            toolsJson = NeedleProtocol.toolsJson(tools).takeIf { tools.isNotEmpty() },
            optionsJson = NeedleProtocol.optionsJson(maxTokens = maxTokens)
        )
        return result.fold(
            onSuccess = { raw -> NeedleProtocol.parse(raw) },
            onFailure = { error ->
                NeedleOutcome.Unavailable(
                    ModelState.ERROR,
                    error.message ?: "The engine failed during inference"
                )
            }
        )
    }

    override suspend fun embed(text: String): FloatArray? =
        if (_state.value.state == ModelState.READY) runtime.embed(text).getOrNull() else null

    fun modelsDirectory(): String = store.modelsDir().absolutePath
}
