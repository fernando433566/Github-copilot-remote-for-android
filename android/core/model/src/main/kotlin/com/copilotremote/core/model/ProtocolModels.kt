package com.copilotremote.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// ---------------------------------------------------------------------------
// Auth & Pairing DTOs
// ---------------------------------------------------------------------------

@Serializable
data class PairRequest(
    @SerialName("pairing_code") val pairingCode: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("public_key_spki_b64") val publicKeySpkiB64: String,
    val timestamp: Long,
    @SerialName("signature_b64") val signatureB64: String,
)

@Serializable
data class PairResponse(
    @SerialName("device_id") val deviceId: String,
    @SerialName("fingerprint_sha256") val fingerprintSha256: String,
    val status: String,
)

@Serializable
data class ChallengeRequest(
    @SerialName("device_id") val deviceId: String,
)

@Serializable
data class ChallengeResponse(
    @SerialName("challenge_id") val challengeId: String,
    @SerialName("nonce_b64") val nonceB64: String,
    @SerialName("expires_at") val expiresAt: Long,
)

@Serializable
data class VerifyRequest(
    @SerialName("device_id") val deviceId: String,
    @SerialName("challenge_id") val challengeId: String,
    val timestamp: Long,
    @SerialName("signature_b64") val signatureB64: String,
)

@Serializable
data class VerifyResponse(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("device_id") val deviceId: String,
)

// ---------------------------------------------------------------------------
// Domain DTOs
// ---------------------------------------------------------------------------

@Serializable
data class AccountInfo(
    val login: String,
    val host: String,
    val kind: String = "githubDotCom",
    @SerialName("is_default") val isDefault: Boolean = false,
)

@Serializable
data class ProjectFolder(
    val name: String,
    val path: String,
)

@Serializable
data class SessionSummary(
    val id: String,
    val title: String,
    val cwd: String,
    val repository: String? = null,
    val branch: String? = null,
    @SerialName("updated_at") val updatedAt: String = "",
    val account: String? = null,
)

@Serializable
data class ToolCallItem(
    val id: String,
    val title: String,
    val kind: String = "execute",
    val status: String = "running",
    val input: String? = null,
    val output: String? = null,
)

@Serializable
data class ChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val timestamp: String = "",
    @SerialName("tool_calls") val toolCalls: List<ToolCallItem> = emptyList(),
    val thought: String? = null,
    val isStreaming: Boolean = false,
)

@Serializable
data class ConfigOptionChoice(
    val value: String,
    val name: String,
    val description: String? = null,
    val usage: String? = null,
)

@Serializable
data class ConfigOption(
    val id: String,
    val name: String,
    val category: String = "",
    @SerialName("current_value") val currentValue: String = "",
    val options: List<ConfigOptionChoice> = emptyList(),
)

@Serializable
data class PermissionOption(
    @SerialName("option_id") val optionId: String,
    val name: String,
    val kind: String = "allow_once",
)

@Serializable
data class PromptAttachment(
    @SerialName("mime_type") val mimeType: String,
    @SerialName("data_b64") val dataB64: String,
    val name: String? = null,
)

@Serializable
data class SlashCommand(
    val name: String,
    val description: String = "",
    val hint: String? = null,
)

@Serializable
data class BootstrapResponse(
    @SerialName("host_name") val hostName: String = "",
    val accounts: List<AccountInfo> = emptyList(),
    @SerialName("active_account") val activeAccount: String? = null,
    @SerialName("projects_root") val projectsRoot: String = "",
    val projects: List<ProjectFolder> = emptyList(),
    val sessions: List<SessionSummary> = emptyList(),
)

@Serializable
data class UpdateProjectsRootRequest(
    @SerialName("projects_root") val projectsRoot: String,
)

@Serializable
data class UpdateProjectsRootResponse(
    @SerialName("projects_root") val projectsRoot: String,
    val projects: List<ProjectFolder> = emptyList(),
)

@Serializable
data class CreateProjectRequest(
    val name: String,
    @SerialName("parent_dir") val parentDir: String? = null,
)

@Serializable
data class CreateProjectResponse(
    val project: ProjectFolder,
    val projects: List<ProjectFolder> = emptyList(),
)

@Serializable
data class PendingPermission(
    val sessionId: String,
    val requestId: String,
    val title: String,
    val kind: String,
    val command: String?,
    val readOnly: Boolean,
    val options: List<PermissionOption>,
)

@Serializable
data class PendingElicitation(
    val sessionId: String,
    val requestId: String,
    val message: String,
    val schema: JsonElement? = null,
)

// ---------------------------------------------------------------------------
// Bidirectional WebSocket Protocol
// ---------------------------------------------------------------------------

@Serializable
sealed interface ClientWsMessage {
    @Serializable
    @SerialName("ping")
    data object Ping : ClientWsMessage

    @Serializable
    @SerialName("list_sessions")
    data object ListSessions : ClientWsMessage

    @Serializable
    @SerialName("create_session")
    data class CreateSession(
        val cwd: String,
        val account: String? = null,
        val model: String? = null,
        val mode: String? = null,
    ) : ClientWsMessage

