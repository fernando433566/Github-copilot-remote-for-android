use std::net::SocketAddr;
use std::sync::Arc;

use anyhow::Result;
use axum::extract::ws::{Message, WebSocket, WebSocketUpgrade};
use axum::extract::{Path as AxumPath, Request, State};
use axum::http::{header, StatusCode};
use axum::middleware::{self, Next};
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post, put};
use axum::{Json, Router};
use clap::{Parser, Subcommand};
use copilot_acp::AcpManager;
use copilot_accounts::AccountsRegistry;
use copilot_protocol::{
    BootstrapResponse, ChallengeRequest, ChallengeResponse, ClientWsMessage, CreateProjectRequest,
    CreateProjectResponse, PairRequest, PairResponse, ServerWsEvent, UpdateProjectsRootRequest,
    UpdateProjectsRootResponse, VerifyRequest, VerifyResponse,
};
use copilot_security::{SecurityError, SecurityManager};
use copilot_store::{
    load_gateway_settings, save_gateway_settings, validate_and_create_project,
    validate_projects_root, GatewaySettings, SessionStore,
};
use futures_util::{SinkExt, StreamExt};
use tokio::sync::{broadcast, RwLock};
use tower_http::trace::TraceLayer;
use tracing::{error, info, warn};

#[derive(Parser)]
#[command(name = "copilot-gateway", about = "Hardened Rust gateway for GitHub Copilot CLI (ACP)")]
struct Cli {
    #[command(subcommand)]
    command: Commands,
}

#[derive(Subcommand)]
enum Commands {
    /// Run the HTTP/WebSocket gateway (localhost only by default)
    Serve {
        #[arg(long, default_value = "127.0.0.1:8787")]
        bind: String,
    },
    /// Generate a single-use pairing code for your Android device
    Pair {
        #[arg(long, default_value_t = 180)]
        ttl: i64,
    },
    /// Manage whitelisted hardware-key devices
    Whitelist {
        #[command(subcommand)]
        action: WhitelistAction,
    },
    /// Manage active authentication sessions and tokens
    Auth {
        #[command(subcommand)]
        action: AuthAction,
    },
    /// View or update gateway configuration (e.g. projects-root)
    Config {
        #[command(subcommand)]
        action: ConfigAction,
    },
    /// Show gateway status, whitelisted devices, and detected Copilot accounts
    Status,
}

#[derive(Subcommand)]
enum ConfigAction {
    /// Get or set the default directory where new project folders are created
    ProjectsRoot {
        path: Option<String>,
    },
}

#[derive(Subcommand)]
enum AuthAction {
    /// Immediately revoke all active bearer tokens and disconnect live WebSocket sessions
    RevokeAll,
}

#[derive(Subcommand)]
enum WhitelistAction {
    List,
    Add {
        device_id: String,
        public_key_spki_b64: String,
        #[arg(default_value = "Android Device")]
        name: String,
    },
    Revoke {
        device_id: String,
    },
    /// Remove all whitelisted devices and revoke all active sessions
    Clear,
    /// Configure maximum number of Android devices allowed (default: 1)
    MaxDevices {
        count: usize,
    },
}

#[derive(Clone)]
struct AppState {
    security: Arc<SecurityManager>,
    accounts: Arc<AccountsRegistry>,
    store: Arc<SessionStore>,
    acp: Arc<AcpManager>,
    projects_root: Arc<RwLock<String>>,
    host_name: String,
}

