package com.copilotremote

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.copilotremote.core.model.AccountInfo
import com.copilotremote.core.model.ChatMessage
import com.copilotremote.core.model.ClientWsMessage
import com.copilotremote.core.model.ConfigOption
import com.copilotremote.core.model.PendingElicitation
import com.copilotremote.core.model.PendingPermission
import com.copilotremote.core.model.ProjectFolder
import com.copilotremote.core.model.PromptAttachment
import com.copilotremote.core.model.ServerWsEvent
import com.copilotremote.core.model.SessionSummary
import com.copilotremote.core.network.ConnectionState
import com.copilotremote.core.network.GatewayApiClient
import com.copilotremote.core.network.GatewayWebSocketClient
import com.copilotremote.core.security.DeviceIdentity
import com.copilotremote.core.security.GatewayConfigStore
import com.copilotremote.core.security.HardwareIdentityManager
import com.copilotremote.feature.chat.ChatScreenState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val identityManager = HardwareIdentityManager()
    val configStore = GatewayConfigStore(app)
    val apiClient = GatewayApiClient(identityManager, configStore)
    val wsClient = GatewayWebSocketClient(apiClient, configStore)
    val identity: DeviceIdentity = identityManager.getOrCreateIdentity()

    private val _sessions = MutableStateFlow<List<SessionSummary>>(emptyList())
    val sessions: StateFlow<List<SessionSummary>> = _sessions.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _chatState = MutableStateFlow(ChatScreenState())
    val chatState: StateFlow<ChatScreenState> = _chatState.asStateFlow()

    private var pendingPromptAfterCreate: Pair<String, List<PromptAttachment>>? = null
    private var queuedWsMessage: ClientWsMessage? = null

    init {
        val cfg = configStore.load()
        _chatState.update {
            it.copy(
                activeAccount = cfg.lastAccount,
                selectedCwd = cfg.lastProjectPath,
            )
        }

        viewModelScope.launch {
            wsClient.connectionState.collect { conn ->
                _chatState.update { it.copy(connectionState = conn) }
                if (conn == ConnectionState.CONNECTED) {
                    val queued = queuedWsMessage
                    if (queued != null) {
                        queuedWsMessage = null
                        wsClient.send(queued)
                    }
                }
            }
        }
        viewModelScope.launch {
            wsClient.lastError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _chatState.update { it.copy(bannerError = err) }
                }
            }
        }
        viewModelScope.launch {
            wsClient.events.collect(::handleServerEvent)
        }

        if (cfg.isPaired && cfg.baseUrl.isNotBlank()) {
            connectAndBootstrap()
        }
    }

    fun connectAndBootstrap() {
        wsClient.connect()
        refreshBootstrap()
    }

    fun refreshBootstrap() {
        val cfg = configStore.load()
        if (!cfg.isPaired || cfg.baseUrl.isBlank()) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val boot = apiClient.fetchBootstrap()
                _sessions.value = boot.sessions
                _chatState.update { st ->
                    val chosenAccount = st.activeAccount.ifBlank { boot.activeAccount.orEmpty() }
                        .ifBlank { boot.accounts.firstOrNull()?.login.orEmpty() }
                    val chosenCwd = st.selectedCwd
                        .ifBlank { boot.projectsRoot }
                        .ifBlank { boot.projects.firstOrNull()?.path.orEmpty() }
                    st.copy(
                        accounts = boot.accounts,
                        projectsRoot = boot.projectsRoot,
                        projects = boot.projects,
                        activeAccount = chosenAccount,
                        selectedCwd = chosenCwd,
                    )
                }
            } catch (e: Exception) {
                _chatState.update { it.copy(bannerError = e.message) }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun startNewSession(cwdOverride: String? = null) {
        pendingPromptAfterCreate = null
        val targetCwd = cwdOverride ?: _chatState.value.selectedCwd
        if (cwdOverride != null) {
            configStore.updateLastProject(cwdOverride)
        }
        _chatState.update {
            it.copy(
                sessionId = null,
                sessionTitle = "Nueva sesión",
                selectedCwd = targetCwd,
                messages = emptyList(),
                pendingPermission = null,
                pendingElicitation = null,
                isAgentRunning = false,
                bannerError = null,
            )
        }
    }

    fun openSession(session: SessionSummary) {
        pendingPromptAfterCreate = null
        configStore.updateLastProject(session.cwd)
        _chatState.update {
            it.copy(
                sessionId = session.id,
                sessionTitle = session.title,
                selectedCwd = session.cwd,
                messages = emptyList(),
                pendingPermission = null,
                pendingElicitation = null,
                isAgentRunning = false,
                bannerError = null,
            )
        }
        // Fetch cached SQLite history immediately for snappy UI, while ACP loads live session
        viewModelScope.launch {
            runCatching { apiClient.fetchSessionHistory(session.id) }.onSuccess { hist ->
                if (_chatState.value.sessionId == session.id && _chatState.value.messages.isEmpty()) {
                    _chatState.update { it.copy(messages = hist) }
                }
            }
        }
        sendOrQueueWs(
            ClientWsMessage.LoadSession(
                sessionId = session.id,
                cwd = session.cwd,
                account = _chatState.value.activeAccount.ifBlank { null },
            ),
        )
    }

    private fun sendOrQueueWs(msg: ClientWsMessage) {
        if (!wsClient.send(msg)) {
            queuedWsMessage = msg
            wsClient.connect()
        }
    }

    fun sendPrompt(text: String, attachments: List<PromptAttachment>) {
        val trimmed = text.trim()
        // Handle local convenience slash commands before forwarding to Copilot ACP
        if (trimmed.startsWith("/")) {
            val parts = trimmed.split(Regex("\\s+"), limit = 2)
            val cmd = parts[0].lowercase()
            val arg = parts.getOrNull(1)?.trim().orEmpty()
            when (cmd) {
                "/new", "/clear" -> {
                    if (cmd == "/new") {
                        startNewSession()
                        return
                    }
                }
                "/plan" -> {
                    setConfigOption("mode", "https://agentclientprotocol.com/protocol/session-modes#plan")
                    return
                }
                "/autopilot" -> {
                    setConfigOption("mode", "https://agentclientprotocol.com/protocol/session-modes#autopilot")
                    return
                }
                "/agent" -> {
                    setConfigOption("mode", "https://agentclientprotocol.com/protocol/session-modes#agent")
                    return
                }
                "/account" -> {
                    if (arg.isNotBlank()) {
                        selectAccount(arg)
                        return
                    }
                }
            }
        }

        val st = _chatState.value
        val userMsg = ChatMessage(
            id = "u-${UUID.randomUUID()}",
            role = "user",
            content = text,
        )
        _chatState.update {
            it.copy(
                messages = it.messages + userMsg,
                isAgentRunning = true,
                bannerError = null,
            )
        }

        val currentSessionId = st.sessionId
        if (currentSessionId == null) {
            val cwd = st.selectedCwd
                .ifBlank { st.projectsRoot }
                .ifBlank { st.projects.firstOrNull()?.path.orEmpty() }
            pendingPromptAfterCreate = text to attachments
            sendOrQueueWs(
                ClientWsMessage.CreateSession(
                    cwd = cwd,
                    account = st.activeAccount.ifBlank { null },
                ),
            )
        } else {
            sendOrQueueWs(
                ClientWsMessage.SendPrompt(
                    sessionId = currentSessionId,
                    text = text,
                    attachments = attachments,
                ),
            )
        }
    }

    fun deleteSession(session: SessionSummary) {
        viewModelScope.launch {
            try {
                apiClient.deleteSession(session.id)
                _sessions.update { list -> list.filterNot { it.id == session.id } }
                if (_chatState.value.sessionId == session.id) {
                    startNewSession()
                }
            } catch (e: Exception) {
                _chatState.update { it.copy(bannerError = e.message ?: "Error al eliminar sesión") }
            }
        }
    }

    fun steerPrompt(text: String) {
        val sid = _chatState.value.sessionId ?: return
        val userMsg = ChatMessage(
            id = "steer-${UUID.randomUUID()}",
            role = "user",
            content = text,
        )
        _chatState.update { it.copy(messages = it.messages + userMsg) }
        wsClient.send(ClientWsMessage.SteerPrompt(sessionId = sid, text = text))
    }

    fun cancelTurn() {
        val sid = _chatState.value.sessionId ?: return
        wsClient.send(ClientWsMessage.CancelTurn(sessionId = sid))
    }

    fun selectAccount(login: String) {
        configStore.updateLastAccount(login)
        val sid = _chatState.value.sessionId
        _chatState.update { it.copy(activeAccount = login) }
        if (sid != null) {
            wsClient.send(ClientWsMessage.SwitchAccount(sessionId = sid, account = login))
        }
    }

    fun selectProject(folder: ProjectFolder) {
        configStore.updateLastProject(folder.path)
        _chatState.update { it.copy(selectedCwd = folder.path) }
    }

    fun updateProjectsRoot(newRoot: String, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val resp = apiClient.updateProjectsRoot(newRoot)
                configStore.markProjectsRootConfigured()
                _chatState.update {
                    it.copy(
                        projectsRoot = resp.projectsRoot,
                        projects = resp.projects,
                        selectedCwd = it.selectedCwd.ifBlank { resp.projectsRoot },
                        bannerError = null,
                    )
                }
                onSaved()
            } catch (e: Exception) {
                _chatState.update { it.copy(bannerError = e.message ?: "Error al guardar ruta de proyectos") }
            }
        }
    }

    fun createProjectAndStartSession(name: String, onCreated: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                val resp = apiClient.createProject(name)
                configStore.updateLastProject(resp.project.path)
                pendingPromptAfterCreate = null
                _chatState.update {
                    it.copy(
                        sessionId = null,
                        sessionTitle = "Nueva sesión",
                        projects = resp.projects,
                        selectedCwd = resp.project.path,
                        messages = emptyList(),
                        pendingPermission = null,
                        pendingElicitation = null,
                        isAgentRunning = false,
                        bannerError = null,
                    )
                }
                onCreated()
            } catch (e: Exception) {
                _chatState.update { it.copy(bannerError = e.message ?: "Error al crear proyecto") }
            }
        }
    }

    fun setConfigOption(configId: String, value: String) {
        val sid = _chatState.value.sessionId ?: return
        wsClient.send(
            ClientWsMessage.SetConfigOption(
                sessionId = sid,
                configId = configId,
                value = value,
            ),
        )
    }

    fun respondPermission(requestId: String, optionId: String?, approved: Boolean) {
        _chatState.update { it.copy(pendingPermission = null) }
        wsClient.send(
            ClientWsMessage.RespondPermission(
                requestId = requestId,
                optionId = optionId,
                approved = approved,
            ),
        )
    }

    fun respondElicitation(requestId: String, action: String, answer: String?) {
        _chatState.update { it.copy(pendingElicitation = null) }
        val payload = answer?.let {
            buildJsonObject { put("answer", it) }
        }
        wsClient.send(
            ClientWsMessage.RespondElicitation(
                requestId = requestId,
                action = action,
                content = payload,
            ),
        )
    }

    fun dismissBanner() {
        _chatState.update { it.copy(bannerError = null) }
    }

    private fun handleServerEvent(ev: ServerWsEvent) {
        when (ev) {
            ServerWsEvent.Pong -> Unit
            is ServerWsEvent.Hello -> {
                _chatState.update { st ->
                    val root = ev.projectsRoot.ifBlank { st.projectsRoot }
                    st.copy(
                        accounts = if (ev.accounts.isNotEmpty()) ev.accounts else st.accounts,
                        projectsRoot = root,
                        projects = if (ev.projects.isNotEmpty()) ev.projects else st.projects,
                        activeAccount = st.activeAccount.ifBlank { ev.activeAccount.orEmpty() },
                        selectedCwd = st.selectedCwd.ifBlank { root }.ifBlank { ev.projects.firstOrNull()?.path.orEmpty() },
                    )
                }
            }
            is ServerWsEvent.SessionsList -> {
                _sessions.value = ev.sessions
            }
            is ServerWsEvent.SessionLoaded -> {
                val pending = pendingPromptAfterCreate
                pendingPromptAfterCreate = null
                _chatState.update { st ->
                    val mergedMessages = when {
                        pending != null -> st.messages
                        ev.history.isNotEmpty() -> ev.history
                        else -> st.messages
                    }
                    st.copy(
                        sessionId = ev.sessionId,
                        selectedCwd = ev.cwd,
                        activeAccount = ev.account,
                        configOptions = ev.configOptions,
                        availableCommands = if (ev.commands.isNotEmpty()) ev.commands else st.availableCommands,
                        messages = mergedMessages,
                        isAgentRunning = pending != null,
                    )
                }
                if (pending != null) {
                    sendOrQueueWs(
                        ClientWsMessage.SendPrompt(
                            sessionId = ev.sessionId,
                            text = pending.first,
                            attachments = pending.second,
                        ),
                    )
                }
            }
            is ServerWsEvent.CommandsUpdated -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    _chatState.update { it.copy(availableCommands = ev.commands) }
                }
            }
            is ServerWsEvent.MessageDelta -> {
                if (ev.sessionId != _chatState.value.sessionId) return
                _chatState.update { st ->
                    val list = st.messages.toMutableList()
                    val last = list.lastOrNull()
                    if (last != null && last.role == "assistant" && last.isStreaming) {
                        val updated = if (ev.isThought) {
                            last.copy(thought = (last.thought.orEmpty()) + ev.text)
                        } else {
                            last.copy(content = last.content + ev.text)
                        }
                        list[list.lastIndex] = updated
                    } else {
                        list.add(
                            ChatMessage(
                                id = "a-${UUID.randomUUID()}",
                                role = "assistant",
                                content = if (ev.isThought) "" else ev.text,
                                thought = if (ev.isThought) ev.text else null,
                                isStreaming = true,
                            ),
                        )
                    }
                    st.copy(messages = list, isAgentRunning = true)
                }
            }
            is ServerWsEvent.ToolCallUpdate -> {
                if (ev.sessionId != _chatState.value.sessionId) return
                _chatState.update { st ->
                    val list = st.messages.toMutableList()
                    val last = list.lastOrNull()
                    if (last != null && last.role == "assistant") {
                        val tcs = last.toolCalls.toMutableList()
                        val idx = tcs.indexOfFirst { it.id == ev.toolCall.id }
                        if (idx >= 0) {
                            tcs[idx] = ev.toolCall
                        } else {
                            tcs.add(ev.toolCall)
                        }
                        list[list.lastIndex] = last.copy(toolCalls = tcs, isStreaming = true)
                    } else {
                        list.add(
                            ChatMessage(
                                id = "a-${UUID.randomUUID()}",
                                role = "assistant",
                                content = "",
                                toolCalls = listOf(ev.toolCall),
                                isStreaming = true,
                            ),
                        )
                    }
                    st.copy(messages = list, isAgentRunning = true)
                }
            }
            is ServerWsEvent.ConfigOptionsUpdated -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    _chatState.update { it.copy(configOptions = ev.configOptions) }
                }
            }
            is ServerWsEvent.ActivityUpdate -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    val running = ev.state == "turn_start"
                    _chatState.update { st ->
                        val updatedMsgs = if (!running) {
                            st.messages.map { if (it.isStreaming) it.copy(isStreaming = false) else it }
                        } else {
                            st.messages
                        }
                        st.copy(isAgentRunning = running, messages = updatedMsgs)
                    }
                }
            }
            is ServerWsEvent.AccountSwitched -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    configStore.updateLastAccount(ev.account)
                    _chatState.update {
                        it.copy(
                            activeAccount = ev.account,
                            configOptions = if (ev.configOptions.isNotEmpty()) ev.configOptions else it.configOptions,
                        )
                    }
                }
            }
            is ServerWsEvent.PermissionRequested -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    _chatState.update {
                        it.copy(
                            pendingPermission = PendingPermission(
                                sessionId = ev.sessionId,
                                requestId = ev.requestId,
                                title = ev.title,
                                kind = ev.kind,
                                command = ev.command,
                                readOnly = ev.readOnly,
                                options = ev.options,
                            ),
                        )
                    }
                }
            }
            is ServerWsEvent.ElicitationRequested -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    _chatState.update {
                        it.copy(
                            pendingElicitation = PendingElicitation(
                                sessionId = ev.sessionId,
                                requestId = ev.requestId,
                                message = ev.message,
                                schema = ev.schema,
                            ),
                        )
                    }
                }
            }
            is ServerWsEvent.PromptCompleted -> {
                if (ev.sessionId == _chatState.value.sessionId) {
                    _chatState.update { st ->
                        st.copy(
                            isAgentRunning = false,
                            messages = st.messages.map { if (it.isStreaming) it.copy(isStreaming = false) else it },
                        )
                    }
                    refreshBootstrap()
                }
            }
            is ServerWsEvent.Error -> {
                pendingPromptAfterCreate = null
                _chatState.update { st ->
                    st.copy(
                        isAgentRunning = false,
                        bannerError = "${ev.code}: ${ev.message}",
                    )
                }
            }
        }
    }

    override fun onCleared() {
        wsClient.disconnect()
        super.onCleared()
    }
}
