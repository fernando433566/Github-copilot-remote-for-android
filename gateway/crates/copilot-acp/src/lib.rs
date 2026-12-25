use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};

use copilot_accounts::AccountsRegistry;
use copilot_protocol::{
    ConfigOption, ConfigOptionChoice, PermissionOption, PromptAttachment, ServerWsEvent,
    SlashCommand, ToolCallItem,
};
use serde_json::{json, Value};
use std::path::Path;
use thiserror::Error;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, ChildStdin, Command};
use tokio::sync::{broadcast, oneshot, Mutex};
use tracing::{debug, error, info, warn};

#[derive(Debug, Error)]
pub enum AcpError {
    #[error("account error: {0}")]
    Account(#[from] copilot_accounts::AccountsError),
    #[error("failed to spawn copilot acp: {0}")]
    Spawn(std::io::Error),
    #[error("acp rpc error: {0}")]
    Rpc(String),
    #[error("acp worker closed")]
    Closed,
    #[error("session not bound: {0}")]
    SessionNotBound(String),
}

enum PendingReply {
    Permission {
        worker_stdin: Arc<Mutex<ChildStdin>>,
        rpc_id: Value,
        options: Vec<PermissionOption>,
    },
    Elicitation {
        worker_stdin: Arc<Mutex<ChildStdin>>,
        rpc_id: Value,
    },
}

struct AccountWorker {
    account: String,
    stdin: Arc<Mutex<ChildStdin>>,
    pending_rpc: Arc<Mutex<HashMap<u64, oneshot::Sender<Result<Value, String>>>>>,
    next_id: AtomicU64,
    _child: Mutex<Option<Child>>,
    alive: Arc<Mutex<bool>>,
}

impl AccountWorker {
    async fn spawn(
        account: String,
        token: Option<String>,
        events_tx: broadcast::Sender<ServerWsEvent>,
        pending_interactions: Arc<Mutex<HashMap<String, PendingReply>>>,
        loading_sessions: Arc<Mutex<HashSet<String>>>,
        cached_commands: Arc<Mutex<HashMap<String, Vec<SlashCommand>>>>,
    ) -> Result<Arc<Self>, AcpError> {
        let bin = resolve_copilot_bin();
        info!(account = %account, bin = %bin, "spawning copilot --acp worker");

        let mut cmd = Command::new(&bin);
        cmd.arg("--acp")
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .kill_on_drop(true);

        if let Some(tok) = token {
            cmd.env("COPILOT_GITHUB_TOKEN", tok);
        }

        let mut child = cmd.spawn().map_err(AcpError::Spawn)?;
        let stdin = child.stdin.take().ok_or(AcpError::Closed)?;
        let stdout = child.stdout.take().ok_or(AcpError::Closed)?;
        let stderr = child.stderr.take();

        let stdin_arc = Arc::new(Mutex::new(stdin));
        let pending_rpc: Arc<Mutex<HashMap<u64, oneshot::Sender<Result<Value, String>>>>> =
            Arc::new(Mutex::new(HashMap::new()));
        let alive = Arc::new(Mutex::new(true));

        let worker = Arc::new(Self {
            account: account.clone(),
            stdin: stdin_arc.clone(),
            pending_rpc: pending_rpc.clone(),
            next_id: AtomicU64::new(1),
            _child: Mutex::new(Some(child)),
            alive: alive.clone(),
        });

        // Reader task for stdout JSON-RPC stream
        let reader_account = account.clone();
        let reader_stdin = stdin_arc.clone();
        let reader_pending = pending_rpc.clone();
        let reader_alive = alive.clone();
        let reader_loading = loading_sessions.clone();
        let reader_commands = cached_commands.clone();
        tokio::spawn(async move {
            let mut lines = BufReader::new(stdout).lines();
            while let Ok(Some(line)) = lines.next_line().await {
                let trimmed = line.trim();
                if trimmed.is_empty() {
                    continue;
                }
                let Ok(msg) = serde_json::from_str::<Value>(trimmed) else {
                    debug!(account = %reader_account, line = %trimmed, "ignoring non-JSON ACP line");
                    continue;
                };

                let has_id = msg.get("id").is_some() && !msg["id"].is_null();
                let has_method = msg.get("method").and_then(|v| v.as_str()).is_some();

                if has_id && !has_method {
                    // Response to our RPC request
                    if let Some(id) = msg["id"].as_u64() {
                        if let Some(tx) = reader_pending.lock().await.remove(&id) {
                            if let Some(err) = msg.get("error") {
                                let err_text = err
                                    .get("message")
                                    .and_then(|m| m.as_str())
                                    .unwrap_or("unknown ACP error")
                                    .to_string();
                                let _ = tx.send(Err(err_text));
                            } else {
                                let res = msg.get("result").cloned().unwrap_or(Value::Null);
                                let _ = tx.send(Ok(res));
                            }
                        }
                    }
                } else if has_id && has_method {
                    // Server -> client request (permission or elicitation)
                    let method = msg["method"].as_str().unwrap_or("");
                    let rpc_id = msg["id"].clone();
                    let params = msg.get("params").cloned().unwrap_or(Value::Null);
                    handle_server_request(
                        method,
                        rpc_id,
                        params,
                        &reader_stdin,
                        &events_tx,
                        &pending_interactions,
                    )
                    .await;
                } else if has_method {
                    // Notification
                    let method = msg["method"].as_str().unwrap_or("");
                    let params = msg.get("params").cloned().unwrap_or(Value::Null);
                    handle_notification(
                        method,
                        params,
                        &events_tx,
                        &reader_loading,
                        &reader_commands,
                    )
                    .await;
                }
            }

            warn!(account = %reader_account, "copilot --acp stdout closed");
            *reader_alive.lock().await = false;
            let mut pending = reader_pending.lock().await;
            for (_, tx) in pending.drain() {
                let _ = tx.send(Err("acp process exited".to_string()));
            }
        });

        // Drain stderr into tracing debug logs so the pipe never fills up
        if let Some(err_stream) = stderr {
            let err_account = account.clone();
            tokio::spawn(async move {
                let mut lines = BufReader::new(err_stream).lines();
                while let Ok(Some(line)) = lines.next_line().await {
                    debug!(account = %err_account, stderr = %line, "copilot acp stderr");
                }
            });
        }

        // Perform ACP initialize handshake
        let init_params = json!({
            "protocolVersion": 1,
            "clientInfo": {
                "name": "copilot-remote-gateway",
                "version": "0.1.0"
            },
            "clientCapabilities": {
                "elicitation": { "form": {} },
                "_meta": {
                    "github.com/copilot": {
                        "interactive": true,
                        "events": ["assistant.turn_start", "assistant.idle", "session.idle"]
                    }
                }
            }
        });
        worker.request("initialize", init_params).await?;
        info!(account = %worker.account, "copilot --acp worker initialized");
        Ok(worker)
    }

