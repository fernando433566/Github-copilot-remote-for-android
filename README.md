# Github Copilot Remote for Android

Native **Android** client (Kotlin + Jetpack Compose) and hardened **Rust** gateway (`copilot-gateway`) to remotely manage and chat with your local **GitHub Copilot CLI** (`copilot --acp`) installation, featuring **live mid-session GitHub account switching** and **hardware-backed single-device authentication**.

---

## Key Features

- **Multi-account switching inside the same session**: switch between GitHub accounts signed into `~/.copilot/config.json` directly from the chat UI without losing conversation history or session state.
- **Native ACP protocol (`copilot --acp`)**: real-time streaming responses, collapsible reasoning & tool-call cards, `/` slash-command autocomplete, image attachments, live prompt steering, turn cancellation, permission approvals, and interactive `ask_user` prompts.
- **Hardware-backed fail-closed security**:
  - Non-exportable **ECDSA P-256** keypair stored inside **Android Keystore (StrongBox HSM / TEE)**.
  - Rust gateway binds **strictly to `127.0.0.1:8787`** by default (designed to sit behind Cloudflare Tunnel).
  - Strict device whitelist (defaults to **max 1 device**), single-use expiring pairing codes with race-condition protection (`pair_lock`), and empty `403 Forbidden` responses for unknown devices.
  - Partitioned rate limiting so unauthenticated floods can never lock out an authorized device.
  - Live WebSocket token re-verification: revoking a device or rotating sessions immediately terminates active connections.
- **Configurable Projects Root**: first-run onboarding wizard to choose your default projects directory, plus one-tap creation of new project folders directly inside it.
- **Modular architecture**:
  - `gateway/` — 6-crate Rust Cargo workspace (`copilot-protocol`, `copilot-security`, `copilot-accounts`, `copilot-store`, `copilot-acp`, `copilot-gateway`).
  - `android/` — Multi-module Gradle project (`:app`, `:core:model`, `:core:security`, `:core:network`, `:core:designsystem`, `:feature:pairing`, `:feature:sessions`, `:feature:chat`).

---

## 1. Prerequisites

### Server (Linux x86_64 or ARM64 / Raspberry Pi)
- **GitHub Copilot CLI** (`copilot --version` with `--acp` support), signed in with one or more accounts (`copilot login`).
- **Rust / Cargo** (`rustup` stable toolchain) to compile `copilot-gateway` from source.
- **Cloudflare Tunnel** (`cloudflared`) or another HTTPS reverse tunnel forwarding to `http://127.0.0.1:8787`.

### Android Build Environment
- **Android Studio** (or JDK 17/21/25 + Android SDK 36).

---

## 2. Build & Install the Rust Gateway (`gateway/`) from Source

```bash
git clone https://github.com/fernando433566/Github-copilot-remote-for-android.git
cd Github-copilot-remote-for-android/gateway

# Run security and protocol unit tests
cargo test --workspace

# Build optimized release binary (on Raspberry Pi, use CARGO_BUILD_JOBS=2)
cargo build --release -p copilot-gateway

# Install binary to ~/.local/bin
mkdir -p ~/.local/bin ~/.config/systemd/user
install -m 0755 target/release/copilot-gateway ~/.local/bin/copilot-gateway

# Install and enable systemd user service (binds strictly to 127.0.0.1:8787)
cp deploy/copilot-gateway.service ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now copilot-gateway.service
```

*(Optional on headless servers)* enable linger so the service starts automatically at boot:
```bash
loginctl enable-linger "$USER"
```

### Expose Safely via Cloudflare Tunnel

In **Cloudflare Zero Trust → Networks → Tunnels → Public Hostname**:
- **Hostname**: `copilot.example.com`
- **Service**: `HTTP` → `127.0.0.1:8787`

The gateway never binds to `0.0.0.0` unless explicitly configured with `--bind`. Any HTTP or WebSocket request without a valid token issued to a whitelisted hardware key is rejected with an empty `403 Forbidden`.

---

## 3. Server CLI Commands (`copilot-gateway`)

Once installed in `~/.local/bin/copilot-gateway`, you can manage pairing, devices, sessions, and configuration from the terminal:

| Command | Description |
|---|---|
| `copilot-gateway serve [--bind 127.0.0.1:8787]` | Start the HTTP/WebSocket gateway server. |
| `copilot-gateway pair [--ttl 180]` | Generate a **single-use pairing code** (expires in 180s and is deleted immediately after use). |
| `copilot-gateway status` | Show config directory, projects root, whitelisted devices (`current/max`), and detected Copilot accounts. |
| `copilot-gateway whitelist list` | List all authorized Android devices and their SHA-256 key fingerprints. |
| `copilot-gateway whitelist max-devices <N>` | Set the **maximum number of Android devices** allowed to pair (default: `1`, range `1..50`). |
| `copilot-gateway whitelist add <DEVICE_ID> <SPKI_B64> [NAME]` | Manually whitelist an ECDSA P-256 public key over SSH. |
| `copilot-gateway whitelist revoke <DEVICE_ID>` | Revoke a specific device (invalidates its tokens and disconnects active WebSockets immediately). |
| `copilot-gateway whitelist clear` | **Reset all devices**: clears the entire whitelist, rotates the HMAC signing secret, and terminates all active sessions. |
| `copilot-gateway auth revoke-all` | **Revoke all active sessions** by rotating the HMAC secret without removing whitelisted devices (devices must re-authenticate with their hardware key). |
| `copilot-gateway config projects-root [PATH]` | View or set the default **Projects Root** directory where new project folders are created. |

### `systemd` Service Management
```bash
systemctl --user status copilot-gateway.service
systemctl --user restart copilot-gateway.service
journalctl --user -u copilot-gateway.service -f
```

---

## 4. Build the Android App (`Github Copilot`) from Source

### Option A: Signed Release APK (Recommended)

1. Generate a release keystore **outside the repository** (never commit keystores or passwords):
   ```bash
   keytool -genkeypair -v \
     -keystore ~/copilot-release.jks \
     -alias copilot-release \
     -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Build the **Release APK** (R8 minified, resource-shrunk, `debuggable = false`):
   ```bash
   cd android
   export RELEASE_STORE_FILE="$HOME/copilot-release.jks"
   export RELEASE_STORE_PASSWORD="your-keystore-password"
   export RELEASE_KEY_ALIAS="copilot-release"
   export RELEASE_KEY_PASSWORD="your-key-password"

   ./gradlew :core:model:test :app:assembleRelease
   ```
   Output APK: `android/app/build/outputs/apk/release/app-release.apk`

### Option B: Android Studio
1. Open the `android/` directory in Android Studio.
2. Select the `release` build variant (or `debug` for local development) and run **Build → Generate Signed App Bundle / APK**.

---

## 5. First-Time Mobile Pairing

1. On your server, generate a single-use pairing code:
   ```bash
   copilot-gateway pair
   ```
2. Install and open **Github Copilot** on your Android phone (download the signed Release APK from GitHub Releases or compile it above).
3. Enter your HTTPS Cloudflare Tunnel URL (e.g., `https://copilot.example.com`) and the `XXXX-XXXX-XXXX-XXXX` pairing code.
4. Tap **Link device** — your phone's StrongBox/TEE hardware key is registered as the sole authorized device.
5. On the next screen, select your default **Projects Root** folder and start chatting with Copilot.

---

## License

See [LICENSE](LICENSE).
