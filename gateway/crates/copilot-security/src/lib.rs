use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use base64::engine::general_purpose::{STANDARD as BASE64_STD, URL_SAFE_NO_PAD as BASE64_URL};
use base64::Engine;
use chrono::Utc;
use hmac::{Hmac, Mac};
use p256::ecdsa::signature::Verifier;
use p256::ecdsa::{DerSignature, VerifyingKey};
use p256::pkcs8::DecodePublicKey;
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use thiserror::Error;
use uuid::Uuid;

type HmacSha256 = Hmac<Sha256>;

const CHALLENGE_TTL_SECS: i64 = 30;
const TIMESTAMP_SKEW_SECS: i64 = 60;
const TOKEN_TTL_SECS: i64 = 3600;
const RATE_LIMIT_WINDOW_SECS: i64 = 60;
const RATE_LIMIT_MAX_FAILURES: usize = 10;
const MAX_PENDING_CHALLENGES_PER_DEVICE: usize = 16;

#[derive(Debug, Error)]
pub enum SecurityError {
    #[error("unauthorized")]
    Unauthorized,
    #[error("rate limited")]
    RateLimited,
    #[error("invalid request: {0}")]
    InvalidRequest(String),
    #[error("pairing not active")]
    PairingNotActive,
    #[error("io error: {0}")]
    Io(#[from] std::io::Error),
    #[error("serialization error: {0}")]
    Serialization(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AllowedDevice {
    pub device_id: String,
    pub device_name: String,
    pub public_key_spki_b64: String,
    pub fingerprint_sha256: String,
    pub added_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct WhitelistConfig {
    #[serde(default = "default_true")]
    pub registration_locked: bool,
    #[serde(default = "default_max_devices")]
    pub max_devices: usize,
    #[serde(default)]
    pub allowed_devices: Vec<AllowedDevice>,
}

fn default_true() -> bool {
    true
}

fn default_max_devices() -> usize {
    1
}

impl Default for WhitelistConfig {
    fn default() -> Self {
        Self {
            registration_locked: true,
            max_devices: 1,
            allowed_devices: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairingCodeState {
    pub code: String,
    pub expires_at: i64,
    pub created_at: String,
}

#[derive(Debug, Clone)]
pub struct AuthenticatedDevice {
    pub device_id: String,
    pub fingerprint_sha256: String,
    pub expires_at: i64,
}

#[derive(Debug, Clone)]
pub struct ChallengeIssue {
    pub challenge_id: String,
    pub nonce_b64: String,
    pub expires_at: i64,
}

#[derive(Debug, Clone)]
pub struct IssuedToken {
    pub access_token: String,
    pub expires_at: i64,
    pub device_id: String,
}

#[derive(Debug, Clone)]
struct PendingChallenge {
    device_id: String,
    nonce_b64: String,
    expires_at: i64,
}

pub struct SecurityManager {
    config_dir: PathBuf,
    pair_lock: Mutex<()>,
    challenges: Mutex<HashMap<String, PendingChallenge>>,
    unauth_failures: Mutex<Vec<i64>>,
    device_failures: Mutex<HashMap<String, Vec<i64>>>,
}

impl SecurityManager {
    pub fn default_config_dir() -> PathBuf {
        if let Ok(custom) = std::env::var("COPILOT_GATEWAY_CONFIG_DIR") {
            return PathBuf::from(custom);
        }
        let home = std::env::var("HOME").unwrap_or_else(|_| ".".to_string());
        PathBuf::from(home).join(".config").join("copilot-gateway")
    }

    pub fn open(config_dir: impl AsRef<Path>) -> Result<Self, SecurityError> {
        let dir = config_dir.as_ref().to_path_buf();
        ensure_dir_secure(&dir)?;

        let wl_path = dir.join("whitelist.toml");
        if !wl_path.exists() {
            let default_wl = WhitelistConfig::default();
            save_whitelist_file(&wl_path, &default_wl)?;
        }

        let _ = load_or_create_secret(&dir.join("token_secret.key"))?;

        Ok(Self {
            config_dir: dir,
            pair_lock: Mutex::new(()),
            challenges: Mutex::new(HashMap::new()),
            unauth_failures: Mutex::new(Vec::new()),
            device_failures: Mutex::new(HashMap::new()),
        })
    }

    fn current_secret(&self) -> Result<[u8; 32], SecurityError> {
        load_or_create_secret(&self.config_dir.join("token_secret.key"))
    }

    /// Rotates the HMAC signing secret on disk, immediately invalidating all
    /// previously issued bearer tokens and active WebSocket sessions.
    pub fn revoke_all_sessions(&self) -> Result<(), SecurityError> {
        let mut secret = [0u8; 32];
        OsRng.fill_bytes(&mut secret);
        write_file_secure(&self.config_dir.join("token_secret.key"), &secret)?;
        self.challenges
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        Ok(())
    }

    pub fn set_max_devices(&self, max_devices: usize) -> Result<usize, SecurityError> {
        let clamped = max_devices.clamp(1, 50);
        let mut wl = self.load_whitelist()?;
        wl.max_devices = clamped;
        self.save_whitelist(&wl)?;
        Ok(clamped)
    }

    pub fn config_dir(&self) -> &Path {
        &self.config_dir
    }

    pub fn load_whitelist(&self) -> Result<WhitelistConfig, SecurityError> {
        let path = self.config_dir.join("whitelist.toml");
        if !path.exists() {
            return Ok(WhitelistConfig::default());
        }
        let raw = fs::read_to_string(path)?;
        toml::from_str(&raw).map_err(|e| SecurityError::Serialization(e.to_string()))
    }

    pub fn save_whitelist(&self, wl: &WhitelistConfig) -> Result<(), SecurityError> {
        save_whitelist_file(&self.config_dir.join("whitelist.toml"), wl)
    }

    pub fn create_pairing_code(&self, ttl_secs: i64) -> Result<PairingCodeState, SecurityError> {
        let code = generate_pairing_code();
        let now = Utc::now().timestamp();
        let state = PairingCodeState {
            code,
            expires_at: now + ttl_secs.max(30),
            created_at: Utc::now().to_rfc3339(),
        };
        let json = serde_json::to_string_pretty(&state)
            .map_err(|e| SecurityError::Serialization(e.to_string()))?;
        write_file_secure(&self.config_dir.join("pairing.json"), json.as_bytes())?;
        Ok(state)
    }

    pub fn pair_device(
        &self,
        pairing_code: &str,
        device_id: &str,
        device_name: &str,
        public_key_spki_b64: &str,
        timestamp: i64,
        signature_b64: &str,
    ) -> Result<AllowedDevice, SecurityError> {
        self.check_unauth_rate_limit()?;
        let _pair_guard = self.pair_lock.lock().unwrap_or_else(|e| e.into_inner());

        let pairing_path = self.config_dir.join("pairing.json");
        if !pairing_path.exists() {
            self.record_unauth_failure();
            return Err(SecurityError::PairingNotActive);
        }

        let raw_pairing = fs::read_to_string(&pairing_path)?;
        let pairing: PairingCodeState = match serde_json::from_str(&raw_pairing) {
            Ok(p) => p,
            Err(_) => {
                let _ = fs::remove_file(&pairing_path);
                self.record_unauth_failure();
                return Err(SecurityError::PairingNotActive);
            }
        };

        let now = Utc::now().timestamp();
        if now > pairing.expires_at {
            let _ = fs::remove_file(&pairing_path);
            self.record_unauth_failure();
            return Err(SecurityError::PairingNotActive);
        }

        let submitted_norm = pairing_code.trim().to_ascii_uppercase();
        let expected_norm = pairing.code.trim().to_ascii_uppercase();
        let code_matches: bool = submitted_norm
            .as_bytes()
            .ct_eq(expected_norm.as_bytes())
            .into();
        if !code_matches {
            self.record_unauth_failure();
            return Err(SecurityError::Unauthorized);
        }

        if (now - timestamp).abs() > TIMESTAMP_SKEW_SECS {
            self.record_unauth_failure();
            return Err(SecurityError::Unauthorized);
        }

        let mut wl = self.load_whitelist()?;
        if wl.allowed_devices.len() >= wl.max_devices {
            let _ = fs::remove_file(&pairing_path);
            self.record_unauth_failure();
            return Err(SecurityError::Unauthorized);
        }

        let (vk, spki_der) = parse_spki_public_key(public_key_spki_b64)?;
        let fingerprint = sha256_hex(&spki_der);
        let expected_device_id = &fingerprint[..24];
        let provided_id = device_id.trim();
        if provided_id.is_empty()
            || provided_id.len() > 128
            || (provided_id != expected_device_id && provided_id != fingerprint)
        {
            self.record_unauth_failure();
            return Err(SecurityError::InvalidRequest(
                "device_id does not match public key fingerprint".to_string(),
            ));
        }

        let payload = format!("pair|{}|{}|{}", submitted_norm, provided_id, timestamp);
        verify_ecdsa_der(&vk, payload.as_bytes(), signature_b64).map_err(|e| {
            self.record_unauth_failure();
            e
        })?;

        let device = AllowedDevice {
            device_id: provided_id.to_string(),
            device_name: sanitize_device_name(device_name),
            public_key_spki_b64: public_key_spki_b64.trim().to_string(),
            fingerprint_sha256: fingerprint,
            added_at: Utc::now().to_rfc3339(),
        };

        wl.allowed_devices.retain(|d| d.device_id != device.device_id);
        wl.allowed_devices.push(device.clone());
        wl.registration_locked = true;
        self.save_whitelist(&wl)?;

        // Delete pairing code immediately while holding pair_lock (strictly single-use)
        let _ = fs::remove_file(&pairing_path);
        Ok(device)
    }

    pub fn add_device_manual(
        &self,
        device_id: &str,
        public_key_spki_b64: &str,
        device_name: &str,
    ) -> Result<AllowedDevice, SecurityError> {
        let (_vk, spki_der) = parse_spki_public_key(public_key_spki_b64)?;
        let fingerprint = sha256_hex(&spki_der);
        let mut wl = self.load_whitelist()?;
        let device = AllowedDevice {
            device_id: device_id.trim().to_string(),
            device_name: sanitize_device_name(device_name),
            public_key_spki_b64: public_key_spki_b64.trim().to_string(),
            fingerprint_sha256: fingerprint,
            added_at: Utc::now().to_rfc3339(),
        };
        wl.allowed_devices.retain(|d| d.device_id != device.device_id);
        wl.allowed_devices.push(device.clone());
        wl.registration_locked = true;
        self.save_whitelist(&wl)?;
        Ok(device)
    }

    pub fn revoke_device(&self, device_id: &str) -> Result<bool, SecurityError> {
        let mut wl = self.load_whitelist()?;
        let before = wl.allowed_devices.len();
        wl.allowed_devices.retain(|d| d.device_id != device_id.trim());
        let removed = wl.allowed_devices.len() < before;
        if removed {
            self.save_whitelist(&wl)?;
        }
        Ok(removed)
    }

    pub fn clear_devices(&self) -> Result<(), SecurityError> {
        let mut wl = self.load_whitelist()?;
        wl.allowed_devices.clear();
        wl.registration_locked = true;
        self.save_whitelist(&wl)?;
        let _ = fs::remove_file(self.config_dir.join("pairing.json"));
        self.revoke_all_sessions()?;
        Ok(())
    }

    pub fn issue_challenge(&self, device_id: &str) -> Result<ChallengeIssue, SecurityError> {
        let dev_id = device_id.trim();
        let wl = self.load_whitelist()?;
        let allowed = wl.allowed_devices.iter().any(|d| d.device_id == dev_id);
        if !allowed {
            // Rate-limit unknown device probes in their own bucket so they can NEVER
            // lock out a legitimate whitelisted device.
            self.check_unauth_rate_limit()?;
            self.record_unauth_failure();
            return Err(SecurityError::Unauthorized);
        }

        self.check_device_rate_limit(dev_id)?;

        let mut nonce = [0u8; 32];
        OsRng.fill_bytes(&mut nonce);
        let nonce_b64 = BASE64_STD.encode(nonce);
        let challenge_id = Uuid::new_v4().to_string();
        let now = Utc::now().timestamp();
        let expires_at = now + CHALLENGE_TTL_SECS;

        let mut guard = self.challenges.lock().unwrap_or_else(|e| e.into_inner());
        guard.retain(|_, c| c.expires_at > now);
        let pending_for_dev = guard.values().filter(|c| c.device_id == dev_id).count();
        if pending_for_dev >= MAX_PENDING_CHALLENGES_PER_DEVICE {
            if let Some(oldest_key) = guard
                .iter()
                .filter(|(_, c)| c.device_id == dev_id)
                .min_by_key(|(_, c)| c.expires_at)
                .map(|(k, _)| k.clone())
            {
                guard.remove(&oldest_key);
            }
        }
        guard.insert(
            challenge_id.clone(),
            PendingChallenge {
                device_id: dev_id.to_string(),
                nonce_b64: nonce_b64.clone(),
                expires_at,
            },
        );

        Ok(ChallengeIssue {
            challenge_id,
            nonce_b64,
            expires_at,
        })
    }

    pub fn verify_challenge(
        &self,
        device_id: &str,
        challenge_id: &str,
        timestamp: i64,
        signature_b64: &str,
    ) -> Result<IssuedToken, SecurityError> {
        let dev_id = device_id.trim();
        let wl = self.load_whitelist()?;
        let device = match wl.allowed_devices.iter().find(|d| d.device_id == dev_id) {
            Some(d) => d.clone(),
            None => {
                self.check_unauth_rate_limit()?;
                self.record_unauth_failure();
                return Err(SecurityError::Unauthorized);
            }
        };

        self.check_device_rate_limit(dev_id)?;

        let challenge = {
            let mut guard = self.challenges.lock().unwrap_or_else(|e| e.into_inner());
            // Always remove immediately so challenges are strictly single-use
            guard.remove(challenge_id.trim())
        }
        .ok_or_else(|| {
            self.record_device_failure(dev_id);
            SecurityError::Unauthorized
        })?;

        let now = Utc::now().timestamp();
        if now > challenge.expires_at
            || challenge.device_id != dev_id
            || (now - timestamp).abs() > TIMESTAMP_SKEW_SECS
        {
            self.record_device_failure(dev_id);
            return Err(SecurityError::Unauthorized);
        }

        let (vk, _der) = parse_spki_public_key(&device.public_key_spki_b64).map_err(|_| {
            self.record_device_failure(dev_id);
            SecurityError::Unauthorized
        })?;

        let payload = format!("auth|{}|{}|{}", challenge.nonce_b64, device.device_id, timestamp);
        verify_ecdsa_der(&vk, payload.as_bytes(), signature_b64).map_err(|_| {
            self.record_device_failure(dev_id);
            SecurityError::Unauthorized
        })?;

        self.mint_token(&device.device_id, &device.fingerprint_sha256, now)
    }

    pub fn verify_bearer_token(&self, token: &str) -> Result<AuthenticatedDevice, SecurityError> {
        let mut parts = token.trim().splitn(2, '.');
        let payload_b64 = parts.next().ok_or(SecurityError::Unauthorized)?;
        let sig_b64 = parts.next().ok_or(SecurityError::Unauthorized)?;

        let payload_bytes = BASE64_URL
            .decode(payload_b64)
            .map_err(|_| SecurityError::Unauthorized)?;
        let sig_bytes = BASE64_URL
            .decode(sig_b64)
            .map_err(|_| SecurityError::Unauthorized)?;

        let secret = self.current_secret().map_err(|_| SecurityError::Unauthorized)?;
        let mut mac =
            HmacSha256::new_from_slice(&secret).map_err(|_| SecurityError::Unauthorized)?;
        mac.update(&payload_bytes);
        let expected_sig = mac.finalize().into_bytes();

        let sig_ok: bool = expected_sig[..].ct_eq(&sig_bytes).into();
        if !sig_ok {
            return Err(SecurityError::Unauthorized);
        }

        let payload = String::from_utf8(payload_bytes).map_err(|_| SecurityError::Unauthorized)?;
        let fields: Vec<&str> = payload.split('|').collect();
        if fields.len() != 4 {
            return Err(SecurityError::Unauthorized);
        }

        let device_id = fields[0];
        let fingerprint = fields[1];
        let exp: i64 = fields[2].parse().map_err(|_| SecurityError::Unauthorized)?;

        let now = Utc::now().timestamp();
        if now > exp {
            return Err(SecurityError::Unauthorized);
        }

        let wl = self.load_whitelist()?;
        let still_allowed = wl
            .allowed_devices
            .iter()
            .any(|d| d.device_id == device_id && d.fingerprint_sha256 == fingerprint);
        if !still_allowed {
            return Err(SecurityError::Unauthorized);
        }

        Ok(AuthenticatedDevice {
            device_id: device_id.to_string(),
            fingerprint_sha256: fingerprint.to_string(),
            expires_at: exp,
        })
    }

    fn mint_token(
        &self,
        device_id: &str,
        fingerprint: &str,
        now: i64,
    ) -> Result<IssuedToken, SecurityError> {
        let expires_at = now + TOKEN_TTL_SECS;
        let jti = Uuid::new_v4().simple().to_string();
        let payload = format!("{}|{}|{}|{}", device_id, fingerprint, expires_at, jti);
        let payload_b64 = BASE64_URL.encode(payload.as_bytes());

        let secret = self.current_secret()?;
        let mut mac =
            HmacSha256::new_from_slice(&secret).map_err(|_| SecurityError::Unauthorized)?;
        mac.update(payload.as_bytes());
        let sig = mac.finalize().into_bytes();
        let sig_b64 = BASE64_URL.encode(sig);

        Ok(IssuedToken {
            access_token: format!("{}.{}", payload_b64, sig_b64),
            expires_at,
            device_id: device_id.to_string(),
        })
    }

    fn check_unauth_rate_limit(&self) -> Result<(), SecurityError> {
        let now = Utc::now().timestamp();
        let mut guard = self.unauth_failures.lock().unwrap_or_else(|e| e.into_inner());
        guard.retain(|t| now - *t < RATE_LIMIT_WINDOW_SECS);
        if guard.len() >= RATE_LIMIT_MAX_FAILURES {
            return Err(SecurityError::RateLimited);
        }
        Ok(())
    }

    fn record_unauth_failure(&self) {
        let now = Utc::now().timestamp();
        let mut guard = self.unauth_failures.lock().unwrap_or_else(|e| e.into_inner());
        guard.retain(|t| now - *t < RATE_LIMIT_WINDOW_SECS);
        guard.push(now);
    }

    fn check_device_rate_limit(&self, device_id: &str) -> Result<(), SecurityError> {
        let now = Utc::now().timestamp();
        let mut map = self.device_failures.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(list) = map.get_mut(device_id) {
            list.retain(|t| now - *t < RATE_LIMIT_WINDOW_SECS);
            if list.len() >= RATE_LIMIT_MAX_FAILURES {
                return Err(SecurityError::RateLimited);
            }
        }
        Ok(())
    }

    fn record_device_failure(&self, device_id: &str) {
        let now = Utc::now().timestamp();
        let mut map = self.device_failures.lock().unwrap_or_else(|e| e.into_inner());
        let list = map.entry(device_id.to_string()).or_default();
        list.retain(|t| now - *t < RATE_LIMIT_WINDOW_SECS);
        list.push(now);
    }
}

pub fn parse_spki_public_key(spki_b64: &str) -> Result<(VerifyingKey, Vec<u8>), SecurityError> {
    let cleaned = spki_b64
        .trim()
        .replace('\n', "")
        .replace('\r', "");
    let der = BASE64_STD
        .decode(cleaned)
        .map_err(|e| SecurityError::InvalidRequest(format!("invalid base64 public key: {e}")))?;
    let vk = VerifyingKey::from_public_key_der(&der)
        .map_err(|e| SecurityError::InvalidRequest(format!("invalid EC P-256 SPKI key: {e}")))?;
    Ok((vk, der))
}

fn verify_ecdsa_der(
    vk: &VerifyingKey,
    payload: &[u8],
    signature_b64: &str,
) -> Result<(), SecurityError> {
    let cleaned = signature_b64
        .trim()
        .replace('\n', "")
        .replace('\r', "");
    let sig_bytes = BASE64_STD
        .decode(cleaned)
        .map_err(|_| SecurityError::Unauthorized)?;
    let sig = DerSignature::from_bytes(&sig_bytes).map_err(|_| SecurityError::Unauthorized)?;
    vk.verify(payload, &sig)
        .map_err(|_| SecurityError::Unauthorized)
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex::encode(hasher.finalize())
}

fn generate_pairing_code() -> String {
    const ALPHABET: &[u8] = b"ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    let mut buf = [0u8; 16];
    OsRng.fill_bytes(&mut buf);
    let chars: Vec<char> = buf
        .iter()
        .map(|b| ALPHABET[(*b as usize) % ALPHABET.len()] as char)
        .collect();
    format!(
        "{}-{}-{}-{}",
        chars[0..4].iter().collect::<String>(),
        chars[4..8].iter().collect::<String>(),
        chars[8..12].iter().collect::<String>(),
        chars[12..16].iter().collect::<String>(),
    )
}

fn sanitize_device_name(name: &str) -> String {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return "Android Device".to_string();
    }
    trimmed.chars().take(64).collect()
}

fn save_whitelist_file(path: &Path, wl: &WhitelistConfig) -> Result<(), SecurityError> {
    let raw = toml::to_string_pretty(wl).map_err(|e| SecurityError::Serialization(e.to_string()))?;
    write_file_secure(path, raw.as_bytes())
}

fn load_or_create_secret(path: &Path) -> Result<[u8; 32], SecurityError> {
    if path.exists() {
        let bytes = fs::read(path)?;
        if bytes.len() == 32 {
            let mut arr = [0u8; 32];
            arr.copy_from_slice(&bytes);
            return Ok(arr);
        }
    }
    let mut secret = [0u8; 32];
    OsRng.fill_bytes(&mut secret);
    write_file_secure(path, &secret)?;
    Ok(secret)
}

fn ensure_dir_secure(dir: &Path) -> Result<(), SecurityError> {
    fs::create_dir_all(dir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(dir, fs::Permissions::from_mode(0o700));
    }
    Ok(())
}

fn write_file_secure(path: &Path, contents: &[u8]) -> Result<(), SecurityError> {
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, contents)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = fs::set_permissions(&tmp, fs::Permissions::from_mode(0o600));
    }
    fs::rename(&tmp, path)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use p256::ecdsa::signature::Signer;
    use p256::ecdsa::SigningKey;
    use p256::pkcs8::EncodePublicKey;

    fn temp_dir(label: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!("copilot-sec-test-{}-{}", label, Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn make_keypair() -> (SigningKey, String, String, String) {
        let sk = SigningKey::random(&mut OsRng);
        let vk = VerifyingKey::from(&sk);
        let spki_der = vk.to_public_key_der().unwrap();
        let spki_b64 = BASE64_STD.encode(spki_der.as_bytes());
        let fp = sha256_hex(spki_der.as_bytes());
        let device_id = fp[..24].to_string();
        (sk, spki_b64, fp, device_id)
    }

    fn sign_payload(sk: &SigningKey, payload: &str) -> String {
        let sig: DerSignature = sk.sign(payload.as_bytes());
        BASE64_STD.encode(sig.as_bytes())
    }

    #[test]
    fn full_pair_challenge_verify_and_token_roundtrip() {
        let dir = temp_dir("roundtrip");
        let mgr = SecurityManager::open(&dir).unwrap();
        let (sk, spki_b64, fp, device_id) = make_keypair();

        // Unknown device rejected before challenge is issued
        assert!(mgr.issue_challenge(&device_id).is_err());

        // Pair with valid code and signature
        let pairing = mgr.create_pairing_code(180).unwrap();
        let ts = Utc::now().timestamp();
        let pair_sig = sign_payload(&sk, &format!("pair|{}|{}|{}", pairing.code, device_id, ts));
        let dev = mgr
            .pair_device(&pairing.code, &device_id, "Pixel Test", &spki_b64, ts, &pair_sig)
            .unwrap();
        assert_eq!(dev.fingerprint_sha256, fp);

        // Single-use pairing code cannot be reused
        let (_sk2, spki2, _fp2, id2) = make_keypair();
        let sig2 = sign_payload(&_sk2, &format!("pair|{}|{}|{}", pairing.code, id2, ts));
        assert!(mgr
            .pair_device(&pairing.code, &id2, "Attacker", &spki2, ts, &sig2)
            .is_err());

        // Second device blocked even with a brand new pairing code because max_devices=1
        let pairing2 = mgr.create_pairing_code(180).unwrap();
        let sig2b = sign_payload(&_sk2, &format!("pair|{}|{}|{}", pairing2.code, id2, ts));
        assert!(mgr
            .pair_device(&pairing2.code, &id2, "Attacker", &spki2, ts, &sig2b)
            .is_err());

        // Legitimate challenge + verify
        let ch = mgr.issue_challenge(&device_id).unwrap();
        let auth_sig = sign_payload(&sk, &format!("auth|{}|{}|{}", ch.nonce_b64, device_id, ts));
        let token = mgr
            .verify_challenge(&device_id, &ch.challenge_id, ts, &auth_sig)
            .unwrap();

        // Nonce replay must fail
        assert!(mgr
            .verify_challenge(&device_id, &ch.challenge_id, ts, &auth_sig)
            .is_err());

        // Token verifies cleanly
        let auth_dev = mgr.verify_bearer_token(&token.access_token).unwrap();
        assert_eq!(auth_dev.device_id, device_id);

        // Revoking device immediately invalidates token
        assert!(mgr.revoke_device(&device_id).unwrap());
        assert!(mgr.verify_bearer_token(&token.access_token).is_err());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn tampered_signature_and_expired_token_rejected() {
        let dir = temp_dir("tamper");
        let mgr = SecurityManager::open(&dir).unwrap();
        let (sk, spki_b64, fp, device_id) = make_keypair();
        mgr.add_device_manual(&device_id, &spki_b64, "Phone").unwrap();

        let ch = mgr.issue_challenge(&device_id).unwrap();
        let ts = Utc::now().timestamp();
        let bad_sig = sign_payload(&sk, &format!("auth|wrong|{}|{}", device_id, ts));
        assert!(mgr
            .verify_challenge(&device_id, &ch.challenge_id, ts, &bad_sig)
            .is_err());

        // Expired token rejected
        let expired = mgr.mint_token(&device_id, &fp, Utc::now().timestamp() - TOKEN_TTL_SECS - 10).unwrap();
        assert!(mgr.verify_bearer_token(&expired.access_token).is_err());

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn unauth_flood_does_not_lock_out_whitelisted_device_and_revoke_all_invalidates_tokens() {
        let dir = temp_dir("partitioned-rl");
        let mgr = SecurityManager::open(&dir).unwrap();
        let (sk, spki_b64, _fp, device_id) = make_keypair();
        mgr.add_device_manual(&device_id, &spki_b64, "Phone").unwrap();

        // Exhaust unauthenticated rate limit with unknown device probes
        for i in 0..20 {
            let _ = mgr.issue_challenge(&format!("unknown-{i}"));
        }
        // Unknown device is now rate-limited
        assert!(matches!(
            mgr.issue_challenge("unknown-extra"),
            Err(SecurityError::RateLimited)
        ));

        // Legitimate whitelisted device MUST still authenticate cleanly
        let ch = mgr.issue_challenge(&device_id).unwrap();
        let ts = Utc::now().timestamp();
        let sig = sign_payload(&sk, &format!("auth|{}|{}|{}", ch.nonce_b64, device_id, ts));
        let tok = mgr.verify_challenge(&device_id, &ch.challenge_id, ts, &sig).unwrap();
        assert!(mgr.verify_bearer_token(&tok.access_token).is_ok());

        // Rotating secret revokes all existing tokens immediately
        mgr.revoke_all_sessions().unwrap();
        assert!(mgr.verify_bearer_token(&tok.access_token).is_err());

        // max_devices configurable
        assert_eq!(mgr.set_max_devices(3).unwrap(), 3);
        assert_eq!(mgr.load_whitelist().unwrap().max_devices, 3);

        let _ = fs::remove_dir_all(&dir);
    }
}