    async fn is_alive(&self) -> bool {
        *self.alive.lock().await
    }

    async fn request(&self, method: &str, params: Value) -> Result<Value, AcpError> {
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let (tx, rx) = oneshot::channel();
        self.pending_rpc.lock().await.insert(id, tx);

        let payload = json!({
            "jsonrpc": "2.0",
            "id": id,
            "method": method,
            "params": params
        });
        let send_res = write_json_line(&self.stdin, &payload).await;
        if let Err(e) = send_res {
            self.pending_rpc.lock().await.remove(&id);
            return Err(e);
        }

        match rx.await {
            Ok(Ok(val)) => Ok(val),
            Ok(Err(err_msg)) => Err(AcpError::Rpc(err_msg)),
            Err(_) => Err(AcpError::Closed),
        }
    }

    async fn notify(&self, method: &str, params: Value) -> Result<(), AcpError> {
        let payload = json!({
            "jsonrpc": "2.0",
            "method": method,
            "params": params
        });
        write_json_line(&self.stdin, &payload).await
    }
}

async fn write_json_line(stdin: &Arc<Mutex<ChildStdin>>, payload: &Value) -> Result<(), AcpError> {
    let mut line = serde_json::to_string(payload).map_err(|e| AcpError::Rpc(e.to_string()))?;
    line.push('\n');
    let mut guard = stdin.lock().await;
    guard.write_all(line.as_bytes()).await.map_err(|_| AcpError::Closed)?;
    guard.flush().await.map_err(|_| AcpError::Closed)?;
    Ok(())
}

async fn handle_server_request(
    method: &str,
    rpc_id: Value,
    params: Value,
    worker_stdin: &Arc<Mutex<ChildStdin>>,
    events_tx: &broadcast::Sender<ServerWsEvent>,
    pending_interactions: &Arc<Mutex<HashMap<String, PendingReply>>>,
) {
    let request_id = format!("req-{}", uuid::Uuid::new_v4().simple());
    match method {
        "session/request_permission" => {
            let session_id = params["sessionId"].as_str().unwrap_or("").to_string();
            let tool = &params["toolCall"];
            let title = tool["title"]
                .as_str()
                .unwrap_or("Permiso de herramienta")
                .to_string();
            let kind = tool["kind"].as_str().unwrap_or("execute").to_string();
            let read_only = tool
                .pointer("/_meta/github.com~1copilot/readOnly")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
            let command = tool
                .pointer("/rawInput/command")
                .or_else(|| tool.get("content"))
                .map(|v| match v {
                    Value::String(s) => s.clone(),
                    other => other.to_string(),
                });

            let options: Vec<PermissionOption> = params["options"]
                .as_array()
                .map(|arr| {
                    arr.iter()
                        .map(|o| PermissionOption {
                            option_id: o["optionId"].as_str().unwrap_or("").to_string(),
                            name: o["name"].as_str().unwrap_or("Allow").to_string(),
                            kind: o["kind"].as_str().unwrap_or("allow_once").to_string(),
                        })
                        .collect()
                })
                .unwrap_or_default();

            pending_interactions.lock().await.insert(
                request_id.clone(),
                PendingReply::Permission {
                    worker_stdin: worker_stdin.clone(),
                    rpc_id,
                    options: options.clone(),
                },
            );

            let _ = events_tx.send(ServerWsEvent::PermissionRequested {
                session_id,
                request_id,
                title,
                kind,
                command,
                read_only,
                options,
            });
        }
        "elicitation/create" => {
            let session_id = params["sessionId"].as_str().unwrap_or("").to_string();
            let message = params["message"].as_str().unwrap_or("").to_string();
            let schema = params.get("requestedSchema").cloned();

            pending_interactions.lock().await.insert(
                request_id.clone(),
                PendingReply::Elicitation {
                    worker_stdin: worker_stdin.clone(),
                    rpc_id,
                },
            );

            let _ = events_tx.send(ServerWsEvent::ElicitationRequested {
                session_id,
                request_id,
                message,
                schema,
            });
        }
        other => {
            debug!(method = %other, "unhandled ACP server->client request");
            let reply = json!({
                "jsonrpc": "2.0",
                "id": rpc_id,
                "error": { "code": -32601, "message": format!("method not supported: {other}") }
            });
            let _ = write_json_line(worker_stdin, &reply).await;
        }
    }
}

async fn handle_notification(
    method: &str,
    params: Value,
    events_tx: &broadcast::Sender<ServerWsEvent>,
    loading_sessions: &Arc<Mutex<HashSet<String>>>,
    cached_commands: &Arc<Mutex<HashMap<String, Vec<SlashCommand>>>>,
) {
    match method {
        "session/update" => {
            let session_id = params["sessionId"].as_str().unwrap_or("").to_string();
            let update = &params["update"];
            let kind = update["sessionUpdate"].as_str().unwrap_or("");
            let is_loading = loading_sessions.lock().await.contains(&session_id);
            match kind {
                "agent_message_chunk" => {
                    if is_loading {
                        return;
                    }
                    if let Some(text) = update.pointer("/content/text").and_then(|v| v.as_str()) {
                        let _ = events_tx.send(ServerWsEvent::MessageDelta {
                            session_id,
                            role: "assistant".to_string(),
                            text: text.to_string(),
                            is_thought: false,
                        });
                    }
                }
                "agent_thought_chunk" => {
                    if is_loading {
                        return;
                    }
                    if let Some(text) = update.pointer("/content/text").and_then(|v| v.as_str()) {
                        let _ = events_tx.send(ServerWsEvent::MessageDelta {
                            session_id,
                            role: "assistant".to_string(),
                            text: text.to_string(),
                            is_thought: true,
                        });
                    }
                }
                "tool_call" | "tool_call_update" => {
                    if is_loading {
                        return;
                    }
                    let id = update["toolCallId"]
                        .as_str()
                        .unwrap_or("tool")
                        .to_string();
                    let title = update["title"]
                        .as_str()
                        .unwrap_or("Tool")
                        .to_string();
                    let tc_kind = update["kind"].as_str().unwrap_or("execute").to_string();
                    let status = update["status"].as_str().unwrap_or("running").to_string();
                    let input = update.get("rawInput").map(value_preview);
                    let output = update
                        .get("rawOutput")
                        .or_else(|| update.get("content"))
                        .map(value_preview);
                    let _ = events_tx.send(ServerWsEvent::ToolCallUpdate {
                        session_id,
                        tool_call: ToolCallItem {
                            id,
                            title,
                            kind: tc_kind,
                            status,
                            input,
                            output,
                        },
                    });
                }
                "config_option_update" => {
                    if let Some(opts) = update.get("configOptions") {
                        let parsed = parse_config_options(opts);
                        let _ = events_tx.send(ServerWsEvent::ConfigOptionsUpdated {
                            session_id,
                            config_options: parsed,
                        });
                    }
                }
                "available_commands_update" => {
                    let cmds = parse_slash_commands(&update["availableCommands"]);
                    cached_commands
                        .lock()
                        .await
                        .insert(session_id.clone(), cmds.clone());
                    let _ = events_tx.send(ServerWsEvent::CommandsUpdated {
                        session_id,
                        commands: cmds,
                    });
                }
                "session_info_update" => {}
                _ => {}
            }
        }
        "github.com/copilot/sessionEvent" => {
            // Skip subagent events for foreground activity tracking
            if params.get("agentId").is_some() && !params["agentId"].is_null() {
                return;
            }
            let session_id = params["sessionId"].as_str().unwrap_or("").to_string();
            let ev_type = params["type"].as_str().unwrap_or("");
            let mapped = match ev_type {
                "assistant.turn_start" => Some("turn_start"),
                "assistant.idle" => Some("assistant_idle"),
                "session.idle" => Some("session_idle"),
                _ => None,
            };
            if let Some(state) = mapped {
                let _ = events_tx.send(ServerWsEvent::ActivityUpdate {
                    session_id,
                    state: state.to_string(),
                });
            }
        }
        _ => {}
    }
}

fn value_preview(v: &Value) -> String {
    let raw = match v {
        Value::String(s) => s.clone(),
        Value::Array(arr) => arr
            .iter()
            .filter_map(|item| {
                item.pointer("/content/text")
                    .or_else(|| item.get("text"))
                    .and_then(|t| t.as_str())
            })
            .collect::<Vec<_>>()
            .join("\n"),
        other => serde_json::to_string_pretty(other).unwrap_or_else(|_| other.to_string()),
    };
    if raw.chars().count() > 2500 {
        let head: String = raw.chars().take(2500).collect();
        format!("{head}\n… (truncado)")
    } else {
        raw
    }
}

/// Parses ACP `configOptions`, flattening any grouped options and deduplicating
/// repeated option values (e.g. duplicate `auto` entries emitted by Copilot CLI).
pub fn parse_config_options(raw: &Value) -> Vec<ConfigOption> {
    let Some(arr) = raw.as_array() else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in arr {
        let id = item["id"].as_str().unwrap_or("").to_string();
        if id.is_empty() {
            continue;
        }
        let name = item["name"].as_str().unwrap_or(&id).to_string();
        let category = item["category"].as_str().unwrap_or("").to_string();
        let current_value = item["currentValue"].as_str().unwrap_or("").to_string();

        let mut seen = HashSet::new();
        let mut choices = Vec::new();
        if let Some(opts) = item["options"].as_array() {
            for opt in opts {
                if let Some(nested) = opt.get("options").and_then(|v| v.as_array()) {
                    for sub in nested {
                        push_choice(sub, &mut seen, &mut choices);
                    }
                } else {
                    push_choice(opt, &mut seen, &mut choices);
                }
            }
        }

        out.push(ConfigOption {
            id,
            name,
            category,
            current_value,
            options: choices,
        });
    }
    out
}

fn push_choice(opt: &Value, seen: &mut HashSet<String>, out: &mut Vec<ConfigOptionChoice>) {
    let value = opt["value"].as_str().unwrap_or("").to_string();
    if value.is_empty() || !seen.insert(value.clone()) {
        return;
    }
    let name = opt["name"].as_str().unwrap_or(&value).to_string();
    let description = opt["description"].as_str().map(|s| s.to_string());
    let usage = opt
        .pointer("/_meta/copilotUsage")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    out.push(ConfigOptionChoice {
        value,
        name,
        description,
        usage,
    });
}

fn resolve_copilot_bin() -> String {
    if let Ok(explicit) = std::env::var("COPILOT_BIN") {
        if !explicit.trim().is_empty() {
            return explicit;
        }
    }
    if let Ok(home) = std::env::var("HOME") {
        let local = PathBuf::from(home).join(".local/bin/copilot");
        if local.exists() {
            return local.to_string_lossy().to_string();
        }
    }
    "copilot".to_string()
}

fn parse_slash_commands(raw: &Value) -> Vec<SlashCommand> {
    let Some(arr) = raw.as_array() else {
        return Vec::new();
    };
    arr.iter()
        .filter_map(|item| {
            let name = item["name"].as_str()?.trim().trim_start_matches('/');
            if name.is_empty() {
                return None;
            }
            let description = item["description"].as_str().unwrap_or("").to_string();
            let hint = item
                .pointer("/input/hint")
                .and_then(|v| v.as_str())
                .map(|s| s.to_string());
            Some(SlashCommand {
                name: name.to_string(),
                description,
                hint,
            })
        })
        .collect()
}

fn ensure_valid_cwd(requested: &str, fallback: &str) -> String {
    let trimmed = requested.trim();
    if !trimmed.is_empty() && Path::new(trimmed).is_dir() {
        return trimmed.to_string();
    }
    let fb = fallback.trim();
    if !fb.is_empty() && Path::new(fb).is_dir() {
        return fb.to_string();
    }
    std::env::var("HOME").unwrap_or_else(|_| ".".to_string())
}

// ---------------------------------------------------------------------------
// Public Manager coordinating multi-account workers
// ---------------------------------------------------------------------------

struct SessionBinding {
    account: String,
    cwd: String,
    config_options: Vec<ConfigOption>,
}

pub struct AcpManager {
    accounts: Arc<AccountsRegistry>,
    workers: Mutex<HashMap<String, Arc<AccountWorker>>>,
    bindings: Mutex<HashMap<String, SessionBinding>>,
    pending_interactions: Arc<Mutex<HashMap<String, PendingReply>>>,
    loading_sessions: Arc<Mutex<HashSet<String>>>,
    cached_commands: Arc<Mutex<HashMap<String, Vec<SlashCommand>>>>,
    events_tx: broadcast::Sender<ServerWsEvent>,
}

impl AcpManager {
    pub fn new(accounts: Arc<AccountsRegistry>) -> Self {
        let (events_tx, _) = broadcast::channel(512);
        Self {
            accounts,
            workers: Mutex::new(HashMap::new()),
            bindings: Mutex::new(HashMap::new()),
            pending_interactions: Arc::new(Mutex::new(HashMap::new())),
            loading_sessions: Arc::new(Mutex::new(HashSet::new())),
            cached_commands: Arc::new(Mutex::new(HashMap::new())),
            events_tx,
        }
    }

