# Leusis

An embedded **MCP (Model Context Protocol)** server for **Android** (11+ / API 30) that lets any HTTP-capable AI agent — **Codex**, **Claude Code**, **Cursor**, **Antigravity**, or custom scripts — inspect and control your phone directly over Wi-Fi or Tailscale.

No root, no USB cable, no ADB required at runtime, and no vendor lock-in.

> **Version:** `0.3.0`  
> **Protocol:** Streamable HTTP JSON-RPC 2.0 (`POST /mcp`, `DELETE /mcp`, negotiates `2025-03-26` or `2024-11-05`).

---

## Features

- **Fast UI tree inspection first** (`get_ui_tree`) — ~50 ms, low-token pruned accessibility hierarchy with stable `node_id`s.
- **Vision fallback** (`take_screenshot`) — WebP base64 screenshot for canvases, images, or games when the UI tree isn't enough (automatically hides the floating orb during capture).
- **Full touch & app control** — `tap` (by `node_id` or coordinates), `type_text`, `swipe`, `press_key`, `launch_app`, `list_apps`, `set_volume`.
- **Contacts lookup** — accent-insensitive `search_contacts` (works with Greek and accented Latin names).
- **Human-in-the-loop safety** — `request_confirmation` displays an Approve/Deny overlay card, plus a floating orb with emergency pause (`PAUSED_BY_USER`).
- **Voice feedback & optional Voice Webhook** — on-device TTS via `speak`, and an optional tap-the-orb speech-to-webhook flow for hands-free agent control.
- **Direct Agent Calling (BYO SIP / Linphone)** — optional per-profile `Call URI` (`sip:` / `sips:` / `tel:`) with a one-tap Call button on Home and in Profiles. Zero vendor lock-in: works free with Linphone over Tailscale or any phone number.
- **Tailscale-ready** — automatically lists LAN Wi-Fi and Tailscale (`100.64.0.0/10` on `tun*`) endpoints in the app, with an optional **Tailscale only** bind toggle.
- **Agent Profiles & Plug-and-Play Setup** — switch between `Antigravity`, `Codex`, `Claude Code`, `Cursor`, or custom HTTP/webhook profiles with per-profile Voice Webhook settings and **1-line auto-merge setup commands** (`Win` / `Mac/Linux`) plus **Share**.
- **Power controls** — separate **Keep awake** (CPU + low-latency Wi-Fi lock) and **Keep screen on** (`FLAG_KEEP_SCREEN_ON`) toggles, plus auto-start on launch (remembers your Start/Stop choice).
- **On-device Procedural Memory (Playbooks)** — agents learn app navigation recipes & device quirks (`save_memory`, `search_memory`, `rate_memory`), shared across all connected MCP clients, with zero-cost `[Memory: ...]` hints inside `get_ui_tree` and JSON export/import in the app.
- **In-App Live Calls (BYOK Gemini Live)** — full-duplex voice calls straight inside Leusis (zero Linphone needed) using a single shared Gemini API key (`aistudio.google.com`). Features hardware Echo Cancellation, instant barge-in, rolling captions, Mute/Speaker/Type controls, incoming rings (`ring_user`), a **Voice Task Queue** for delegating PC questions/tasks to Antigravity, Codex, Claude Code, Cursor, or custom HTTP webhooks, and persistent **Session Logging** (`Sessions | Tasks | Logs`).

---

## Architecture

```text
MCP Client (Codex / Claude Code / Cursor / etc.)
        │  HTTP POST http://<phone-ip>:8080/mcp
        │  Authorization: Bearer <token>
        ▼
LeusisForegroundService  ──►  McpServer (Ktor CIO, port 8080)
                                  │
                                  ▼
                     LeusisAccessibilityService
                       ├── UI tree & gestures (Accessibility API)
                       ├── Screenshots (API 30 takeScreenshot)
                       ├── Floating orb & confirmation overlay
                       └── Voice manager (optional webhook + TTS)
```

### Main Components

