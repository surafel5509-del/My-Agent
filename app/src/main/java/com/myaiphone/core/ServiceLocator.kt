package com.myaiphone.core

import android.content.Context
import com.myaiphone.agent.AgentEngine
import com.myaiphone.ai.EdgeClient
import com.myaiphone.ai.LocalGateway
import com.myaiphone.ai.RoutingGateway
import com.myaiphone.data.local.AppDatabase
import com.myaiphone.data.remote.SessionStore
import com.myaiphone.data.remote.SupabaseAuth
import com.myaiphone.data.remote.SupabaseConfig
import com.myaiphone.data.repo.CloudRepository
import com.myaiphone.data.repo.AgentRepository
import com.myaiphone.data.repo.ConversationRepository
import com.myaiphone.data.repo.ModelRepository
import com.myaiphone.integrations.McpClient
import com.myaiphone.phone.PhoneActionManager

/**
 * Small manual DI container. Avoiding a full DI framework keeps startup fast on an
 * Android 8 phone (no annotation scanning, no reflection graphs).
 */
object ServiceLocator {

    lateinit var config: SupabaseConfig
        private set
    lateinit var sessionStore: SessionStore
        private set
    lateinit var auth: SupabaseAuth
        private set
    lateinit var edge: EdgeClient
        private set
    lateinit var apiKeys: ApiKeys
        private set
    lateinit var gateway: RoutingGateway
        private set
    lateinit var localGateway: LocalGateway
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var conversations: ConversationRepository
        private set
    lateinit var models: ModelRepository
        private set
    lateinit var cloud: CloudRepository
        private set
    lateinit var phoneActions: PhoneActionManager
        private set
    lateinit var agent: AgentEngine
        private set
    lateinit var agentRepo: AgentRepository
        private set
    lateinit var onDeviceModel: com.myaiphone.local.OnDeviceModel
        private set
    lateinit var memory: com.myaiphone.local.MemoryRepository
        private set
    val offlineAssistant: com.myaiphone.local.OfflineAssistant by lazy {
        com.myaiphone.local.OfflineAssistant(
            brain = onDeviceModel,
            tools = phoneActions,
            memory = memory
        )
    }
    lateinit var mcpClient: McpClient
        private set
    val taskRunner: com.myaiphone.agent.AgentTaskRunner by lazy {
        com.myaiphone.agent.AgentTaskRunner(
            repo = agentRepo,
            gateway = gateway,
            phoneTools = phoneActions,
            mcpClient = mcpClient
        )
    }
    val assistant: com.myaiphone.agent.AssistantController by lazy { com.myaiphone.agent.AssistantController() }

    private lateinit var appContext: Context

    fun init(context: Context) {
        if (::auth.isInitialized) return
        appContext = context.applicationContext

        config = SupabaseConfig.fromBuild()
        sessionStore = SessionStore(appContext)
        auth = SupabaseAuth(config, sessionStore)
        edge = EdgeClient(config, auth)
        apiKeys = ApiKeys(appContext)
        localGateway = LocalGateway(apiKeys)
        gateway = RoutingGateway(
            keys = apiKeys,
            local = localGateway,
            remote = object : com.myaiphone.agent.AiGateway {
                override suspend fun stream(
                    request: com.myaiphone.ai.ChatRequest,
                    onDelta: suspend (String) -> Unit
                ) = edge.stream(request, onDelta)
            }
        )
        database = AppDatabase.get(appContext)
        conversations = ConversationRepository(database.conversations(), database.messages())
        models = ModelRepository(edge, localGateway)
        cloud = CloudRepository(config, auth)
        phoneActions = PhoneActionManager(appContext, database.actionLogs())
        agent = AgentEngine(gateway = gateway, tools = phoneActions)
        agentRepo = AgentRepository(config, auth)
        mcpClient = McpClient(config, auth)
        onDeviceModel = com.myaiphone.local.OnDeviceModel(appContext)
        memory = com.myaiphone.local.MemoryRepository(database.localMemory())
    }

    fun context(): Context = appContext
}