#[tokio::main]
async fn main() -> Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "copilot_gateway=info,copilot_acp=info".into()),
        )
        .init();

    let cli = Cli::parse();
    let security = Arc::new(SecurityManager::open(SecurityManager::default_config_dir())?);
    let accounts = Arc::new(AccountsRegistry::from_env());
    let store = Arc::new(SessionStore::from_env());

    match cli.command {
        Commands::Serve { bind } => {
            let addr: SocketAddr = bind.parse()?;
            if !addr.ip().is_loopback() {
                warn!(
                    bind = %addr,
                    "binding to non-loopback address; prefer 127.0.0.1 behind Cloudflare Tunnel"
                );
            }
            let acp = Arc::new(AcpManager::new(accounts.clone()));
            let settings = load_gateway_settings(security.config_dir()).unwrap_or_default();
            info!(projects_root = %settings.projects_root, "loaded projects root");
            let projects_root = Arc::new(RwLock::new(settings.projects_root));
            let host_name = std::env::var("HOSTNAME")
                .or_else(|_| std::fs::read_to_string("/etc/hostname").map(|s| s.trim().to_string()))
                .unwrap_or_else(|_| "copilot-host".to_string());

            let state = AppState {
                security,
                accounts,
                store,
                acp,
                projects_root,
                host_name,
            };

            let protected = Router::new()
                .route("/api/v1/bootstrap", get(handle_bootstrap))
                .route("/api/v1/accounts", get(handle_accounts))
                .route("/api/v1/projects", get(handle_projects).post(handle_create_project))
                .route("/api/v1/settings/projects-root", put(handle_update_projects_root))
                .route("/api/v1/sessions", get(handle_sessions))
                .route("/api/v1/sessions/{id}", delete(handle_delete_session))
                .route("/api/v1/sessions/{id}/history", get(handle_session_history))
                .route("/api/v1/ws", get(handle_ws_upgrade))
                .route_layer(middleware::from_fn_with_state(state.clone(), require_auth));

            let app = Router::new()
                .route("/health", get(|| async { "ok" }))
                .route("/api/v1/auth/pair", post(handle_pair))
                .route("/api/v1/auth/challenge", post(handle_challenge))
                .route("/api/v1/auth/verify", post(handle_verify))
                .merge(protected)
                .fallback(|| async { StatusCode::FORBIDDEN })
                .layer(TraceLayer::new_for_http())
                .with_state(state);

            info!(bind = %addr, "copilot-gateway listening");
            let listener = tokio::net::TcpListener::bind(addr).await?;
            axum::serve(listener, app)
                .with_graceful_shutdown(shutdown_signal())
                .await?;
        }
        Commands::Pair { ttl } => {
            let wl = security.load_whitelist()?;
            if wl.allowed_devices.len() >= wl.max_devices {
                println!(
                    "ADVERTENCIA: La whitelist ya está llena ({}/{} dispositivos). Ejecuta `copilot-gateway whitelist clear` o `revoke <id>` antes de emparejar un nuevo móvil.",
                    wl.allowed_devices.len(),
                    wl.max_devices
                );
            }
            let p = security.create_pairing_code(ttl)?;
            println!("=== Código de vinculación único (caduca en {ttl}s) ===");
            println!("CODE: {}", p.code);
            println!("EXPIRES_AT: {}", p.expires_at);
            println!("Introdúcelo en la app Android junto a la URL de tu Cloudflare Tunnel.");
        }
        Commands::Whitelist { action } => match action {
            WhitelistAction::List => {
                let wl = security.load_whitelist()?;
                println!("registration_locked = {}", wl.registration_locked);
                println!("max_devices         = {}", wl.max_devices);
                if wl.allowed_devices.is_empty() {
                    println!("(ningún dispositivo autorizado)");
                } else {
                    for d in wl.allowed_devices {
                        println!(
                            "- {} | {} | fp={} | added={}",
                            d.device_id, d.device_name, d.fingerprint_sha256, d.added_at
                        );
                    }
                }
            }
            WhitelistAction::Add {
                device_id,
                public_key_spki_b64,
                name,
            } => {
                let d = security.add_device_manual(&device_id, &public_key_spki_b64, &name)?;
                println!("Dispositivo autorizado: {} (fp={})", d.device_id, d.fingerprint_sha256);
            }
            WhitelistAction::Revoke { device_id } => {
                if security.revoke_device(&device_id)? {
                    println!("Dispositivo revocado: {device_id}");
                } else {
                    println!("No encontrado: {device_id}");
                }
            }
            WhitelistAction::Clear => {
                security.clear_devices()?;
                println!("Whitelist vaciada, sesiones revocadas y registro bloqueado.");
            }
            WhitelistAction::MaxDevices { count } => {
                let effective = security.set_max_devices(count)?;
                println!("Máximo de dispositivos autorizados actualizado a: {effective}");
            }
        },
        Commands::Auth { action } => match action {
            AuthAction::RevokeAll => {
                security.revoke_all_sessions()?;
                println!("Todos los tokens y sesiones WebSocket activas han sido revocados.");
            }
        },
        Commands::Config { action } => match action {
            ConfigAction::ProjectsRoot { path } => {
                if let Some(new_path) = path {
                    let validated = validate_projects_root(&new_path)?;
                    save_gateway_settings(
                        security.config_dir(),
                        &GatewaySettings {
                            projects_root: validated.clone(),
                        },
                    )?;
                    println!("Ruta de proyectos actualizada: {validated}");
                } else {
                    let settings = load_gateway_settings(security.config_dir())?;
                    println!("{}", settings.projects_root);
                }
            }
        },
        Commands::Status => {
            let wl = security.load_whitelist()?;
            let settings = load_gateway_settings(security.config_dir()).unwrap_or_default();
            println!("Config dir    : {}", security.config_dir().display());
            println!("Projects root : {}", settings.projects_root);
            println!("Devices       : {}/{}", wl.allowed_devices.len(), wl.max_devices);
            for d in wl.allowed_devices {
                println!("  * {} ({}) fp={}…", d.device_id, d.device_name, &d.fingerprint_sha256[..16]);
            }
            match accounts.list_accounts() {
                Ok(accts) => {
                    println!("Accounts   : {}", accts.len());
                    for a in accts {
                        let def = if a.is_default { " [default]" } else { "" };
                        println!("  * {} ({}){}", a.login, a.host, def);
                    }
                }
                Err(e) => println!("Accounts   : error ({e})"),
            }
        }
    }

    Ok(())
}

