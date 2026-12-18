package com.myaiphone.ai

import com.myaiphone.core.Prefs

enum class Provider(val id: String, val label: String, val docsUrl: String) {
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/docs"),
    GROQ("groq", "Groq", "https://console.groq.com/docs");

    companion object {
        fun fromId(id: String?): Provider = when (id) {
            GROQ.id -> GROQ
            else -> OPENROUTER
        }

        fun current(): Provider = fromId(Prefs.provider())
    }
}

/**
 * How the provider's free-tier status could be verified for this catalog.
 * Groq does not publish per-model pricing in its API, so we never invent a free flag.
 */
enum class FreeVerification(val wire: String) {
    PRICING_METADATA("pricing_metadata"),
    OPERATOR_ALLOWLIST("operator_allowlist"),
    UNAVAILABLE("unavailable");

    companion object {
        fun fromWire(value: String?): FreeVerification =
            entries.firstOrNull { it.wire == value } ?: UNAVAILABLE
    }
}
