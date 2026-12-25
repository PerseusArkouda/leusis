# Leusis

An embedded **MCP (Model Context Protocol)** server for **Android** (11+ / API 30) that lets any HTTP-capable AI agent — **Codex**, **Claude Code**, **Cursor**, **Antigravity**, or custom scripts — inspect and control your phone directly over Wi-Fi or Tailscale.

No root, no USB cable, no ADB required at runtime, and no vendor lock-in.

> **Version:** `0.3.0`  
> **Protocol:** Stateless HTTP JSON-RPC 2.0 (`POST /mcp`, MCP protocol version `2024-11-05`).

---

## Features

- **Fast UI tree inspection first** (`get_ui_tree`) — ~50 ms, low-token pruned accessibility hierarchy with stable `node_id`s.
- **Vision fallback** (`take_screenshot`) — WebP base64 screenshot for canvases, images, or games when the UI tree isn't enough (automatically hides the floating orb during capture).
- **Full touch & app control** — `tap` (by `node_id` or coordinates), `type_text`, `swipe`, `press_key`, `launch_app`, `list_apps`, `set_volume`.
- **Contacts lookup** — accent-insensitive `search_contacts` (works with Greek and accented Latin names).
- **Human-in-the-loop safety** — `request_confirmation` displays an Approve/Deny overlay card, plus a floating orb with emergency pause (`PAUSED_BY_USER`).
- **Voice feedback & optional Voice Webhook** — on-device TTS via `speak`, and an optional tap-the-orb speech-to-webhook flow for hands-free agent control.
- **Tailscale-ready** — automatically lists LAN Wi-Fi and Tailscale (`100.x.x.x`) endpoints in the app, prioritizing Tailscale.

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
| `McpServer` | `app/src/main/java/dev/leusis/app/mcp/McpServer.kt` | Ktor CIO HTTP server (`GET /health`, `POST /mcp`), Bearer auth, JSON-RPC dispatch, 12 MCP tools |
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

## Connecting MCP Clients

Replace `<PHONE_IP>` with your phone's Tailscale or Wi-Fi IP, and `<TOKEN>` with the Bearer token copied from the app.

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

---

## Optional: Voice Webhook

The floating orb lets you tap to speak a command directly to any backend (e.g., n8n, a custom agent server, or a local assistant). It is **completely optional** — MCP control works without configuring it.

In the app under **Voice Webhook (Tap Orb to Speak)**:
- **Webhook URL:** e.g. `http://<host>:<port>/webhook` (Leusis also derives `/events?session_id=leusis_voice` and `/cancel` by replacing a trailing `/webhook`).
- **Authorization Header** *(optional)*: sent on webhook requests.
- **TTS / Subtitles toggles:** control spoken replies and the on-screen transcript pill.

---

## Security Notes

- **Bearer Authentication:** Every `POST /mcp` request requires `Authorization: Bearer <token>`. The token is randomly generated with `SecureRandom` and stored locally (backups disabled via `android:allowBackup="false"`).
- **Cleartext HTTP:** Traffic is plain `http://` (`usesCleartextTraffic="true"`). **Do not expose port 8080 to the public internet.** Use it only on a trusted LAN or inside a private encrypted mesh such as **Tailscale**.
- **User Control:** Toggling **Emergency Pause** immediately blocks UI reads and actions (`ERROR: PAUSED_BY_USER`) and auto-denies pending confirmations.
- **Sensitive Actions:** Agents should call `request_confirmation` before irreversible actions (sending messages, payments, deletions, purchases, transfers).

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

