use serde::{Deserialize, Serialize};
use serde_json::Value;

// ---------------------------------------------------------------------------
// Auth & Pairing DTOs
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairRequest {
    pub pairing_code: String,
    pub device_id: String,
    pub device_name: String,
    pub public_key_spki_b64: String,
    pub timestamp: i64,
    pub signature_b64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairResponse {
    pub device_id: String,
    pub fingerprint_sha256: String,
    pub status: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChallengeRequest {
    pub device_id: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChallengeResponse {
    pub challenge_id: String,
    pub nonce_b64: String,
    pub expires_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VerifyRequest {
    pub device_id: String,
    pub challenge_id: String,
    pub timestamp: i64,
    pub signature_b64: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VerifyResponse {
    pub access_token: String,
    pub expires_at: i64,
    pub device_id: String,
}

// ---------------------------------------------------------------------------
// Domain DTOs
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AccountInfo {
    pub login: String,
    pub host: String,
    pub kind: String,
    pub is_default: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProjectFolder {
    pub name: String,
    pub path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SessionSummary {
    pub id: String,
    pub title: String,
    pub cwd: String,
    #[serde(default)]
    pub repository: Option<String>,
    #[serde(default)]
    pub branch: Option<String>,
    pub updated_at: String,
    #[serde(default)]
    pub account: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ToolCallItem {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub kind: String,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub input: Option<String>,
    #[serde(default)]
    pub output: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ChatMessage {
    pub id: String,
    pub role: String,
    pub content: String,
    pub timestamp: String,
    #[serde(default)]
    pub tool_calls: Vec<ToolCallItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ConfigOptionChoice {
    pub value: String,
    pub name: String,
    #[serde(default)]
    pub description: Option<String>,
    #[serde(default)]
    pub usage: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ConfigOption {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub category: String,
    pub current_value: String,
    #[serde(default)]
    pub options: Vec<ConfigOptionChoice>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PermissionOption {
    pub option_id: String,
    pub name: String,
    #[serde(default)]
    pub kind: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PromptAttachment {
    pub mime_type: String,
    pub data_b64: String,
    #[serde(default)]
    pub name: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct SlashCommand {
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub hint: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BootstrapResponse {
    pub host_name: String,
    pub accounts: Vec<AccountInfo>,
    pub active_account: Option<String>,
    #[serde(default)]
    pub projects_root: String,
    pub projects: Vec<ProjectFolder>,
    pub sessions: Vec<SessionSummary>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpdateProjectsRootRequest {
    pub projects_root: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpdateProjectsRootResponse {
    pub projects_root: String,
    pub projects: Vec<ProjectFolder>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateProjectRequest {
    pub name: String,
    #[serde(default)]
    pub parent_dir: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CreateProjectResponse {
    pub project: ProjectFolder,
    pub projects: Vec<ProjectFolder>,
}

// ---------------------------------------------------------------------------
// Bidirectional WebSocket Protocol
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientWsMessage {
    Ping,
    ListSessions,
    CreateSession {
        cwd: String,
        #[serde(default)]
        account: Option<String>,
        #[serde(default)]
        model: Option<String>,
        #[serde(default)]
        mode: Option<String>,
    },
    LoadSession {
        session_id: String,
        cwd: String,
        #[serde(default)]
        account: Option<String>,
    },
    SendPrompt {
        session_id: String,
        text: String,
        #[serde(default)]
        attachments: Vec<PromptAttachment>,
    },
    SteerPrompt {
        session_id: String,
        text: String,
    },
    CancelTurn {
        session_id: String,
    },
    SetConfigOption {
        session_id: String,
        config_id: String,
        value: String,
    },
    SwitchAccount {
        session_id: String,
        account: String,
    },
    RespondPermission {
        request_id: String,
        #[serde(default)]
        option_id: Option<String>,
        approved: bool,
    },
    RespondElicitation {
        request_id: String,
        action: String,
        #[serde(default)]
        content: Option<Value>,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerWsEvent {
    Pong,
    Hello {
        accounts: Vec<AccountInfo>,
        #[serde(default)]
        projects_root: String,
        projects: Vec<ProjectFolder>,
        #[serde(default)]
        active_account: Option<String>,
        host_name: String,
    },
    SessionsList {
        sessions: Vec<SessionSummary>,
    },
    SessionLoaded {
        session_id: String,
        cwd: String,
        account: String,
        #[serde(default)]
        config_options: Vec<ConfigOption>,
        #[serde(default)]
        commands: Vec<SlashCommand>,
        #[serde(default)]
        history: Vec<ChatMessage>,
    },
    CommandsUpdated {
        session_id: String,
        commands: Vec<SlashCommand>,
    },
    MessageDelta {
        session_id: String,
        role: String,
        text: String,
        #[serde(default)]
        is_thought: bool,
    },
    ToolCallUpdate {
        session_id: String,
        tool_call: ToolCallItem,
    },
    ConfigOptionsUpdated {
        session_id: String,
        config_options: Vec<ConfigOption>,
    },
    ActivityUpdate {
        session_id: String,
        state: String,
    },
    AccountSwitched {
        session_id: String,
        account: String,
        #[serde(default)]
        config_options: Vec<ConfigOption>,
    },
    PermissionRequested {
        session_id: String,
        request_id: String,
        title: String,
        #[serde(default)]
        kind: String,
        #[serde(default)]
        command: Option<String>,
        #[serde(default)]
        read_only: bool,
        #[serde(default)]
        options: Vec<PermissionOption>,
    },
    ElicitationRequested {
        session_id: String,
        request_id: String,
        message: String,
        #[serde(default)]
        schema: Option<Value>,
    },
    PromptCompleted {
        session_id: String,
        stop_reason: String,
    },
    Error {
        code: String,
        message: String,
    },
}