    pub fn subscribe(&self) -> broadcast::Receiver<ServerWsEvent> {
        self.events_tx.subscribe()
    }

    pub fn emit(&self, ev: ServerWsEvent) {
        let _ = self.events_tx.send(ev);
    }

    pub async fn get_cached_commands(&self, session_id: &str) -> Vec<SlashCommand> {
        self.cached_commands
            .lock()
            .await
            .get(session_id)
            .cloned()
            .unwrap_or_default()
    }

    async fn get_worker(&self, account: &str) -> Result<Arc<AccountWorker>, AcpError> {
        let login = account.trim().to_string();
        {
            let guard = self.workers.lock().await;
            if let Some(w) = guard.get(&login) {
                if w.is_alive().await {
                    return Ok(w.clone());
                }
            }
        }

        let token = self.accounts.resolve_token(&login)?;
        let worker = AccountWorker::spawn(
            login.clone(),
            Some(token),
            self.events_tx.clone(),
            self.pending_interactions.clone(),
            self.loading_sessions.clone(),
            self.cached_commands.clone(),
        )
        .await?;

        self.workers.lock().await.insert(login, worker.clone());
        Ok(worker)
    }

    fn resolve_account_or_default(&self, requested: Option<&str>) -> Result<String, AcpError> {
        if let Some(acc) = requested.map(str::trim).filter(|s| !s.is_empty()) {
            return Ok(acc.to_string());
        }
        self.accounts
            .default_account_login()?
            .ok_or_else(|| AcpError::Rpc("no GitHub account configured in ~/.copilot/config.json".to_string()))
    }

