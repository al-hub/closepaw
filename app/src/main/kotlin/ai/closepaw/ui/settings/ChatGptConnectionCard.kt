package ai.closepaw.ui.settings

import ai.closepaw.BuildConfig
import ai.closepaw.chatgpt.AndroidOpenAiTunnelBinaryResolver
import ai.closepaw.chatgpt.McpExecutionSettings
import ai.closepaw.chatgpt.McpLocalRouting
import androidx.compose.material3.Switch
import ai.closepaw.chatgpt.ChatGptMcpService
import ai.closepaw.chatgpt.SecureMcpTunnelConfigStore
import ai.closepaw.chatgpt.SecureMcpTunnelDiagnostics
import ai.closepaw.chatgpt.SecureMcpTunnelProbe
import ai.closepaw.ui.theme.closePaw
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ChatGptConnectionCard() {
    val context = LocalContext.current
    val localOnlyCandidate = McpLocalRouting.isCaptureCandidate(BuildConfig.APPLICATION_ID)
    val state by ChatGptMcpService.connectionState.collectAsState()
    val scope = rememberCoroutineScope()
    val executionSettings = remember(context) { McpExecutionSettings(context) }
    var executionEnabled by remember { mutableStateOf(executionSettings.enabled) }
    var genericControlEnabled by remember { mutableStateOf(executionSettings.genericControlEnabled) }
    var geminiDraftEnabled by remember { mutableStateOf(executionSettings.geminiDraftEnabled) }
    var geminiQuestionEnabled by remember { mutableStateOf(executionSettings.geminiQuestionEnabled) }
    var tailscaleRecoveryEnabled by remember { mutableStateOf(executionSettings.tailscaleRecoveryEnabled) }
    val configStore = remember(context) { SecureMcpTunnelConfigStore(context.applicationContext) }
    var configuredTunnelId by remember {
        mutableStateOf(runCatching { configStore.load()?.tunnelId }.getOrNull())
    }
    var editingSecureTunnel by remember { mutableStateOf(false) }
    var confirmCandidateSecure by remember { mutableStateOf(false) }
    var releaseTunnelIdInput by remember { mutableStateOf("") }
    var tunnelIdInput by remember { mutableStateOf(configuredTunnelId.orEmpty()) }
    var runtimeKeyInput by remember { mutableStateOf("") }
    var configMessage by remember { mutableStateOf<String?>(null) }
    var secureTunnelProbe by remember { mutableStateOf<String?>(null) }
    var secureTunnelDiagnostics by remember { mutableStateOf<String?>(null) }

    SettingsCard {
        Text(
            text = "App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "ChatGPT Voice",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = state.phase,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.transport?.let { transport ->
            Text(
                text = transport,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (localOnlyCandidate) {
            Text("Connect starts local MCP. A Debug Secure Tunnel starts only after you confirm.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("Connect resumes automatically after app launch, reboot, or a temporary connection failure. Stop keeps it paused until you press Connect.", style = MaterialTheme.typography.bodySmall)
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Allow ChatGPT Termux execution", modifier = Modifier.weight(1f))
            Switch(checked = executionEnabled, onCheckedChange = {
                executionSettings.enabled = it; executionEnabled = it
            })
        }
        Text("When enabled, your private connection can run commands and change Termux files. Keep the connection URL private. Turning this off blocks new execution; running jobs continue.", style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Allow ChatGPT Android screen control", modifier = Modifier.weight(1f))
            Switch(checked = genericControlEnabled, onCheckedChange = {
                executionSettings.genericControlEnabled = it; genericControlEnabled = it
            })
        }
        Text("Lets ChatGPT read the current screen and perform the taps, text input, navigation and scrolling you request. Unlock the phone and keep the target screen visible. Protected apps and authentication screens are excluded. Turning this off blocks new actions; past app effects remain.", style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Allow ChatGPT Gemini draft input", modifier = Modifier.weight(1f))
            Switch(checked = geminiDraftEnabled, onCheckedChange = {
                executionSettings.geminiDraftEnabled = it; geminiDraftEnabled = it
            })
        }
        Text("Adds text only to an empty Gemini input. Does not press Send. Unlock the phone first; existing drafts are preserved.", style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Allow ChatGPT Gemini questions", modifier = Modifier.weight(1f))
            Switch(checked = geminiQuestionEnabled, onCheckedChange = {
                executionSettings.geminiQuestionEnabled = it; geminiQuestionEnabled = it
            })
        }
        Text("Allows questions you request to be sent to Gemini, then reads the new reply. Existing drafts are preserved. Turning this off stops observation and blocks further sends; Gemini may continue generating a question already sent.", style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Allow ChatGPT Tailscale recovery", modifier = Modifier.weight(1f))
            Switch(checked = tailscaleRecoveryEnabled, onCheckedChange = {
                executionSettings.tailscaleRecoveryEnabled = it; tailscaleRecoveryEnabled = it
            })
        }
        Text("Allows a Tailscale connection request for a private-network task, followed by a target connection check. Installation, login or VPN approval may need your action. Commands are not replayed; an active VPN is not replaced.", style = MaterialTheme.typography.bodySmall)
        state.publicMcpUrl?.let { url ->
            SelectionContainer {
                Text(
                    text = url,
                    style = MaterialTheme.closePaw.monoSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        state.tunnelId?.let { tunnelId ->
            SelectionContainer {
                Text(
                    text = tunnelId,
                    style = MaterialTheme.closePaw.monoSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        state.error?.let { error ->
            Text(
                text = "Tunnel: $error",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        configuredTunnelId?.let { tunnelId ->
            Text(
                text = "Secure tunnel configured: $tunnelId",
                style = MaterialTheme.closePaw.monoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        configMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (editingSecureTunnel) {
            OutlinedTextField(
                value = tunnelIdInput,
                onValueChange = { tunnelIdInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Tunnel ID") },
                singleLine = true,
            )
            OutlinedTextField(
                value = runtimeKeyInput,
                onValueChange = { runtimeKeyInput = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Runtime API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                OutlinedButton(onClick = {
                    editingSecureTunnel = false
                    runtimeKeyInput = ""
                    configMessage = null
                }) {
                    Text("Cancel")
                }
                Button(onClick = {
                    runCatching { configStore.save(tunnelIdInput, runtimeKeyInput) }
                        .onSuccess {
                            configuredTunnelId = tunnelIdInput.trim()
                            runtimeKeyInput = ""
                            editingSecureTunnel = false
                            configMessage = "Saved securely. Stop and reconnect to switch transport."
                            scope.launch { ChatGptMcpService.restore(context.applicationContext) }
                        }
                        .onFailure { error ->
                            configMessage = error.message ?: "Could not save secure tunnel settings."
                        }
                }) {
                    Text("Save secure tunnel")
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (configuredTunnelId != null) {
                    OutlinedButton(onClick = {
                        configStore.clear()
                        configuredTunnelId = null
                        tunnelIdInput = ""
                        runtimeKeyInput = ""
                        configMessage = "Secure tunnel config cleared. Reconnect to use Quick Tunnel."
                    }) {
                        Text("Clear Secure Tunnel")
                    }
                }
                OutlinedButton(onClick = {
                    tunnelIdInput = configuredTunnelId.orEmpty()
                    runtimeKeyInput = ""
                    configMessage = null
                    editingSecureTunnel = true
                }) {
                    Text(if (configuredTunnelId == null) "Configure Secure Tunnel" else "Replace Secure Tunnel")
                }
            }
        }

        secureTunnelProbe?.let { result ->
            Text(
                text = result,
                style = MaterialTheme.closePaw.monoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        secureTunnelDiagnostics?.let { result ->
            SelectionContainer {
                Text(
                    text = result,
                    style = MaterialTheme.closePaw.monoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            OutlinedButton(
                enabled = !localOnlyCandidate,
                onClick = {
                    secureTunnelProbe = "Probing Android secure tunnel runtime…"
                    scope.launch {
                        val result = SecureMcpTunnelProbe(
                            AndroidOpenAiTunnelBinaryResolver(context)
                        ).run()
                        secureTunnelProbe = result.summary
                    }
                }
            ) {
                Text("Secure Tunnel Probe")
            }
            OutlinedButton(
                enabled = !localOnlyCandidate,
                onClick = {
                    secureTunnelDiagnostics = "Running secure tunnel diagnostics…"
                    scope.launch {
                        secureTunnelDiagnostics = withContext(Dispatchers.IO) { SecureMcpTunnelDiagnostics().run().summary }
                    }
                }
            ) {
                Text("Tunnel Diagnostics")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.running) {
                OutlinedButton(onClick = {
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        withContext(NonCancellable + Dispatchers.IO) { ChatGptMcpService.stop(context.applicationContext) }
                    }
                }) {
                    Text("Stop")
                }
            } else {
                Button(onClick = { scope.launch(Dispatchers.IO) { ChatGptMcpService.start(context.applicationContext) } }) {
                    Text("Connect")
                }
            }
        }
        if (BuildConfig.DEBUG && localOnlyCandidate && !state.running && configuredTunnelId != null && !editingSecureTunnel) {
            OutlinedButton(onClick = { confirmCandidateSecure = true }) {
                Text("Start Debug Secure Tunnel")
            }
        }
        if (confirmCandidateSecure) {
            val canStart = ChatGptMcpService.hasDistinctCandidateTunnel(configuredTunnelId, releaseTunnelIdInput)
            AlertDialog(
                onDismissRequest = {
                    confirmCandidateSecure = false
                    releaseTunnelIdInput = ""
                },
                title = { Text("Start Debug Secure Tunnel?") },
                text = {
                    OutlinedTextField(
                        value = releaseTunnelIdInput,
                        onValueChange = { releaseTunnelIdInput = it },
                        label = { Text("Current Release Tunnel ID") },
                        supportingText = { Text("Compared once with the saved Debug Tunnel ID. Never enter an API key.") },
                        singleLine = true,
                    )
                },
                dismissButton = {
                    TextButton(onClick = {
                        confirmCandidateSecure = false
                        releaseTunnelIdInput = ""
                    }) { Text("Cancel") }
                },
                confirmButton = {
                    TextButton(enabled = canStart, onClick = {
                        val releaseId = releaseTunnelIdInput
                        confirmCandidateSecure = false
                        releaseTunnelIdInput = ""
                        scope.launch(Dispatchers.IO) {
                            ChatGptMcpService.startCandidateSecure(context.applicationContext, releaseId)
                        }
                    }) { Text("Start") }
                },
            )
        }
    }
}