    @Serializable
    @SerialName("load_session")
    data class LoadSession(
        @SerialName("session_id") val sessionId: String,
        val cwd: String,
        val account: String? = null,
    ) : ClientWsMessage

    @Serializable
    @SerialName("send_prompt")
    data class SendPrompt(
        @SerialName("session_id") val sessionId: String,
        val text: String,
        val attachments: List<PromptAttachment> = emptyList(),
    ) : ClientWsMessage

    @Serializable
    @SerialName("steer_prompt")
    data class SteerPrompt(
        @SerialName("session_id") val sessionId: String,
        val text: String,
    ) : ClientWsMessage

    @Serializable
    @SerialName("cancel_turn")
    data class CancelTurn(
        @SerialName("session_id") val sessionId: String,
    ) : ClientWsMessage

    @Serializable
    @SerialName("set_config_option")
    data class SetConfigOption(
        @SerialName("session_id") val sessionId: String,
        @SerialName("config_id") val configId: String,
        val value: String,
    ) : ClientWsMessage

    @Serializable
    @SerialName("switch_account")
    data class SwitchAccount(
        @SerialName("session_id") val sessionId: String,
        val account: String,
    ) : ClientWsMessage

    @Serializable
    @SerialName("respond_permission")
    data class RespondPermission(
        @SerialName("request_id") val requestId: String,
        @SerialName("option_id") val optionId: String? = null,
        val approved: Boolean,
    ) : ClientWsMessage

    @Serializable
    @SerialName("respond_elicitation")
    data class RespondElicitation(
        @SerialName("request_id") val requestId: String,
        val action: String,
        val content: JsonElement? = null,
    ) : ClientWsMessage
}

@Serializable
sealed interface ServerWsEvent {
    @Serializable
    @SerialName("pong")
    data object Pong : ServerWsEvent

    @Serializable
    @SerialName("hello")
    data class Hello(
        val accounts: List<AccountInfo> = emptyList(),
        @SerialName("projects_root") val projectsRoot: String = "",
        val projects: List<ProjectFolder> = emptyList(),
        @SerialName("active_account") val activeAccount: String? = null,
        @SerialName("host_name") val hostName: String = "",
    ) : ServerWsEvent

    @Serializable
    @SerialName("sessions_list")
    data class SessionsList(
        val sessions: List<SessionSummary> = emptyList(),
    ) : ServerWsEvent

    @Serializable
    @SerialName("session_loaded")
    data class SessionLoaded(
        @SerialName("session_id") val sessionId: String,
        val cwd: String,
        val account: String,
        @SerialName("config_options") val configOptions: List<ConfigOption> = emptyList(),
        val commands: List<SlashCommand> = emptyList(),
        val history: List<ChatMessage> = emptyList(),
    ) : ServerWsEvent

    @Serializable
    @SerialName("commands_updated")
    data class CommandsUpdated(
        @SerialName("session_id") val sessionId: String,
        val commands: List<SlashCommand> = emptyList(),
    ) : ServerWsEvent

    @Serializable
    @SerialName("message_delta")
    data class MessageDelta(
        @SerialName("session_id") val sessionId: String,
        val role: String,
        val text: String,
        @SerialName("is_thought") val isThought: Boolean = false,
    ) : ServerWsEvent

    @Serializable
    @SerialName("tool_call_update")
    data class ToolCallUpdate(
        @SerialName("session_id") val sessionId: String,
        @SerialName("tool_call") val toolCall: ToolCallItem,
    ) : ServerWsEvent

    @Serializable
    @SerialName("config_options_updated")
    data class ConfigOptionsUpdated(
        @SerialName("session_id") val sessionId: String,
        @SerialName("config_options") val configOptions: List<ConfigOption> = emptyList(),
    ) : ServerWsEvent

    @Serializable
    @SerialName("activity_update")
    data class ActivityUpdate(
        @SerialName("session_id") val sessionId: String,
        val state: String,
    ) : ServerWsEvent

    @Serializable
    @SerialName("account_switched")
    data class AccountSwitched(
        @SerialName("session_id") val sessionId: String,
        val account: String,
        @SerialName("config_options") val configOptions: List<ConfigOption> = emptyList(),
    ) : ServerWsEvent

    @Serializable
    @SerialName("permission_requested")
    data class PermissionRequested(
        @SerialName("session_id") val sessionId: String,
        @SerialName("request_id") val requestId: String,
        val title: String,
        val kind: String = "",
        val command: String? = null,
        @SerialName("read_only") val readOnly: Boolean = false,
        val options: List<PermissionOption> = emptyList(),
    ) : ServerWsEvent

    @Serializable
    @SerialName("elicitation_requested")
    data class ElicitationRequested(
        @SerialName("session_id") val sessionId: String,
        @SerialName("request_id") val requestId: String,
        val message: String,
        val schema: JsonElement? = null,
    ) : ServerWsEvent

    @Serializable
    @SerialName("prompt_completed")
    data class PromptCompleted(
        @SerialName("session_id") val sessionId: String,
        @SerialName("stop_reason") val stopReason: String = "end_turn",
    ) : ServerWsEvent

    @Serializable
    @SerialName("error")
    data class Error(
        val code: String,
        val message: String,
    ) : ServerWsEvent
}