    pub async fn create_session(
        &self,
        cwd: &str,
        fallback_cwd: &str,
        account: Option<&str>,
        model: Option<&str>,
        mode: Option<&str>,
    ) -> Result<(String, String, String, Vec<ConfigOption>), AcpError> {
        let acc = self.resolve_account_or_default(account)?;
        let valid_cwd = ensure_valid_cwd(cwd, fallback_cwd);
        let worker = self.get_worker(&acc).await?;
        let res = worker
            .request(
                "session/new",
                json!({
                    "cwd": valid_cwd,
                    "mcpServers": []
                }),
            )
            .await?;

        let session_id = res["sessionId"]
            .as_str()
            .ok_or_else(|| AcpError::Rpc("session/new missing sessionId".to_string()))?
            .to_string();
        let mut config_options = parse_config_options(&res["configOptions"]);

        self.bindings.lock().await.insert(
            session_id.clone(),
            SessionBinding {
                account: acc.clone(),
                cwd: valid_cwd.clone(),
                config_options: config_options.clone(),
            },
        );

        if let Some(m) = mode.filter(|s| !s.trim().is_empty()) {
            if let Ok(updated) = self.set_config_option(&session_id, "mode", m).await {
                if !updated.is_empty() {
                    config_options = updated;
                }
            }
        }
        if let Some(mdl) = model.filter(|s| !s.trim().is_empty()) {
            if let Ok(updated) = self.set_config_option(&session_id, "model", mdl).await {
                if !updated.is_empty() {
                    config_options = updated;
                }
            }
        }

        Ok((session_id, valid_cwd, acc, config_options))
    }

