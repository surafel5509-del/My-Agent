package com.myaiphone.app.ai

/** Supported direct-to-provider integrations. Provider IDs are local preference keys, not credentials. */
enum class AiProvider(val id: String, val displayName: String) {
    GROQ("groq", "Groq"),
    OPENROUTER("openrouter", "OpenRouter");

    companion object {
        fun fromId(id: String?): AiProvider = values().firstOrNull { it.id == id } ?: OPENROUTER
    }
}

data class ModelInfo(
    val id: String,
    val name: String,
    val promptPrice: String? = null,
    val completionPrice: String? = null,
    val contextLength: Int? = null,
    val capabilities: List<String> = emptyList(),
    val rawJson: String = ""
) {
    /** A model is free only when the catalog explicitly reports both prices as numeric zero. */
    val verifiedFree: Boolean
        get() = isZeroPrice(promptPrice) && isZeroPrice(completionPrice)

    private fun isZeroPrice(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        return value.toBigDecimalOrNull()?.compareTo(java.math.BigDecimal.ZERO) == 0
    }
}

data class SelectedModel(val id: String, val name: String)
