package com.myaiphone.data.repo

import com.myaiphone.ai.EdgeClient
import com.myaiphone.ai.FreeModelFilter
import com.myaiphone.ai.LocalGateway
import com.myaiphone.ai.ModelCatalog
import com.myaiphone.ai.ModelInfo
import com.myaiphone.ai.Provider
import com.myaiphone.core.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Model catalog with a short-lived cache: provider APIs are not polled, and a manual
 * refresh always bypasses the cache.
 */
class ModelRepository(
    private val edge: EdgeClient,
    private val local: LocalGateway? = null
) {

    private data class Cached(val catalog: ModelCatalog, val atMillis: Long)

    private val cache = mutableMapOf<Provider, Cached>()
    private val mutex = Mutex()
    private val ttlMillis = 10 * 60 * 1000L

    suspend fun catalog(provider: Provider, forceRefresh: Boolean = false): ModelCatalog = mutex.withLock {
        val cached = cache[provider]
        val now = System.currentTimeMillis()
        if (!forceRefresh && cached != null && now - cached.atMillis < ttlMillis) {
            return cached.catalog
        }
        // With a user-supplied key we ask the provider directly; otherwise the app's
        // Edge Function supplies the catalog (keeping server keys server-side).
        val fresh = if (local != null && local.hasKey(provider)) {
            local.fetchModels(provider)
        } else {
            edge.fetchModels(provider)
        }
        cache[provider] = Cached(fresh, now)
        Log.d("Loaded ${fresh.models.size} models for ${provider.id} (${fresh.verification})")
        fresh
    }

    fun cachedCatalog(provider: Provider): ModelCatalog? = cache[provider]?.catalog

    /**
     * Resolves the model to use. Only ever returns a model that exists in the live
     * catalog; a verified free model is chosen only when auto-selection is enabled.
     */
    suspend fun resolveModel(
        provider: Provider,
        preferredId: String?,
        preferredFreeId: String?,
        autoFree: Boolean
    ): Result<ModelInfo> {
        val catalog = try {
            catalog(provider)
        } catch (t: Throwable) {
            return Result.failure(t)
        }
        preferredId?.let { id ->
            catalog.find(id)?.let { return Result.success(it) }
        }
        if (autoFree) {
            val free = FreeModelFilter.defaultFreeSelection(catalog, preferredFreeId)
            if (free != null) return Result.success(free)
            return Result.failure(
                IllegalStateException(
                    "No verified free model is available for ${provider.label} right now. " +
                        "Pick a model manually; nothing was switched automatically."
                )
            )
        }
        return Result.failure(
            IllegalStateException("Choose a ${provider.label} model to start chatting.")
        )
    }

    suspend fun verifiedFree(provider: Provider): List<ModelInfo> =
        FreeModelFilter.verifiedFreeModels(catalog(provider))
}