    pub async fn load_session(
        &self,
        session_id: &str,
        cwd: &str,
        fallback_cwd: &str,
        account: Option<&str>,
    ) -> Result<(String, String, Vec<ConfigOption>), AcpError> {
        let acc = self.resolve_account_or_default(account)?;
        let valid_cwd = ensure_valid_cwd(cwd, fallback_cwd);

        // If already bound to this same account & worker is alive, return immediately without failing!
        if let Some((existing_cwd, existing_opts)) = {
            let guard = self.bindings.lock().await;
            guard.get(session_id).and_then(|b| {
                if b.account == acc {
                    Some((b.cwd.clone(), b.config_options.clone()))
                } else {
                    None
                }
            })
        } {
            let worker_alive = match self.workers.lock().await.get(&acc).cloned() {
                Some(w) => w.is_alive().await,
                None => false,
            };
            if worker_alive {
                return Ok((acc, existing_cwd, existing_opts));
            }
        }

        let worker = self.get_worker(&acc).await?;
        self.loading_sessions
            .lock()
            .await
            .insert(session_id.to_string());
        let rpc_res = worker
            .request(
                "session/load",
                json!({
                    "sessionId": session_id,
                    "cwd": valid_cwd,
                    "mcpServers": []
                }),
            )
            .await;
        self.loading_sessions.lock().await.remove(session_id);

        let config_options = match rpc_res {
            Ok(res) => parse_config_options(&res["configOptions"]),
            Err(AcpError::Rpc(msg)) if msg.to_lowercase().contains("already loaded") => {
                // Already loaded in this ACP worker; reuse cached options cleanly
                self.bindings
                    .lock()
                    .await
                    .get(session_id)
                    .map(|b| b.config_options.clone())
                    .unwrap_or_default()
            }
            Err(e) => return Err(e),
        };

        self.bindings.lock().await.insert(
            session_id.to_string(),
            SessionBinding {
                account: acc.clone(),
                cwd: valid_cwd.clone(),
                config_options: config_options.clone(),
            },
        );
        Ok((acc, valid_cwd, config_options))
    }

