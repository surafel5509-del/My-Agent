package com.myaiphone.ui.ondevice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.myaiphone.core.Prefs
import com.myaiphone.core.ServiceLocator
import com.myaiphone.local.ModelState
import com.myaiphone.local.ModelSnapshot
import com.myaiphone.local.OfflineAssistant
import com.myaiphone.phone.RiskLevel
import com.myaiphone.phone.ToolArguments
import com.myaiphone.phone.ToolDefinition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * On-device screen: model status, honest controls, and the fully offline assistant
 * (local templates + Needle 3 tool calls + local memory). Nothing here calls a network
 * API except the explicit "copy instructions" text.
 */
class OnDeviceActivity : ComponentActivity() {

    private data class Message(val fromUser: Boolean, val text: String, val verified: Boolean = false)

    private val messages = mutableStateListOf(
        Message(
            fromUser = false,
            text = "This screen runs entirely on the phone. Ask for an action, or say \"remember …\" to store something locally."
        )
    )
    private var snapshot by mutableStateOf(ModelSnapshot())
    private var busy by mutableStateOf(false)
    private var memoryCount by mutableStateOf(0)
    private var pendingTool by mutableStateOf<PendingApproval?>(null)
    private var gate: CompletableDeferred<Boolean>? = null

    private data class PendingApproval(
        val level: Int,
        val tool: String,
        val summary: String,
        val target: String?
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OnDeviceTheme {
                OnDeviceScreen()
            }
        }
        lifecycleScope.launch { refresh() }
    }

    private suspend fun refresh() {
        val model = ServiceLocator.onDeviceModel
        withContext(Dispatchers.IO) {
            model.refresh()
            runCatching { ServiceLocator.memory.count() }.onSuccess { memoryCount = it }
        }
        snapshot = model.state.value
    }

    private fun runModelAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                block()
            } finally {
                busy = false
                refresh()
            }
        }
    }

    private fun send(text: String) {
        if (text.isBlank() || busy) return
        messages.add(Message(fromUser = true, text = text))
        busy = true
        lifecycleScope.launch {
            val reply = ServiceLocator.offlineAssistant.respond(
                input = text,
                confirm = { definition, args -> askForApproval(definition, args) },
                language = if (Prefs.appLanguage() == com.myaiphone.core.AppLanguage.AMHARIC) "am" else "auto"
            )
            messages.add(Message(fromUser = false, text = reply.text, verified = reply.verified))
            busy = false
            runCatching { ServiceLocator.memory.count() }.onSuccess { memoryCount = it }
        }
    }

    private suspend fun askForApproval(definition: ToolDefinition, args: ToolArguments): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        gate = deferred
        pendingTool = PendingApproval(
            level = if (definition.risk == RiskLevel.SENSITIVE) 3 else 1,
            tool = definition.name,
            summary = definition.summarize(args),
            target = args.keys().joinToString(", ")
        )
        val decision = deferred.await()
        pendingTool = null
        gate = null
        return decision
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun OnDeviceScreen() {
        val listState = rememberLazyListState()
        var input by remember { mutableStateOf("") }

        LaunchedEffect(messages.size) {
            if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("On-device AI", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (snapshot.state == ModelState.READY) "Needle 3 · fully offline"
                                else "Needle 3 · ${snapshot.state.wire.replace('_', ' ')}",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        Icon(
                            Icons.Filled.CloudOff,
                            contentDescription = "No cloud calls",
                            tint = OnDeviceColors.Mint,
                            modifier = Modifier.padding(end = 16.dp)
                        )
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .imePadding()
            ) {
                ModelCard()
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(messages) { message -> MessageBubble(message) }
                }
                Composer(input, busy) { value ->
                    input = ""
                    send(value)
                }
            }
        }

        pendingTool?.let { request ->
            AlertDialog(
                onDismissRequest = { gate?.complete(false) },
                title = { Text("Approve level ${request.level} action?") },
                text = {
                    Column {
                        Text(request.summary)
                        Spacer(Modifier.height(6.dp))
                        Text(request.tool, style = MaterialTheme.typography.labelMedium)
                        request.target?.takeIf { it.isNotBlank() }?.let {
                            Text("Arguments: $it", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { gate?.complete(true) }) { Text("Approve") }
                },
                dismissButton = {
                    TextButton(onClick = { gate?.complete(false) }) { Text("Reject") }
                }
            )
        }
    }

    @Composable
    private fun ModelCard() {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (snapshot.state == ModelState.READY) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = if (snapshot.state == ModelState.READY) OnDeviceColors.Mint else OnDeviceColors.Amber
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(snapshot.describe(), fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    buildString {
                        append("ABI ${snapshot.abi.ifBlank { "unknown" }}")
                        if (snapshot.bytes > 0) append(" · ${"%.1f".format(Locale.US, snapshot.bytes / 1_048_576.0)} MB")
                        snapshot.loadMillis?.let { append(" · loaded in $it ms") }
                    },
                    style = MaterialTheme.typography.labelSmall
                )
                val checksum = snapshot.checksum
                if (checksum != null) {
                    Text(
                        "SHA-256 ${checksum.take(16)}… ${if (snapshot.checksumValid) "verified" else "MISMATCH"}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (snapshot.checksumValid) OnDeviceColors.Mint else OnDeviceColors.Red
                    )
                }
                snapshot.message?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        enabled = !busy,
                        onClick = {
                            runModelAction { ServiceLocator.onDeviceModel.installAndLoad() }
                        }
                    ) { Text(if (snapshot.state == ModelState.READY) "Reload" else "Load model") }
                    OutlinedButton(
                        enabled = !busy && snapshot.state == ModelState.READY,
                        onClick = { runModelAction { ServiceLocator.onDeviceModel.unload() } }
                    ) { Text("Unload") }
                    TextButton(
                        enabled = !busy,
                        onClick = { runModelAction { ServiceLocator.onDeviceModel.refresh() } }
                    ) { Text("Refresh") }
                }
                Text(
                    "Archive path: ${ServiceLocator.onDeviceModel.modelsDirectory()}/needle3.cact",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    "Memory: $memoryCount note(s) stored on this phone",
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }

    @Composable
    private fun MessageBubble(message: Message) {
        val isUser = message.fromUser
        Surface(
            color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(if (isUser) 18.dp else 18.dp),
            modifier = Modifier.fillMaxWidth(0.92f)
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(message.text)
                if (message.verified) {
                    Spacer(Modifier.height(4.dp))
                    Text("verified by the tool result", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }

    @Composable
    private fun Composer(value: String, sending: Boolean, onSend: (String) -> Unit) {
        var text by remember { mutableStateOf(value) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Ask or command…") },
                maxLines = 4,
                shape = RoundedCornerShape(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(
                enabled = !sending && text.isNotBlank(),
                onClick = {
                    val out = text
                    text = ""
                    onSend(out)
                }
            ) { Text(if (sending) "…" else "Send") }
        }
        Box(Modifier.fillMaxWidth())
    }
}
