# Changelog

All notable changes to **Leusis** are documented in this file.

## [v0.3.2] - 2027-01-01

### 🐛 Bug Fixes & Reliability

- **Per-Profile Call Routing (`AgentCallRouter`):** Profiles configured with a SIP or phone (`tel:`) Call URI now take precedence over the global Gemini Live API key in both the Home CTA button and voice call commands, instead of always routing to Gemini Live.
- **SIP Call Launch & Linphone Fallback (`AgentCallLauncher`):** Added `sips:` and `ACTION_CALL` manifest queries, prioritized `org.linphone` package fallback ahead of generic `ACTION_DIAL`/`ACTION_CALL` so stock dialers do not hijack SIP calls on Android 12+, and added `SecurityException` handling.
- **Cross-Script & Natural Greek Voice Call Matching:** Added Greek-to-Latin phonetic matching for profile names and expanded natural Greek/English call phrases (e.g. «κάνε μια κλήση», «πραγματοποίησε κλήση», «πάρε τη … τηλέφωνο»).
- **Orb Session Reset & Webhook Error Feedback:** Resets the active Orb voice session when switching profiles and surfaces HTTP/JSON webhook error details in the status pill.

## [v0.3.1] - 2026-12-27

### ✨ Highlights & New Features

- **Redesigned Compose UI & 5-Step Setup Wizard:** Multi-tab dashboard, optional Gemini Live Voice onboarding step, collapsible tap-to-copy Quick Guides, and new adaptive Orb launcher icon (with monochrome variant).
- **Multi-Profile Agent Setup:** Built-in profiles for Antigravity, Codex, Claude Code, Cursor, and Custom HTTP with 1-line setup commands, one-time Cursor backfill, and optional external SIP/Linphone Call URI.
- **BYOK Gemini Live In-App Calls (`gemini-live-1`):** Ringback simulation, incoming call rings (Answer/Decline), auto-return to previous app after call ends, Voice Task Queue, Scheduled Tasks & Callbacks (24 MCP tools), Session Logging, and Orb → Voice Task Queue TTS/subtitle fallback.
- **0-Token PC Watchers (`tools/leusis_watcher.ps1` & `.py`):** Silent background polling with UTF-8 encoding, `-AutoApprove`, `-Model`, and automatic multi-harness routing (`agy`, `codex`, `claude`, `cursor`).
- **On-Device Procedural Memory:** Persistent app navigation playbooks (`search_memory`, `save_memory`, `rate_memory`) with automatic UI tree hints.
- **Safety Guardrails & Grid Vision:** Banking/fintech/wallet/2FA blocklist, password field redaction, multi-word sensitive tap confirmations (with opt-in YOLO Mode), plus `take_screenshot` metadata, `0..1000` grid overlay, and normalized tap/swipe coordinates.
- **In-App Auto-Updater (GitHub Releases):** Automatically checks GitHub Releases on launch (6h throttle, toggleable in Settings), shows an update banner and release notes preview, downloads the signed APK in-app with live progress, and triggers seamless in-place `FileProvider` installation.
- **MIT License:** Added repository `LICENSE`.

### 🐛 Bug Fixes & Reliability

- **Brave / Background Media Audio Focus:** Requests exclusive audio focus immediately on incoming/outgoing calls and Orb voice capture, automatically pauses active media playback (e.g. Brave background audio), preserves continuous focus on answer, and retries if the mic is busy.
- **Voice Call Triggers & Quick Return:** Expanded Greek/English voice call commands (e.g. «στείλε κλήση», «κάνε κλήση», «κάλεσε Antigravity») and added long-press on the floating Orb to jump straight back to Leusis.
- **Reliable `end_call` Hangup:** Background noise (`Interrupted` event) no longer cancels an active `end_call` hangup during a Live Call.
- **Visible Orb Error Feedback:** SSE `"error"` events now display a status pill (`⚠️ ...`) instead of resetting silently to idle.
- **Greek Schedule Parser Fix:** Fixed `VoiceScheduleMatcher.extractGreekTail` (`\b` ASCII word-boundary bug with Greek `να`) — all 49/49 unit tests now pass.

## [v0.3.0] - 2026-12-25

- Auto-publish signed APK on version tags (`v*`) via GitHub Actions.
- Added comprehensive `README.md` with setup, MCP client configuration, and tool reference.
- Added contacts search, subtitles toggle, MCP orb feedback, and accessibility lifecycle fixes.