    pub async fn close_session(&self, session_id: &str) {
        let removed = self.bindings.lock().await.remove(session_id);
        self.cached_commands.lock().await.remove(session_id);
        if let Some(binding) = removed {
            let worker = self.workers.lock().await.get(&binding.account).cloned();
            if let Some(w) = worker {
                if w.is_alive().await {
                    let _ = w
                        .request("session/close", json!({ "sessionId": session_id }))
                        .await;
                }
            }
        }
    }

    pub async fn switch_account(
        &self,
        session_id: &str,
        fallback_cwd: &str,
        new_account: &str,
    ) -> Result<(String, Vec<ConfigOption>), AcpError> {
        let target_acc = new_account.trim().to_string();
        let prev = {
            let guard = self.bindings.lock().await;
            guard
                .get(session_id)
                .map(|b| (b.account.clone(), b.cwd.clone()))
        };

        let cwd = prev
            .as_ref()
            .map(|(_, c)| c.clone())
            .unwrap_or_else(|| fallback_cwd.to_string());

        if let Some((old_acc, _)) = prev {
            if old_acc != target_acc {
                let old_worker = self.workers.lock().await.get(&old_acc).cloned();
                if let Some(ow) = old_worker {
                    if ow.is_alive().await {
                        let _ = ow
                            .request("session/close", json!({ "sessionId": session_id }))
                            .await;
                    }
                }
                self.bindings.lock().await.remove(session_id);
            }
        }

        let (_acc, _cwd, config_options) = self
            .load_session(session_id, &cwd, fallback_cwd, Some(&target_acc))
            .await?;
        info!(session_id = %session_id, account = %target_acc, "switched session account");
        Ok((target_acc, config_options))
    }

