package com.myaiphone.local

import com.cactus.CactusJNI
import com.cactus.CactusTokenCallback
import com.myaiphone.core.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Owns the native Cactus engine handle.
 *
 * The library is loaded lazily and *optionally*: if `libcactus_engine.so` is not
 * packaged for the device ABI, every entry point reports
 * [ModelState.RUNTIME_UNAVAILABLE] instead of crashing. Buffers and error handling
 * follow the upstream Kotlin binding (`bindings/kotlin/Cactus.android.kt`): 1 MiB text
 * buffer, `FloatArray(4096)` embeddings, `rc < 0` → `nativeGetLastError()`.
 */
class CactusRuntime {

    private var handle: Long = 0L
    private val lock = Any()

    val isLibraryLoaded: Boolean get() = loaded

    suspend fun load(modelPath: String): Result<Long> = withContext(Dispatchers.Default) {
        synchronized(lock) {
            if (!ensureLibrary()) {
                return@withContext Result.failure(
                    IllegalStateException("libcactus_engine.so is not available for this device ABI")
                )
            }
            if (handle != 0L) destroyLocked()
            val started = System.currentTimeMillis()
            val started_handle = runCatching { CactusJNI.nativeInit(modelPath, null, true) }
                .getOrElse { error ->
                    return@withContext Result.failure(error)
                }
            if (started_handle == 0L) {
                val message = runCatching { CactusJNI.nativeGetLastError() }.getOrNull()
                return@withContext Result.failure(
                    IllegalStateException(message?.ifBlank { null } ?: "cactus_init returned 0")
                )
            }
            handle = started_handle
            Log.i("Cactus engine loaded in ${System.currentTimeMillis() - started} ms")
            Result.success(started_handle)
        }
    }

    val isLoaded: Boolean get() = handle != 0L

    suspend fun complete(
        messagesJson: String,
        toolsJson: String?,
        optionsJson: String?,
        onToken: ((String, Int) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.Default) {
        synchronized(lock) {
            if (handle == 0L) return@withContext Result.failure(IllegalStateException("No model is loaded"))
            val buffer = ByteArray(TEXT_BUFFER)
            val callback = onToken?.let { sink ->
                object : CactusTokenCallback {
                    override fun onToken(token: String, tokenId: Int) = sink(token, tokenId)
                }
            }
            val rc = runCatching {
                CactusJNI.nativeComplete(handle, messagesJson, buffer, optionsJson, toolsJson, callback, null)
            }.getOrElse { error -> return@withContext Result.failure(error) }
            if (rc < 0) {
                return@withContext Result.failure(IllegalStateException(lastError()))
            }
            Result.success(buffer.decodeToString().trimEnd('\u0000'))
        }
    }

    suspend fun embed(text: String): Result<FloatArray> = withContext(Dispatchers.Default) {
        synchronized(lock) {
            if (handle == 0L) return@withContext Result.failure(IllegalStateException("No model is loaded"))
            val buffer = FloatArray(EMBEDDING_BUFFER)
            val dim = LongArray(1)
            val rc = runCatching { CactusJNI.nativeEmbed(handle, text, buffer, dim, true) }
                .getOrElse { error -> return@withContext Result.failure(error) }
            if (rc < 0) return@withContext Result.failure(IllegalStateException(lastError()))
            val size = dim[0].toInt()
            if (size <= 0 || size > buffer.size) {
                return@withContext Result.failure(IllegalStateException("cactus_embed returned dimension $size"))
            }
            Result.success(buffer.copyOf(size))
        }
    }

    suspend fun reset() = withContext(Dispatchers.Default) {
        synchronized(lock) { if (handle != 0L) runCatching { CactusJNI.nativeReset(handle) } }
    }

    suspend fun stop() = withContext(Dispatchers.Default) {
        synchronized(lock) { if (handle != 0L) runCatching { CactusJNI.nativeStop(handle) } }
    }

    suspend fun unload() = withContext(Dispatchers.Default) {
        synchronized(lock) { destroyLocked() }
    }

    private fun destroyLocked() {
        if (handle == 0L) return
        runCatching { CactusJNI.nativeDestroy(handle) }
            .onFailure { Log.w("cactus_destroy failed", it) }
        handle = 0L
    }

    private fun lastError(): String =
        runCatching { CactusJNI.nativeGetLastError() }.getOrNull()?.ifBlank { null }
            ?: "The Cactus engine reported an error (rc < 0)"

    /**
     * The Android build of the engine ships as `libcactus_engine.so`
     * (`engine/android/README.md`); some platform downloads name it `libcactus.so`,
     * so both are tried before reporting the runtime as unavailable.
     */
    private fun ensureLibrary(): Boolean {
        if (loaded) return true
        LIBRARY_NAMES.forEach { name ->
            val ok = runCatching {
                System.loadLibrary(name)
                true
            }.getOrDefault(false)
            if (ok) {
                loaded = true
                loadedName = name
                return true
            }
        }
        Log.w("No Cactus engine library could be loaded (tried ${LIBRARY_NAMES.joinToString()})")
        return false
    }

    private companion object {
        @Volatile
        var loaded = false

        const val TEXT_BUFFER = 1024 * 1024
        const val EMBEDDING_BUFFER = 4096
        val LIBRARY_NAMES = listOf("cactus_engine", "cactus")

        @Volatile
        var loadedName: String? = null
    }
}
