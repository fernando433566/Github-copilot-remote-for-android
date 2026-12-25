use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use copilot_protocol::{ChatMessage, ProjectFolder, SessionSummary, ToolCallItem};
use rusqlite::{params, Connection, OpenFlags};
use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum StoreError {
    #[error("sqlite error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
    #[error("invalid path or project name: {0}")]
    InvalidInput(String),
    #[error("config serialization error: {0}")]
    Config(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GatewaySettings {
    #[serde(default = "default_projects_root")]
    pub projects_root: String,
}

impl Default for GatewaySettings {
    fn default() -> Self {
        Self {
            projects_root: default_projects_root(),
        }
    }
}

pub fn default_projects_root() -> String {
    if let Ok(custom) = std::env::var("COPILOT_GATEWAY_PROJECTS_ROOT") {
        let trimmed = custom.trim();
        if !trimmed.is_empty() {
            return trimmed.trim_end_matches('/').to_string();
        }
    }
    std::env::var("HOME").unwrap_or_else(|_| ".".to_string())
}

pub fn load_gateway_settings(config_dir: &Path) -> Result<GatewaySettings, StoreError> {
    let path = config_dir.join("config.toml");
    if !path.exists() {
        return Ok(GatewaySettings::default());
    }
    let raw = fs::read_to_string(path)?;
    let mut settings: GatewaySettings =
        toml::from_str(&raw).map_err(|e| StoreError::Config(e.to_string()))?;
    if settings.projects_root.trim().is_empty() {
        settings.projects_root = default_projects_root();
    }
    Ok(settings)
}

pub fn save_gateway_settings(config_dir: &Path, settings: &GatewaySettings) -> Result<(), StoreError> {
    fs::create_dir_all(config_dir)?;
    let raw = toml::to_string_pretty(settings).map_err(|e| StoreError::Config(e.to_string()))?;
    let path = config_dir.join("config.toml");
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, raw)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o600));
    }
    fs::rename(&tmp, &path)?;
    Ok(())
}

pub fn validate_projects_root(raw_path: &str) -> Result<String, StoreError> {
    let trimmed = raw_path.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return Err(StoreError::InvalidInput(
            "la ruta de proyectos no puede estar vacía".to_string(),
        ));
    }
    if trimmed.contains('\0') {
        return Err(StoreError::InvalidInput("ruta inválida".to_string()));
    }
    let path = Path::new(trimmed);
    if !path.is_absolute() {
        return Err(StoreError::InvalidInput(
            "la ruta de proyectos debe ser absoluta (empezar por /)".to_string(),
        ));
    }
    fs::create_dir_all(path)?;
    Ok(trimmed.to_string())
}

pub fn validate_and_create_project(
    projects_root: &str,
    name: &str,
) -> Result<ProjectFolder, StoreError> {
    let trimmed_name = name.trim();
    if trimmed_name.is_empty() || trimmed_name.len() > 120 {
        return Err(StoreError::InvalidInput(
            "el nombre del proyecto debe tener entre 1 y 120 caracteres".to_string(),
        ));
    }
    if trimmed_name.starts_with('.')
        || trimmed_name.contains('/')
        || trimmed_name.contains('\\')
        || trimmed_name.contains("..")
        || trimmed_name.contains('\0')
    {
        return Err(StoreError::InvalidInput(
            "nombre de proyecto inválido (sin '/', '\\', '..' ni punto inicial)".to_string(),
        ));
    }

    let root = validate_projects_root(projects_root)?;
    let target = Path::new(&root).join(trimmed_name);
    fs::create_dir_all(&target)?;
    Ok(ProjectFolder {
        name: trimmed_name.to_string(),
        path: target.to_string_lossy().to_string(),
    })
}

pub struct SessionStore {
    copilot_home: PathBuf,
    db_path: PathBuf,
}