    pub async fn send_prompt(
        self: &Arc<Self>,
        session_id: String,
        text: String,
        attachments: Vec<PromptAttachment>,
    ) -> Result<(), AcpError> {
        let binding_acc = self
            .bindings
            .lock()
            .await
            .get(&session_id)
            .map(|b| b.account.clone())
            .ok_or_else(|| AcpError::SessionNotBound(session_id.clone()))?;
        let worker = self.get_worker(&binding_acc).await?;

        let mut prompt_blocks = vec![json!({ "type": "text", "text": text })];
        for att in attachments {
            prompt_blocks.push(json!({
                "type": "image",
                "mimeType": att.mime_type,
                "data": att.data_b64
            }));
        }

        let events_tx = self.events_tx.clone();
        tokio::spawn(async move {
            match worker
                .request(
                    "session/prompt",
                    json!({
                        "sessionId": session_id,
                        "prompt": prompt_blocks
                    }),
                )
                .await
            {
                Ok(res) => {
                    let stop_reason = res["stopReason"]
                        .as_str()
                        .unwrap_or("end_turn")
                        .to_string();
                    let _ = events_tx.send(ServerWsEvent::PromptCompleted {
                        session_id,
                        stop_reason,
                    });
                }
                Err(e) => {
                    error!(session_id = %session_id, error = %e, "session/prompt failed");
                    let _ = events_tx.send(ServerWsEvent::Error {
                        code: "prompt_failed".to_string(),
                        message: e.to_string(),
                    });
                }
            }
        });
        Ok(())
    }

    pub async fn steer_prompt(&self, session_id: &str, text: &str) -> Result<Value, AcpError> {
        let binding_acc = self
            .bindings
            .lock()
            .await
            .get(session_id)
            .map(|b| b.account.clone())
            .ok_or_else(|| AcpError::SessionNotBound(session_id.to_string()))?;
        let worker = self.get_worker(&binding_acc).await?;
        worker
            .request(
                "_session/steering",
                json!({
                    "sessionId": session_id,
                    "prompt": [{ "type": "text", "text": text }]
                }),
            )
            .await
    }