| Component | Path | Responsibility |
| --- | --- | --- |
| `McpServer` | `app/src/main/java/dev/leusis/app/mcp/McpServer.kt` | Ktor CIO HTTP server (`GET /health`, `POST /mcp`), Bearer auth, JSON-RPC dispatch, 21 MCP tools |
| `LeusisAccessibilityService` | `app/src/main/java/dev/leusis/app/accessibility/LeusisAccessibilityService.kt` | Pruned UI tree, gestures, screenshots, app listing/launching, volume control |
| `LeusisForegroundService` | `app/src/main/java/dev/leusis/app/service/LeusisForegroundService.kt` | Keeps the embedded MCP server alive in the background (`specialUse`) |
| `LeusisOverlayManager` | `app/src/main/java/dev/leusis/app/overlay/LeusisOverlayManager.kt` | Floating status orb, transcript pill, and Approve/Deny confirmation card |
| `LeusisVoiceManager` | `app/src/main/java/dev/leusis/app/voice/LeusisVoiceManager.kt` | Optional STT → webhook flow, SSE event listener, and Android TTS playback |
| `LeusisState` | `app/src/main/java/dev/leusis/app/core/LeusisState.kt` | Shared state, token persistence, IP discovery, pause/confirmation state, logs |

---

## Requirements

- **Android 11+** (`minSdk = 30`, `targetSdk = 35`) — required for `AccessibilityService.takeScreenshot()`.
- **Same LAN Wi-Fi** or **Tailscale** between your computer/server and the phone.
- **MCP client** that supports HTTP (`POST /mcp`) with an `Authorization: Bearer <token>` header.

---

## Setup (Phone)