async fn shutdown_signal() {
    let _ = tokio::signal::ctrl_c().await;
    info!("shutdown signal received");
}

// ---------------------------------------------------------------------------
// Fail-closed Auth Middleware & Endpoints
// ---------------------------------------------------------------------------

async fn require_auth(
    State(state): State<AppState>,
    req: Request,
    next: Next,
) -> Response {
    let token = req
        .headers()
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .map(str::trim);

    let Some(tok) = token else {
        return StatusCode::FORBIDDEN.into_response();
    };
    if state.security.verify_bearer_token(tok).is_err() {
        return StatusCode::FORBIDDEN.into_response();
    }
    next.run(req).await
}

async fn handle_pair(
    State(state): State<AppState>,
    Json(req): Json<PairRequest>,
) -> Response {
    match state.security.pair_device(
        &req.pairing_code,
        &req.device_id,
        &req.device_name,
        &req.public_key_spki_b64,
        req.timestamp,
        &req.signature_b64,
    ) {
        Ok(device) => (
            StatusCode::OK,
            Json(PairResponse {
                device_id: device.device_id,
                fingerprint_sha256: device.fingerprint_sha256,
                status: "paired".to_string(),
            }),
        )
            .into_response(),
        Err(SecurityError::RateLimited) => StatusCode::TOO_MANY_REQUESTS.into_response(),
        Err(_) => StatusCode::FORBIDDEN.into_response(),
    }
}

async fn handle_challenge(
    State(state): State<AppState>,
    Json(req): Json<ChallengeRequest>,
) -> Response {
    match state.security.issue_challenge(&req.device_id) {
        Ok(ch) => (
            StatusCode::OK,
            Json(ChallengeResponse {
                challenge_id: ch.challenge_id,
                nonce_b64: ch.nonce_b64,
                expires_at: ch.expires_at,
            }),
        )
            .into_response(),
        Err(SecurityError::RateLimited) => StatusCode::TOO_MANY_REQUESTS.into_response(),
        Err(_) => StatusCode::FORBIDDEN.into_response(),
    }
}

async fn handle_verify(
    State(state): State<AppState>,
    Json(req): Json<VerifyRequest>,
) -> Response {
    match state.security.verify_challenge(
        &req.device_id,
        &req.challenge_id,
        req.timestamp,
        &req.signature_b64,
    ) {
        Ok(tok) => (
            StatusCode::OK,
            Json(VerifyResponse {
                access_token: tok.access_token,
                expires_at: tok.expires_at,
                device_id: tok.device_id,
            }),
        )
            .into_response(),
        Err(SecurityError::RateLimited) => StatusCode::TOO_MANY_REQUESTS.into_response(),
        Err(_) => StatusCode::FORBIDDEN.into_response(),
    }
}

// ---------------------------------------------------------------------------
// Authenticated REST Endpoints
// ---------------------------------------------------------------------------

