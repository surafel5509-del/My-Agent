package com.myaiphone.data.remote

import com.myaiphone.BuildConfig

data class SupabaseConfig(val url: String, val anonKey: String) {

    val isConfigured: Boolean
        get() = url.startsWith("https://") && url.length > 12 && anonKey.length > 40

    val authBase: String get() = "${url.trimEnd('/')}/auth/v1"
    val restBase: String get() = "${url.trimEnd('/')}/rest/v1"
    val functionsBase: String get() = "${url.trimEnd('/')}/functions/v1"

    companion object {
        fun fromBuild(): SupabaseConfig = SupabaseConfig(
            url = BuildConfig.SUPABASE_URL,
            anonKey = BuildConfig.SUPABASE_ANON_KEY
        )
    }
}
