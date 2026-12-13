package com.myaiphone.app.ai

import android.os.Handler
import android.os.Looper
import com.myaiphone.app.data.LocalDatabase
import java.util.concurrent.Executors

/** Fetches live catalogs and persists only provider-supplied metadata in the local SQLite cache. */
class ModelDiscoveryManager(
    private val client: AiClient,
    private val database: LocalDatabase
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun cached(provider: AiProvider): List<ModelInfo> = database.cachedModels(provider)

    fun refresh(provider: AiProvider, apiKey: String?, callback: (Result<List<ModelInfo>>) -> Unit) {
        executor.execute {
            val result = try {
                if (provider == AiProvider.GROQ && apiKey.isNullOrBlank()) {
                    throw IllegalStateException("Add a Groq API key in Settings before loading Groq models.")
                }
                val models = client.fetchModels(provider, apiKey)
                database.saveModels(provider, models)
                Result.success(models)
            } catch (e: Exception) {
                Result.failure(e)
            }
            main.post { callback(result) }
        }
    }
}