async fn handle_bootstrap(State(state): State<AppState>) -> Response {
    let accts = state.accounts.list_accounts().unwrap_or_default();
    let active_account = state.accounts.default_account_login().ok().flatten();
    let trusted = state.accounts.list_trusted_folders().unwrap_or_default();
    let root = state.projects_root.read().await.clone();
    let projects = state
        .store
        .list_projects(&[root.clone()], &trusted)
        .unwrap_or_default();
    let sessions = state.store.list_sessions(30).unwrap_or_default();

    Json(BootstrapResponse {
        host_name: state.host_name.clone(),
        accounts: accts,
        active_account,
        projects_root: root,
        projects,
        sessions,
    })
    .into_response()
}

async fn handle_accounts(State(state): State<AppState>) -> Response {
    match state.accounts.list_accounts() {
        Ok(accts) => Json(accts).into_response(),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

async fn handle_projects(State(state): State<AppState>) -> Response {
    let trusted = state.accounts.list_trusted_folders().unwrap_or_default();
    let root = state.projects_root.read().await.clone();
    match state.store.list_projects(&[root], &trusted) {
        Ok(projects) => Json(projects).into_response(),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

async fn handle_update_projects_root(
    State(state): State<AppState>,
    Json(req): Json<UpdateProjectsRootRequest>,
) -> Response {
    let validated = match validate_projects_root(&req.projects_root) {
        Ok(p) => p,
        Err(e) => return (StatusCode::BAD_REQUEST, e.to_string()).into_response(),
    };
    if let Err(e) = save_gateway_settings(
        state.security.config_dir(),
        &GatewaySettings {
            projects_root: validated.clone(),
        },
    ) {
        return (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response();
    }
    *state.projects_root.write().await = validated.clone();
    let trusted = state.accounts.list_trusted_folders().unwrap_or_default();
    let projects = state
        .store
        .list_projects(&[validated.clone()], &trusted)
        .unwrap_or_default();
    info!(projects_root = %validated, "updated projects root");
    Json(UpdateProjectsRootResponse {
        projects_root: validated,
        projects,
    })
    .into_response()
}

async fn handle_create_project(
    State(state): State<AppState>,
    Json(req): Json<CreateProjectRequest>,
) -> Response {
    let active_root = state.projects_root.read().await.clone();
    if let Some(parent) = req.parent_dir.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        if parent.trim_end_matches('/') != active_root.trim_end_matches('/') {
            return (
                StatusCode::BAD_REQUEST,
                "parent_dir debe coincidir con la ruta de proyectos configurada",
            )
                .into_response();
        }
    }
    let project = match validate_and_create_project(&active_root, &req.name) {
        Ok(p) => p,
        Err(e) => return (StatusCode::BAD_REQUEST, e.to_string()).into_response(),
    };
    let trusted = state.accounts.list_trusted_folders().unwrap_or_default();
    let projects = state
        .store
        .list_projects(&[active_root], &trusted)
        .unwrap_or_default();
    info!(project = %project.path, "created project directory");
    (
        StatusCode::CREATED,
        Json(CreateProjectResponse { project, projects }),
    )
        .into_response()
}

async fn handle_sessions(State(state): State<AppState>) -> Response {
    match state.store.list_sessions(50) {
        Ok(sessions) => Json(sessions).into_response(),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

async fn handle_delete_session(
    State(state): State<AppState>,
    AxumPath(session_id): AxumPath<String>,
) -> Response {
    state.acp.close_session(&session_id).await;
    match state.store.delete_session(&session_id) {
        Ok(()) => {
            info!(session_id = %session_id, "deleted session");
            StatusCode::NO_CONTENT.into_response()
        }
        Err(e) => (StatusCode::BAD_REQUEST, e.to_string()).into_response(),
    }
}

async fn handle_session_history(
    State(state): State<AppState>,
    AxumPath(session_id): AxumPath<String>,
) -> Response {
    match state.store.get_session_history(&session_id) {
        Ok(history) => Json(history).into_response(),
        Err(e) => (StatusCode::INTERNAL_SERVER_ERROR, e.to_string()).into_response(),
    }
}

// ---------------------------------------------------------------------------
// Authenticated WebSocket Bridge
// ---------------------------------------------------------------------------

async fn handle_ws_upgrade(
    State(state): State<AppState>,
    headers: axum::http::HeaderMap,
    ws: WebSocketUpgrade,
) -> Response {
    let token = headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .map(str::trim)
        .unwrap_or("")
        .to_string();
    ws.on_upgrade(move |socket| run_ws_session(state, socket, token))
}

async fn run_ws_session(state: AppState, socket: WebSocket, bearer_token: String) {
    let (mut ws_tx, mut ws_rx) = socket.split();
    let mut events_rx = state.acp.subscribe();

    // Send initial Hello with accounts, projects_root & projects
    let root = state.projects_root.read().await.clone();
    let hello = ServerWsEvent::Hello {
        accounts: state.accounts.list_accounts().unwrap_or_default(),
        projects_root: root.clone(),
        projects: state
            .store
            .list_projects(
                &[root],
                &state.accounts.list_trusted_folders().unwrap_or_default(),
            )
            .unwrap_or_default(),
        active_account: state.accounts.default_account_login().ok().flatten(),
        host_name: state.host_name.clone(),
    };
    if send_event(&mut ws_tx, &hello).await.is_err() {
        return;
    }

    let (direct_tx, mut direct_rx) = tokio::sync::mpsc::channel::<ServerWsEvent>(128);
    let security_for_writer = state.security.clone();
    let token_for_writer = bearer_token.clone();

    // Outbound task forwarding both ACP broadcast events and direct replies,
    // plus periodic re-verification so revoked devices are disconnected promptly.
    let writer = tokio::spawn(async move {
        let mut auth_tick = tokio::time::interval(std::time::Duration::from_secs(30));
        loop {
            tokio::select! {
                _ = auth_tick.tick() => {
                    if security_for_writer.verify_bearer_token(&token_for_writer).is_err() {
                        let _ = ws_tx.send(Message::Close(None)).await;
                        break;
                    }
                }
                ev = direct_rx.recv() => {
                    match ev {
                        Some(msg) => {
                            if send_event(&mut ws_tx, &msg).await.is_err() {
                                break;
                            }
                        }
                        None => break,
                    }
                }
                res = events_rx.recv() => {
                    match res {
                        Ok(msg) => {
                            if send_event(&mut ws_tx, &msg).await.is_err() {
                                break;
                            }
                        }
                        Err(broadcast::error::RecvError::Lagged(n)) => {
                            warn!(skipped = n, "ws client lagged behind ACP stream");
                        }
                        Err(broadcast::error::RecvError::Closed) => break,
                    }
                }
            }
        }
    });

    while let Some(Ok(msg)) = ws_rx.next().await {
        // Re-verify token & whitelist on every inbound message (fail-closed on revocation)
        if state.security.verify_bearer_token(&bearer_token).is_err() {
            warn!("closing WebSocket: bearer token revoked or expired");
            break;
        }
        let text = match msg {
            Message::Text(t) => t,
            Message::Close(_) => break,
            _ => continue,
        };
        let parsed: ClientWsMessage = match serde_json::from_str(&text) {
            Ok(m) => m,
            Err(e) => {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "invalid_message".to_string(),
                        message: e.to_string(),
                    })
                    .await;
                continue;
            }
        };

        handle_client_ws_message(&state, &direct_tx, parsed).await;
    }

    writer.abort();
}

async fn handle_client_ws_message(
    state: &AppState,
    direct_tx: &tokio::sync::mpsc::Sender<ServerWsEvent>,
    msg: ClientWsMessage,
) {
    match msg {
        ClientWsMessage::Ping => {
            let _ = direct_tx.send(ServerWsEvent::Pong).await;
        }
        ClientWsMessage::ListSessions => {
            let sessions = state.store.list_sessions(50).unwrap_or_default();
            let _ = direct_tx.send(ServerWsEvent::SessionsList { sessions }).await;
        }
        ClientWsMessage::CreateSession {
            cwd,
            account,
            model,
            mode,
        } => {
            let fallback_root = state.projects_root.read().await.clone();
            match state
                .acp
                .create_session(
                    &cwd,
                    &fallback_root,
                    account.as_deref(),
                    model.as_deref(),
                    mode.as_deref(),
                )
                .await
            {
                Ok((session_id, valid_cwd, acc, config_options)) => {
                    let commands = state.acp.get_cached_commands(&session_id).await;
                    let _ = direct_tx
                        .send(ServerWsEvent::SessionLoaded {
                            session_id,
                            cwd: valid_cwd,
                            account: acc,
                            config_options,
                            commands,
                            history: Vec::new(),
                        })
                        .await;
                }
                Err(e) => {
                    error!(error = %e, "create_session failed");
                    let _ = direct_tx
                        .send(ServerWsEvent::Error {
                            code: "create_session_failed".to_string(),
                            message: e.to_string(),
                        })
                        .await;
                }
            }
        }
        ClientWsMessage::LoadSession {
            session_id,
            cwd,
            account,
        } => {
            let fallback_root = state.projects_root.read().await.clone();
            let history = state
                .store
                .get_session_history(&session_id)
                .unwrap_or_default();
            match state
                .acp
                .load_session(&session_id, &cwd, &fallback_root, account.as_deref())
                .await
            {
                Ok((acc, valid_cwd, config_options)) => {
                    let commands = state.acp.get_cached_commands(&session_id).await;
                    let _ = direct_tx
                        .send(ServerWsEvent::SessionLoaded {
                            session_id,
                            cwd: valid_cwd,
                            account: acc,
                            config_options,
                            commands,
                            history,
                        })
                        .await;
                }
                Err(e) => {
                    error!(session_id = %session_id, error = %e, "load_session failed");
                    let _ = direct_tx
                        .send(ServerWsEvent::Error {
                            code: "load_session_failed".to_string(),
                            message: e.to_string(),
                        })
                        .await;
                }
            }
        }
        ClientWsMessage::SendPrompt {
            session_id,
            text,
            attachments,
        } => {
            if let Err(e) = state.acp.send_prompt(session_id, text, attachments).await {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "send_prompt_failed".to_string(),
                        message: e.to_string(),
                    })
                    .await;
            }
        }
        ClientWsMessage::SteerPrompt { session_id, text } => {
            if let Err(e) = state.acp.steer_prompt(&session_id, &text).await {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "steer_failed".to_string(),
                        message: e.to_string(),
                    })
                    .await;
            }
        }
        ClientWsMessage::CancelTurn { session_id } => {
            if let Err(e) = state.acp.cancel_turn(&session_id).await {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "cancel_failed".to_string(),
                        message: e.to_string(),
                    })
                    .await;
            }
        }
        ClientWsMessage::SetConfigOption {
            session_id,
            config_id,
            value,
        } => match state.acp.set_config_option(&session_id, &config_id, &value).await {
            Ok(config_options) => {
                if !config_options.is_empty() {
                    let _ = direct_tx
                        .send(ServerWsEvent::ConfigOptionsUpdated {
                            session_id,
                            config_options,
                        })
                        .await;
                }
            }
            Err(e) => {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "config_update_failed".to_string(),
                        message: e.to_string(),
                    })
                    .await;
            }
        },
        ClientWsMessage::SwitchAccount {
            session_id,
            account,
        } => {
            let fallback_root = state.projects_root.read().await.clone();
            match state
                .acp
                .switch_account(&session_id, &fallback_root, &account)
                .await
            {
                Ok((acc, config_options)) => {
                    let _ = direct_tx
                        .send(ServerWsEvent::AccountSwitched {
                            session_id,
                            account: acc,
                            config_options,
                        })
                        .await;
                }
                Err(e) => {
                    error!(session_id = %session_id, account = %account, error = %e, "switch_account failed");
                    let _ = direct_tx
                        .send(ServerWsEvent::Error {
                            code: "switch_account_failed".to_string(),
                            message: e.to_string(),
                        })
                        .await;
                }
            }
        }
        ClientWsMessage::RespondPermission {
            request_id,
            option_id,
            approved,
        } => {
            if let Err(e) = state
                .acp
                .respond_permission(&request_id, option_id.as_deref(), approved)
                .await
            {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "permission_reply_failed".to_string(),
                        message: e.to_string(),
                    })
                    .await;
            }
        }
        ClientWsMessage::RespondElicitation {
            request_id,
            action,
            content,
        } => {
            if let Err(e) = state
                .acp
                .respond_elicitation(&request_id, &action, content)
                .await
            {
                let _ = direct_tx
                    .send(ServerWsEvent::Error {
                        code: "elicitation_reply_failed".to_string(),
                        message: e.to_string(),
                    })
                    .await;
            }
        }
    }
}

async fn send_event(
    ws_tx: &mut futures_util::stream::SplitSink<WebSocket, Message>,
    event: &ServerWsEvent,
) -> Result<(), ()> {
    let json = serde_json::to_string(event).map_err(|_| ())?;
    ws_tx.send(Message::Text(json.into())).await.map_err(|_| ())
}
