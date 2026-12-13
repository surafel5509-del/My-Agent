package com.myaiphone.ai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ModelInfo(
    val id: String,
    @SerialName("name") val name: String = "",
    @SerialName("provider") val provider: String = "",
    @SerialName("context_length") val contextLength: Int? = null,
    @SerialName("prompt_price_per_million") val promptPricePerMillion: Double? = null,
    @SerialName("completion_price_per_million") val completionPricePerMillion: Double? = null,
    @SerialName("supports_tools") val supportsTools: Boolean = false,
    @SerialName("free") val free: Boolean = false,
    @SerialName("free_reason") val freeReason: String? = null,
    @SerialName("description") val description: String? = null
) {
    val displayName: String get() = name.ifBlank { id }

    fun priceLabel(): String? {
        if (free) return null
        val pin = promptPricePerMillion ?: return null
        val pout = completionPricePerMillion ?: return null
        return "$${trim(pin)} / $${trim(pout)} per 1M tokens"
    }

    private fun trim(v: Double): String = when {
        v == 0.0 -> "0"
        v >= 1 -> String.format("%.2f", v)
        else -> String.format("%.4f", v).trimEnd('0').trimEnd('.')
    }
}

@Serializable
data class ModelCatalog(
    @SerialName("provider") val provider: String = "",
    @SerialName("fetched_at") val fetchedAt: String? = null,
    @SerialName("verification") val verification: String = FreeVerification.UNAVAILABLE.wire,
    @SerialName("note") val note: String? = null,
    @SerialName("models") val models: List<ModelInfo> = emptyList()
) {
    val freeVerification: FreeVerification get() = FreeVerification.fromWire(verification)

    val verifiedFreeModels: List<ModelInfo>
        get() = if (freeVerification == FreeVerification.UNAVAILABLE) emptyList()
        else models.filter { it.free }

    fun find(id: String): ModelInfo? = models.firstOrNull { it.id == id }
}
