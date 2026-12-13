package com.myaiphone.ai

/**
 * Free-model determination driven only by real metadata.
 *
 * OpenRouter publishes per-token prices, so a model is free when both prompt and
 * completion prices are exactly zero. Groq publishes no per-model pricing, so its
 * catalog can only be marked free through an operator-verified allowlist; we never
 * guess.
 */
object FreeModelFilter {

    fun isFreeByPricing(model: ModelInfo): Boolean {
        val prompt = model.promptPricePerMillion
        val completion = model.completionPricePerMillion
        // Missing pricing metadata means "unknown", never "free".
        if (prompt == null || completion == null) return false
        return prompt == 0.0 && completion == 0.0
    }

    fun verifiedFreeModels(catalog: ModelCatalog): List<ModelInfo> = when (catalog.freeVerification) {
        FreeVerification.PRICING_METADATA ->
            catalog.models.filter { it.free && isFreeByPricing(it) }
        FreeVerification.OPERATOR_ALLOWLIST ->
            catalog.models.filter { it.free }
        FreeVerification.UNAVAILABLE -> emptyList()
    }

    fun defaultFreeSelection(catalog: ModelCatalog, preferredId: String?): ModelInfo? {
        val candidates = verifiedFreeModels(catalog)
        if (candidates.isEmpty()) return null
        preferredId?.let { id -> candidates.firstOrNull { it.id == id }?.let { return it } }
        // Prefer models that can call tools, then the largest context window.
        return candidates.sortedWith(
            compareByDescending<ModelInfo> { it.supportsTools }
                .thenByDescending { it.contextLength ?: 0 }
        ).first()
    }
}