1. **Install the APK**
   - Download the latest APK directly from [GitHub Releases](https://github.com/PerseusArkouda/leusis/releases/latest) (no login required), or build locally with Gradle (`gradle assembleDebug` — see [Building](#building)).
2. **Open Leusis and grant permissions**
   - **Accessibility Service:** Tap **A11y** and enable **Leusis** in Android Accessibility Settings. *(If sideloaded on Android 13+, open App Info → ⋮ → "Allow restricted settings" first.)*
   - **Microphone** *(optional)*: Tap **Mic** if you plan to use the floating orb voice webhook.
   - **Contacts** *(optional)*: Enable in Android Settings → Apps → Leusis → Permissions for `search_contacts`.
3. **Start the server**
   - Tap **Start**. Leusis displays your endpoint(s), prioritizing Tailscale if active:
     ```text
     Tailscale: http://100.x.x.x:8080/mcp
     Wi-Fi:     http://192.168.x.x:8080/mcp
     ```
   - Tap **Copy** to copy both the URL and the generated Bearer token.
   - Tap **New Token** anytime to rotate the Bearer token.

---

### Plug-and-Play Setup (Agent Profiles)

In Leusis, scroll to **Agent Profiles**, tap the chip for your harness (**Antigravity**, **Codex**, **Claude Code**, **Cursor**, or a custom profile), pick **Win** or **Mac/Linux**, then tap:
- **Copy 1-Line Setup** — copies a safe one-liner that merges `leusis` into your client's config file without overwriting existing MCP servers (or tap the **Share** icon to send it straight to your computer).
- **Raw** — copies the plain JSON/TOML snippet if you prefer manual editing.

Or configure manually by replacing `<PHONE_IP>` with your phone's Tailscale or Wi-Fi IP and `<TOKEN>` with the Bearer token copied from the app.

### Verify with `curl`

```bash
# Health check (no auth required)
curl http://<PHONE_IP>:8080/health
# {"status":"ok","service":"leusis","version":"0.3.0"}

# List available tools
curl -X POST http://<PHONE_IP>:8080/mcp \
  -H "Authorization: Bearer <TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

### Generic HTTP MCP Config

```json
{
  "mcpServers": {
    "leusis": {
      "url": "http://<PHONE_IP>:8080/mcp",
      "headers": {
        "Authorization": "Bearer <TOKEN>"
      }
    }
  }
}
```

### Codex CLI (`~/.codex/config.toml`)

```toml
[mcp_servers.leusis]
url = "http://<PHONE_IP>:8080/mcp"
http_headers = { Authorization = "Bearer <TOKEN>" }
```

### Claude Code

```bash
claude mcp add --transport http leusis http://<PHONE_IP>:8080/mcp \
  --header "Authorization: Bearer <TOKEN>"
```

> **Note:** `POST /mcp` is stateless HTTP JSON-RPC (`initialize`, `tools/list`, `tools/call`, and `202 Accepted` for `notifications/*`). There is currently no SSE (`GET /mcp`) stream.

---

## Available MCP Tools

| Tool | Parameters | Description |
| --- | --- | --- |
| `get_ui_tree` | `include_bounds?: boolean` | Fast (~50 ms) pruned accessibility tree with `node_id`s. Always call this first before taking a screenshot. |
| `take_screenshot` | `quality?: int` (55), `scale?: number` (0.45) | Vision fallback returning a WebP base64 image. Fails on `FLAG_SECURE` screens (e.g., banking apps). |
| `tap` | `node_id?: int`, `x?: number`, `y?: number` | Tap an element by `node_id` (preferred) or screen coordinates. |
| `type_text` | `text: string`, `node_id?: int` | Type text into a specific `node_id` or the currently focused input. |
| `swipe` | `start_x`, `start_y`, `end_x`, `end_y`, `duration_ms?` | Perform a swipe/scroll gesture. |
| `press_key` | `action: string` | `back`, `home`, `recents`, `notifications`, `enter`, `search`, `volume_up`, `volume_down`, `volume_mute`. |
| `launch_app` | `package_name: string` | Launch an installed app directly by package name. |
| `list_apps` | `query?: string` | List launchable apps (`Label -> package.name`), optionally filtered by substring. |
| `request_confirmation` | `title: string`, `details?: string` | Show an Approve/Deny overlay card on the phone (60 s timeout). Returns `APPROVED` or `DENIED`. |
| `speak` | `text: string` | Speak short feedback aloud via Android Text-To-Speech. |
| `search_contacts` | `query: string`, `limit?: int` (10, max 30) | Accent-insensitive contact search returning names and phone numbers. Requires `READ_CONTACTS`. |
| `set_volume` | `action?`, `stream?`, `percent?`, `steps?` | Actions: `get`, `up`, `down`, `set` (`0–100`), `mute`, `unmute`. Streams: `media` (default), `ring`, `alarm`, `call`, `notification`. |
| `search_memory` | `query?`, `package_name?`, `limit?` (5) | Accent-insensitive search over learned device playbooks & quirks (also hinted automatically in `get_ui_tree`). |
| `save_memory` | `title`, `steps[]`, `package_name?`, `tags[]?`, `quirks?`, `id?` | Save or update a reusable semantic playbook (never store secrets/OTPs/private messages). |
| `rate_memory` | `id`, `outcome` (`success`/`failure`), `note?` | Reinforce working playbooks or flag/annotate ones that broke after an app update. |
| `get_voice_tasks` | `status?`, `profile?`, `limit?` | List delegated voice tasks/questions from the Voice Task Queue. |
| `wait_for_voice_task` | `timeout_sec?` (5–55), `profile?` | Long-poll for the next pending task (answers live inside the same call!). |
| `complete_voice_task` | `id`, `reply`, `failed?`, `ring_back?` | Complete a delegated task and optionally ring the user back with your answer. |
| `ring_user` | `message`, `caller_name?` | Ring the user inside Leusis (incoming Gemini Live call) to deliver updates or follow up. |
| `list_sessions` | `limit?`, `query?` | Accent-insensitive search across recorded call & Orb voice sessions. |
| `get_session` | `id` | Fetch full transcript and linked task IDs of a recorded session. |

---

## Optional: Voice Webhook

The floating orb lets you tap to speak a command directly to any backend (e.g., n8n, a custom agent server, or a local assistant). It is **completely optional** — MCP control works without configuring it.

In the app under **Voice Webhook (Tap Orb to Speak)**:
- **Webhook URL:** e.g. `http://<host>:<port>/webhook` (Leusis also derives `/events?session_id=leusis_voice` and `/cancel` by replacing a trailing `/webhook`).
- **Authorization Header** *(optional)*: sent on webhook requests.
- **TTS / Subtitles toggles:** control spoken replies and the on-screen transcript pill.

---

## Optional: In-App Live Calls (BYOK Gemini Live) & Voice Tasks

1. In **Settings → Gemini Live Voice (BYOK)**, enter one shared Gemini API key (free tier available at Google AI Studio) and pick a preset voice (`Fola`, `Aoede`, `Puck`, `Kore`, `Charon`, `Fenrir`) and language (`auto`, `el-GR`, `en-US`, etc.). Live calls use **`gemini-live-1`** for real-time full-duplex audio.
2. Start a call:
   - Tap the central **Call** button on **Home** (or say `"Call <profile>"` / `"Call agent"` to start an outgoing call).
   - Tap the Floating Orb and say **`"Call me"` / `"Κάλεσέ με"`** to trigger an incoming ring with **Answer / Decline**.
3. Inside the call (or straight from the Floating Orb):
   - Phone actions run locally (`get_ui_tree`, `tap`, `type_text`, `launch_app`, `search_contacts`, `set_volume`, memory).
   - **Orb → Voice Task Queue:** On MCP-only profiles without a Voice Webhook, speaking to the Orb queues your request automatically and reads the PC watcher's reply aloud via TTS + subtitle pill (within 45s; slower tasks ring you back).
   - **Scheduled Callbacks & Tasks:** Runs locally on the phone with **0 tokens** while waiting — say `"Call me in 1 minute"` / `"Πάρε με τηλέφωνο σε 1 λεπτό"` to the Orb, or let agents call `schedule_task`, `list_scheduled_tasks`, and `cancel_scheduled_task` (`Logs → Tasks`).
   - PC/server questions and tasks invoke `dispatch_task`: forwarded straight to your profile's Voice Webhook if configured, or queued in Leusis's **Voice Task Queue** for Antigravity / Codex / Claude Code / Cursor.
4. Connect a PC harness (0 LLM tokens while idle):
   - Run `.\tools\leusis_watcher.ps1 -Harness auto -AutoApprove -Cwd <project>` (Windows) or `python3 tools/leusis_watcher.py --harness auto --auto-approve --cwd <project>` (Mac/Linux/Windows).
   - Both scripts auto-discover your URL/token from `~/.gemini/config/mcp_config.json`, `~/.codex/config.toml`, or `~/.cursor/mcp.json`, silently long-poll `wait_for_voice_task` (keeping the Orb `IDLE`), answer live in <20s, or ring you back!
5. Every call and Orb interaction is saved locally under **Logs → Sessions** (searchable, JSON exportable, and readable by agents via `list_sessions` / `get_session`).

<details>
<summary><strong>Choosing a specific model (<code>-Model</code> / <code>--model</code>) &amp; multi-harness routing (<code>auto</code>)</strong></summary>

- **`auto` mode (recommended):** listens to all profiles from one watcher and wakes the matching installed CLI (`agy`, `codex`, `claude`, `agent` / `cursor-agent` for Cursor) based on the active profile selected on your phone.
- **Single harness:** pass `-Harness antigravity` / `codex` / `claude` (or `--harness ...`) to bind one watcher to one profile.
- **Model override:** without `-Model`, your CLI uses its default model. Pass `-Model <id>` (PowerShell) or `--model <id>` (Python) to pick a faster/cheaper or stronger model — e.g. from `agy models`:

```powershell
# Windows (PowerShell)
.\tools\leusis_watcher.ps1 -Harness auto -AutoApprove -Model gemini-4-carbon-low -Cwd C:\path\to\project
```

```bash
# macOS / Linux (Python)
python3 tools/leusis_watcher.py --harness auto --auto-approve --model gemini-4-carbon-low --cwd /path/to/project
```

</details>

<details>
<summary><strong>Auto-start the 0-Token PC Watcher on Boot (Windows / macOS / Linux)</strong></summary>

**Windows (Task Scheduler — runs hidden at login):**
```powershell
schtasks /Create /TN "LeusisWatcher" /SC ONLOGON /RL LIMITED /TR "powershell -WindowStyle Hidden -ExecutionPolicy Bypass -File C:\path\to\leusis_watcher.ps1 -Harness auto -AutoApprove -Cwd C:\path\to\project"
```
*(Or place a shortcut with `-WindowStyle Hidden` inside `shell:startup`.)*

**macOS (`~/Library/LaunchAgents/dev.leusis.watcher.plist`):**
```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>dev.leusis.watcher</string>
  <key>ProgramArguments</key>
  <array>
    <string>/usr/bin/python3</string>
    <string>/path/to/leusis_watcher.py</string>
    <string>--harness</string><string>auto</string>
    <string>--auto-approve</string>
    <string>--cwd</string><string>/path/to/project</string>
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
</dict>
</plist>
```
```bash
launchctl load ~/Library/LaunchAgents/dev.leusis.watcher.plist
```

**Linux (`~/.config/systemd/user/leusis-watcher.service`):**
```ini
[Unit]
Description=Leusis 0-Token Voice Watcher
After=network-online.target

[Service]
ExecStart=/usr/bin/python3 /path/to/leusis_watcher.py --harness auto --auto-approve --cwd /path/to/project
Restart=always
RestartSec=5

[Install]
WantedBy=default.target
```
```bash
systemctl --user enable --now leusis-watcher
```

</details>

<details>
<summary><strong>Alternative manual MCP modes (without the watcher script)</strong></summary>

- **Periodic:** schedule checking `get_voice_tasks` and calling `complete_voice_task(..., ring_back=true)` when done.
- **Real-time (in chat):** run a loop calling `wait_for_voice_task` so project questions are answered live inside the same call.

</details>

## Optional: External SIP / Linphone

Each Agent Profile supports an optional **Call URI** (`sip:`, `sips:`, or phone number `tel:`) with zero vendor lock-in:

- **One-tap & voice trigger:** Once a profile has a `Call URI`, a prominent central **Call** button appears on **Home**, and tapping the Floating Orb and saying `"Call me"` / `"Κάλεσέ με"` (or `"Call <profile>"`) dials immediately — even without a Voice Webhook configured.
- **Free encrypted calls (Linphone over Tailscale):**
  1. Install **Linphone** from Google Play and keep **Tailscale** active.
  2. Open Linphone → **Use SIP Account** (no Linphone cloud account needed).
  3. Enter your SIP server's **Username**, **Password**, **Domain** (Tailscale `100.x.x.x` IP), and **Transport: UDP** → **Login**.
  4. In Leusis → **Profiles** → verify **Linphone Ready ✓** → set **Call URI** (e.g. `sip:100@100.x.x.x`) → **Save**.
- **Phone / BYO SIP trunk:** Set a number like `+302101234567` (or `tel:+30...`) to launch your default dialer (no `CALL_PHONE` permission required).

---

## Security Notes

- **Bearer Authentication:** Every `POST /mcp` request requires `Authorization: Bearer <token>`. The token is randomly generated with `SecureRandom` and stored locally (backups disabled via `android:allowBackup="false"`).
- **Cleartext HTTP:** Traffic is plain `http://` (`usesCleartextTraffic="true"`). **Do not expose port 8080 to the public internet.** Use it only on a trusted LAN or inside a private encrypted mesh such as **Tailscale**.
- **User Control:** Toggling **Emergency Pause** immediately blocks UI reads and actions (`ERROR: PAUSED_BY_USER`) and auto-denies pending confirmations.
- **Safety Guardrails (ON by default, optional YOLO Mode):** Blocks inspecting, interacting with, screenshotting, and launching banking, fintech, wallet, crypto, 2FA, and password-manager apps (`BLOCKED_PROTECTED_APP`), redacts `isPassword` nodes (`[REDACTED_PASSWORD]`) in UI trees, and requires Approve/Deny overlay confirmation before tapping **Send, Pay, Call, Dial, Delete, Purchase, Transfer, or Checkout** buttons (Greek & English). Power users can override all three in **Settings → Safety & Guardrails → YOLO Mode** (displays a red `YOLO` badge in the header while active).
- **Sensitive Actions:** Agents should also call `request_confirmation` before any other irreversible actions.

---

## Building

Requires JDK 17 and Android SDK (API 35).

```bash
gradle assembleDebug
```

CI builds via [`.github/workflows/build.yml`](.github/workflows/build.yml) and signs the debug APK with a persistent keystore stored in the `DEBUG_KEYSTORE_B64` repository secret so updates install cleanly over previous builds without losing Accessibility permissions.

---

## License

[MIT](LICENSE)

