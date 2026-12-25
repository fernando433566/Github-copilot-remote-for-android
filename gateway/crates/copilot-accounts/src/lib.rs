use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

use copilot_protocol::AccountInfo;
use serde::Deserialize;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum AccountsError {
    #[error("failed to read copilot config at {0}: {1}")]
    Io(PathBuf, std::io::Error),
    #[error("failed to parse copilot config JSON: {0}")]
    Parse(#[from] serde_json::Error),
    #[error("account '{0}' not found or missing token")]
    AccountNotFound(String),
}

#[derive(Debug, Deserialize)]
struct CopilotConfigFile {
    #[serde(default, rename = "loggedInUsers")]
    logged_in_users: Vec<LoggedInUser>,
    #[serde(default, rename = "lastLoggedInUser")]
    last_logged_in_user: Option<LastLoggedInUser>,
    #[serde(default, rename = "authTokens")]
    auth_tokens: HashMap<String, TokenEntry>,
    #[serde(default, rename = "trustedFolders")]
    trusted_folders: Vec<String>,
}

#[derive(Debug, Deserialize)]
struct LoggedInUser {
    host: String,
    login: String,
    #[serde(default)]
    kind: String,
}

#[derive(Debug, Deserialize)]
struct LastLoggedInUser {
    #[serde(default)]
    host: String,
    login: String,
}

#[derive(Debug, Deserialize)]
struct TokenEntry {
    token: String,
}

pub struct AccountsRegistry {
    config_path: PathBuf,
}

impl AccountsRegistry {
    pub fn from_env() -> Self {
        let copilot_home = std::env::var("COPILOT_HOME")
            .map(PathBuf::from)
            .unwrap_or_else(|_| {
                let home = std::env::var("HOME").unwrap_or_else(|_| ".".to_string());
                PathBuf::from(home).join(".copilot")
            });
        Self {
            config_path: copilot_home.join("config.json"),
        }
    }

    pub fn from_path(path: impl AsRef<Path>) -> Self {
        Self {
            config_path: path.as_ref().to_path_buf(),
        }
    }

    pub fn config_path(&self) -> &Path {
        &self.config_path
    }

    fn load_config(&self) -> Result<CopilotConfigFile, AccountsError> {
        let raw = fs::read_to_string(&self.config_path)
            .map_err(|e| AccountsError::Io(self.config_path.clone(), e))?;
        parse_copilot_config_jsonc(&raw)
    }

    pub fn list_accounts(&self) -> Result<Vec<AccountInfo>, AccountsError> {
        let cfg = self.load_config()?;
        let default_login = cfg
            .last_logged_in_user
            .as_ref()
            .map(|u| (u.host.as_str(), u.login.as_str()));

        let accounts = cfg
            .logged_in_users
            .into_iter()
            .map(|u| {
                let is_default = default_login
                    .map(|(h, l)| l == u.login && (h.is_empty() || h == u.host))
                    .unwrap_or(false);
                AccountInfo {
                    login: u.login,
                    host: u.host,
                    kind: if u.kind.is_empty() {
                        "githubDotCom".to_string()
                    } else {
                        u.kind
                    },
                    is_default,
                }
            })
            .collect();
        Ok(accounts)
    }

    pub fn default_account_login(&self) -> Result<Option<String>, AccountsError> {
        let cfg = self.load_config()?;
        Ok(cfg
            .last_logged_in_user
            .map(|u| u.login)
            .or_else(|| cfg.logged_in_users.first().map(|u| u.login.clone())))
    }

    pub fn resolve_token(&self, login: &str) -> Result<String, AccountsError> {
        let cfg = self.load_config()?;
        let target = login.trim();

        let host = cfg
            .logged_in_users
            .iter()
            .find(|u| u.login == target)
            .map(|u| u.host.as_str())
            .unwrap_or("https://github.com");

        let exact_key = format!("{host}:{target}");
        if let Some(entry) = cfg.auth_tokens.get(&exact_key) {
            if !entry.token.trim().is_empty() {
                return Ok(entry.token.clone());
            }
        }

        let github_key = format!("{host}:{target}:github");
        if let Some(entry) = cfg.auth_tokens.get(&github_key) {
            if !entry.token.trim().is_empty() {
                return Ok(entry.token.clone());
            }
        }

        // Fallback: find any key matching `:{target}` or `:{target}:github`
        let suffix_plain = format!(":{target}");
        let suffix_gh = format!(":{target}:github");
        for (k, v) in cfg.auth_tokens {
            if (k.ends_with(&suffix_plain) || k.ends_with(&suffix_gh)) && !v.token.trim().is_empty()
            {
                return Ok(v.token);
            }
        }

        Err(AccountsError::AccountNotFound(target.to_string()))
    }

    pub fn list_trusted_folders(&self) -> Result<Vec<String>, AccountsError> {
        let cfg = self.load_config()?;
        Ok(cfg.trusted_folders)
    }
}

/// Strips standalone `//` comment lines from Copilot's `config.json` without
/// touching `https://` URLs inside JSON strings.
fn parse_copilot_config_jsonc(raw: &str) -> Result<CopilotConfigFile, AccountsError> {
    let cleaned: String = raw
        .lines()
        .filter(|line| !line.trim_start().starts_with("//"))
        .collect::<Vec<_>>()
        .join("\n");
    let cfg: CopilotConfigFile = serde_json::from_str(&cleaned)?;
    Ok(cfg)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = r#"// User settings belong in settings.json.
// This file is managed automatically.
{
  "firstLaunchAt": "2026-01-01T00:00:00.000Z",
  "authTokens": {
    "https://github.com:alice:github": { "token": "gho_test_alpha" },
    "https://github.com:alice": { "token": "gho_test_alpha_main" },
    "https://github.com:bob": { "token": "gho_test_beta_main" }
  },
  "loggedInUsers": [
    { "host": "https://github.com", "login": "alice", "kind": "githubDotCom" },
    { "host": "https://github.com", "login": "bob", "kind": "githubDotCom" }
  ],
  "lastLoggedInUser": {
    "host": "https://github.com",
    "login": "alice"
  },
  "trustedFolders": [
    "/srv/projects/alpha",
    "/srv/projects/beta"
  ]
}
"#;

    #[test]
    fn parses_jsonc_and_resolves_tokens() {
        let dir = std::env::temp_dir().join(format!("copilot-acct-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let file = dir.join("config.json");
        fs::write(&file, FIXTURE).unwrap();

        let reg = AccountsRegistry::from_path(&file);
        let accounts = reg.list_accounts().unwrap();
        assert_eq!(accounts.len(), 2);
        assert_eq!(accounts[0].login, "alice");
        assert!(accounts[0].is_default);
        assert_eq!(accounts[1].login, "bob");
        assert!(!accounts[1].is_default);

        assert_eq!(reg.resolve_token("alice").unwrap(), "gho_test_alpha_main");
        assert_eq!(reg.resolve_token("bob").unwrap(), "gho_test_beta_main");
        assert!(reg.resolve_token("unknown-user").is_err());

        let folders = reg.list_trusted_folders().unwrap();
        assert_eq!(folders.len(), 2);

        let _ = fs::remove_dir_all(&dir);
    }
}
