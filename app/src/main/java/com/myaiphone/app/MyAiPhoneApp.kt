package com.myaiphone.app

import android.app.Application
import com.myaiphone.app.agent.AgentEngine
import com.myaiphone.app.ai.AiClient
import com.myaiphone.app.ai.ModelDiscoveryManager
import com.myaiphone.app.data.AppSettings
import com.myaiphone.app.data.LocalDatabase
import com.myaiphone.app.security.SecretStore
import com.myaiphone.app.voice.VoiceOutput

class MyAiPhoneApp : Application() {
    val settings: AppSettings by lazy { AppSettings(this) }
    val database: LocalDatabase by lazy { LocalDatabase(this) }
    val secrets: SecretStore by lazy { SecretStore(this) }
    val aiClient: AiClient by lazy { AiClient() }
    val modelDiscovery: ModelDiscoveryManager by lazy { ModelDiscoveryManager(aiClient, database) }
    val agent: AgentEngine by lazy { AgentEngine(this, settings, secrets, database, aiClient) }
    val voiceOutput: VoiceOutput by lazy { VoiceOutput(this) }
}