impl SessionStore {
    pub fn from_env() -> Self {
        let copilot_home = std::env::var("COPILOT_HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|_| {
                let home = std::env::var("HOME").unwrap_or_else(|_| ".".to_string());
                PathBuf::from(home).join(".copilot")
            });
        let db_path = copilot_home.join("session-store.db");
        Self {
            copilot_home,
            db_path,
        }
    }

    pub fn from_path(path: impl AsRef<Path>) -> Self {
        let db_path = path.as_ref().to_path_buf();
        let copilot_home = db_path
            .parent()
            .map(Path::to_path_buf)
            .unwrap_or_else(|| PathBuf::from("."));
        Self {
            copilot_home,
            db_path,
        }
    }

    fn session_state_dir(&self, session_id: &str) -> PathBuf {
        self.copilot_home.join("session-state").join(session_id)
    }

    fn open_ro(&self) -> Result<Option<Connection>, StoreError> {
        if !self.db_path.exists() {
            return Ok(None);
        }
        let conn = Connection::open_with_flags(
            &self.db_path,
            OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
        )?;
        Ok(Some(conn))
    }

    pub fn list_sessions(&self, limit: usize) -> Result<Vec<SessionSummary>, StoreError> {
        let Some(conn) = self.open_ro()? else {
            return Ok(Vec::new());
        };

        let mut stmt = conn.prepare(
            "SELECT id, COALESCE(summary, ''), COALESCE(cwd, ''), repository, branch, COALESCE(updated_at, '')
             FROM sessions
             ORDER BY updated_at DESC
             LIMIT ?1",
        )?;

        let fetch_limit = (limit.clamp(1, 200) * 3) as i64;
        let rows = stmt.query_map(params![fetch_limit], |row| {
            let id: String = row.get(0)?;
            let summary: String = row.get(1)?;
            let cwd: String = row.get(2)?;
            let repository: Option<String> = row.get(3)?;
            let branch: Option<String> = row.get(4)?;
            let updated_at: String = row.get(5)?;
            let title = if summary.trim().is_empty() {
                "Sesión sin título".to_string()
            } else {
                summary
            };
            Ok(SessionSummary {
                id,
                title,
                cwd,
                repository,
                branch,
                updated_at,
                account: None,
            })
        })?;

        let state_root = self.copilot_home.join("session-state");
        let check_state_dir = state_root.is_dir();

        let mut out = Vec::new();
        for item in rows {
            let sess = item?;
            // Skip orphan DB rows whose session-state directory no longer exists on disk
            if check_state_dir && !self.session_state_dir(&sess.id).is_dir() {
                continue;
            }
            out.push(sess);
            if out.len() >= limit {
                break;
            }
        }
        Ok(out)
    }

    pub fn delete_session(&self, session_id: &str) -> Result<(), StoreError> {
        let id = session_id.trim();
        if id.is_empty()
            || id.len() > 128
            || !id
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_')
        {
            return Err(StoreError::InvalidInput("session_id inválido".to_string()));
        }

        // Remove on-disk session state directory if present
        let state_dir = self.session_state_dir(id);
        if state_dir.is_dir() {
            let _ = fs::remove_dir_all(&state_dir);
        }

        if self.db_path.exists() {
            let mut conn = Connection::open(&self.db_path)?;
            let tx = conn.transaction()?;
            for sql in [
                "DELETE FROM turns WHERE session_id = ?1",
                "DELETE FROM checkpoints WHERE session_id = ?1",
                "DELETE FROM session_files WHERE session_id = ?1",
                "DELETE FROM session_refs WHERE session_id = ?1",
                "DELETE FROM forge_trajectory_events WHERE session_id = ?1",
                "DELETE FROM assistant_usage_events WHERE session_id = ?1",
                "DELETE FROM sessions WHERE id = ?1",
            ] {
                let _ = tx.execute(sql, params![id]);
            }
            tx.commit()?;
        }
        Ok(())
    }

    pub fn get_session_history(&self, session_id: &str) -> Result<Vec<ChatMessage>, StoreError> {
        let Some(conn) = self.open_ro()? else {
            return Ok(Vec::new());
        };

        let mut tool_calls_by_turn: BTreeMap<i64, Vec<ToolCallItem>> = BTreeMap::new();
        if let Ok(mut tc_stmt) = conn.prepare(
            "SELECT turn_index, COALESCE(tool_call_id, ''), COALESCE(event_type, ''), command, output, exit_code
             FROM forge_trajectory_events
             WHERE session_id = ?1
             ORDER BY id ASC",
        ) {
            if let Ok(tc_rows) = tc_stmt.query_map(params![session_id], |row| {
                let turn_idx: i64 = row.get::<_, Option<i64>>(0)?.unwrap_or(-1);
                let call_id: String = row.get(1)?;
                let event_type: String = row.get(2)?;
                let command: Option<String> = row.get(3)?;
                let output: Option<String> = row.get(4)?;
                let exit_code: Option<i64> = row.get(5)?;
                Ok((turn_idx, call_id, event_type, command, output, exit_code))
            }) {
                for (idx, item) in tc_rows.flatten().enumerate() {
                    let (turn_idx, call_id, event_type, command, output, exit_code) = item;
                    let title = command
                        .as_deref()
                        .filter(|s| !s.is_empty())
                        .map(|s| s.chars().take(80).collect::<String>())
                        .unwrap_or_else(|| event_type.clone());
                    let status = match exit_code {
                        Some(0) => "completed".to_string(),
                        Some(_) => "failed".to_string(),
                        None => "completed".to_string(),
                    };
                    let truncated_out = output.map(|o| {
                        if o.chars().count() > 2000 {
                            let prefix: String = o.chars().take(2000).collect();
                            format!("{prefix}\n… (truncado)")
                        } else {
                            o
                        }
                    });
                    tool_calls_by_turn.entry(turn_idx).or_default().push(ToolCallItem {
                        id: if call_id.is_empty() {
                            format!("hist-tc-{idx}")
                        } else {
                            call_id
                        },
                        title,
                        kind: event_type,
                        status,
                        input: command,
                        output: truncated_out,
                    });
                }
            }
        }

        let mut stmt = conn.prepare(
            "SELECT turn_index, user_message, assistant_response, COALESCE(timestamp, '')
             FROM turns
             WHERE session_id = ?1
             ORDER BY turn_index ASC",
        )?;

        let rows = stmt.query_map(params![session_id], |row| {
            let turn_index: i64 = row.get(0)?;
            let user_msg: Option<String> = row.get(1)?;
            let assistant_msg: Option<String> = row.get(2)?;
            let ts: String = row.get(3)?;
            Ok((turn_index, user_msg, assistant_msg, ts))
        })?;

        let mut messages = Vec::new();
        for row in rows {
            let (turn_index, user_msg, assistant_msg, ts) = row?;
            if let Some(u) = user_msg.filter(|s| !s.trim().is_empty()) {
                messages.push(ChatMessage {
                    id: format!("{session_id}-t{turn_index}-u"),
                    role: "user".to_string(),
                    content: u,
                    timestamp: ts.clone(),
                    tool_calls: Vec::new(),
                });
            }
            let tool_calls = tool_calls_by_turn.remove(&turn_index).unwrap_or_default();
            if let Some(a) = assistant_msg.filter(|s| !s.trim().is_empty()) {
                messages.push(ChatMessage {
                    id: format!("{session_id}-t{turn_index}-a"),
                    role: "assistant".to_string(),
                    content: a,
                    timestamp: ts,
                    tool_calls,
                });
            } else if !tool_calls.is_empty() {
                messages.push(ChatMessage {
                    id: format!("{session_id}-t{turn_index}-a"),
                    role: "assistant".to_string(),
                    content: String::new(),
                    timestamp: ts,
                    tool_calls,
                });
            }
        }
        Ok(messages)
    }

    pub fn list_projects(
        &self,
        extra_roots: &[String],
        trusted_folders: &[String],
    ) -> Result<Vec<ProjectFolder>, StoreError> {
        let mut by_canonical: BTreeMap<String, ProjectFolder> = BTreeMap::new();

        let mut add_path = |raw: &str| {
            let trimmed = raw.trim().trim_end_matches('/');
            if trimmed.is_empty() {
                return;
            }
            let p = Path::new(trimmed);
            // Only include real, existing directories on disk!
            if !p.is_dir() {
                return;
            }
            let canonical = fs::canonicalize(p)
                .map(|c| c.to_string_lossy().to_string())
                .unwrap_or_else(|_| trimmed.to_string());
            let name = Path::new(&canonical)
                .file_name()
                .and_then(|n| n.to_str())
                .filter(|s| !s.is_empty())
                .unwrap_or(&canonical)
                .to_string();
            by_canonical
                .entry(canonical.clone())
                .or_insert_with(|| ProjectFolder {
                    name,
                    path: canonical,
                });
        };

        for root in extra_roots {
            let p = Path::new(root);
            if p.is_dir() {
                if let Ok(entries) = fs::read_dir(p) {
                    for entry in entries.flatten() {
                        let ep = entry.path();
                        if ep.is_dir() {
                            if let Some(s) = ep.to_str() {
                                add_path(s);
                            }
                        }
                    }
                }
            }
        }

        for tf in trusted_folders {
            add_path(tf);
        }

        if let Ok(sessions) = self.list_sessions(100) {
            for s in sessions {
                if !s.cwd.trim().is_empty() {
                    add_path(&s.cwd);
                }
            }
        }

        let mut projects: Vec<ProjectFolder> = by_canonical.into_values().collect();
        projects.sort_by(|a, b| a.name.to_lowercase().cmp(&b.name.to_lowercase()));
        Ok(projects)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn creates_project_inside_root_and_rejects_traversal() {
        let base = std::env::temp_dir().join(format!("copilot-store-test-{}", std::process::id()));
        let _ = fs::remove_dir_all(&base);
        fs::create_dir_all(&base).unwrap();

        let root_dir = base.join("projects");
        let root_str = root_dir.to_string_lossy().to_string();

        let created = validate_and_create_project(&root_str, "mi-app").unwrap();
        assert_eq!(created.name, "mi-app");
        assert!(Path::new(&created.path).is_dir());
        assert!(created.path.starts_with(&root_str));

        // Reject traversal & invalid names
        assert!(validate_and_create_project(&root_str, "../evil").is_err());
        assert!(validate_and_create_project(&root_str, "a/b").is_err());
        assert!(validate_and_create_project(&root_str, ".hidden").is_err());
        assert!(validate_and_create_project(&root_str, "   ").is_err());
        assert!(validate_projects_root("relative/path").is_err());

        // Settings persistence roundtrip
        let cfg_dir = base.join("cfg");
        let s = GatewaySettings {
            projects_root: root_str.clone(),
        };
        save_gateway_settings(&cfg_dir, &s).unwrap();
        let loaded = load_gateway_settings(&cfg_dir).unwrap();
        assert_eq!(loaded.projects_root, root_str);

        let _ = fs::remove_dir_all(&base);
    }
}