    pub async fn cancel_turn(&self, session_id: &str) -> Result<(), AcpError> {
        let binding_acc = self
            .bindings
            .lock()
            .await
            .get(session_id)
            .map(|b| b.account.clone())
            .ok_or_else(|| AcpError::SessionNotBound(session_id.to_string()))?;
        let worker = self.get_worker(&binding_acc).await?;
        worker
            .notify("session/cancel", json!({ "sessionId": session_id }))
            .await
    }

    pub async fn set_config_option(
        &self,
        session_id: &str,
        config_id: &str,
        value: &str,
    ) -> Result<Vec<ConfigOption>, AcpError> {
        let binding_acc = self
            .bindings
            .lock()
            .await
            .get(session_id)
            .map(|b| b.account.clone())
            .ok_or_else(|| AcpError::SessionNotBound(session_id.to_string()))?;
        let worker = self.get_worker(&binding_acc).await?;
        let res = worker
            .request(
                "session/set_config_option",
                json!({
                    "sessionId": session_id,
                    "configId": config_id,
                    "value": value
                }),
            )
            .await?;
        let parsed = parse_config_options(&res["configOptions"]);
        if !parsed.is_empty() {
            if let Some(b) = self.bindings.lock().await.get_mut(session_id) {
                b.config_options = parsed.clone();
            }
        }
        Ok(parsed)
    }

    pub async fn respond_permission(
        &self,
        request_id: &str,
        option_id: Option<&str>,
        approved: bool,
    ) -> Result<(), AcpError> {
        let entry = self
            .pending_interactions
            .lock()
            .await
            .remove(request_id)
            .ok_or_else(|| AcpError::Rpc("unknown or expired permission request".to_string()))?;

        if let PendingReply::Permission {
            worker_stdin,
            rpc_id,
            options,
        } = entry
        {
            let outcome = if approved {
                let chosen = option_id
                    .map(|s| s.to_string())
                    .or_else(|| {
                        options
                            .iter()
                            .find(|o| o.kind.contains("allow"))
                            .or_else(|| options.first())
                            .map(|o| o.option_id.clone())
                    })
                    .unwrap_or_else(|| "allow_once".to_string());
                json!({ "outcome": "selected", "optionId": chosen })
            } else {
                let deny_opt = options
                    .iter()
                    .find(|o| o.kind.contains("reject") || o.kind.contains("deny"))
                    .map(|o| o.option_id.clone());
                if let Some(d) = deny_opt {
                    json!({ "outcome": "selected", "optionId": d })
                } else {
                    json!({ "outcome": "cancelled" })
                }
            };
            let reply = json!({
                "jsonrpc": "2.0",
                "id": rpc_id,
                "result": { "outcome": outcome }
            });
            write_json_line(&worker_stdin, &reply).await?;
        }
        Ok(())
    }

    pub async fn respond_elicitation(
        &self,
        request_id: &str,
        action: &str,
        content: Option<Value>,
    ) -> Result<(), AcpError> {
        let entry = self
            .pending_interactions
            .lock()
            .await
            .remove(request_id)
            .ok_or_else(|| AcpError::Rpc("unknown or expired elicitation request".to_string()))?;

        if let PendingReply::Elicitation {
            worker_stdin,
            rpc_id,
        } = entry
        {
            let mut result = json!({ "action": action });
            if let Some(c) = content {
                result["content"] = c;
            }
            let reply = json!({
                "jsonrpc": "2.0",
                "id": rpc_id,
                "result": result
            });
            write_json_line(&worker_stdin, &reply).await?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn deduplicates_config_option_values() {
        let raw = json!([
            {
                "id": "model",
                "name": "Model",
                "category": "model",
                "currentValue": "auto",
                "options": [
                    { "value": "auto", "name": "Auto", "description": "Let Copilot pick" },
                    { "value": "auto", "name": "Auto", "_meta": { "copilotUsage": "1x" } },
                    { "value": "claude-sonnet-4.5", "name": "Claude Sonnet 4.5" }
                ]
            }
        ]);
        let parsed = parse_config_options(&raw);
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].options.len(), 2);
        assert_eq!(parsed[0].options[0].value, "auto");
        assert_eq!(parsed[0].options[1].value, "claude-sonnet-4.5");
    }
}
