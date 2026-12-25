#!/usr/bin/env python3
"""Zero-token PC voice-task watcher for Leusis.

Long-polls Leusis MCP `wait_for_voice_task` over HTTP (0 LLM tokens while idle),
wakes your local AI harness (Antigravity, Codex, Claude Code, Cursor, or custom)
only when a voice task/question arrives, and returns the reply via
`complete_voice_task(..., ring_back=true)`.

Uses Python standard library only (Python 3.8+).
"""

import argparse
import json
import os
import re
import shlex
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Dict, Optional, Tuple

ANSI_RE = re.compile(r"\x1b\[[0-9;]*[A-Za-z]")
HARNESS_LABELS: Dict[str, str] = {
    "antigravity": "Antigravity",
    "codex": "Codex",
    "claude": "Claude Code",
    "cursor": "Cursor",
    "custom": "Agent",
}
MAX_REPLY_CHARS = 1200


def strip_ansi(text: str) -> str:
    return ANSI_RE.sub("", text).strip()


def mask_token(token: str) -> str:
    if not token:
        return "(none)"
    return f"••••{token[-4:]}" if len(token) >= 4 else "••••"


def _extract_json_server(path: Path) -> Tuple[Optional[str], Optional[str]]:
    if not path.is_file():
        return None, None
    try:
        data = json.loads(path.read_text(encoding="utf-8-sig"))
        entry = (data.get("mcpServers") or {}).get("leusis") or {}
        url = entry.get("url")
        auth = (entry.get("headers") or {}).get("Authorization", "")
        token = re.sub(r"^Bearer\s+", "", str(auth), flags=re.IGNORECASE).strip() or None
        return (str(url).strip() if url else None), token
    except Exception:
        return None, None


def _extract_codex_toml(path: Path) -> Tuple[Optional[str], Optional[str]]:
    if not path.is_file():
        return None, None
    try:
        text = path.read_text(encoding="utf-8-sig")
        block_match = re.search(r"(?ms)^\[mcp_servers\.leusis\]\s*(.*?)(?=^\[|\Z)", text)
        if not block_match:
            return None, None
        block = block_match.group(1)
        url_match = re.search(r'url\s*=\s*"([^"]+)"', block)
        tok_match = re.search(r'Authorization\s*=\s*"Bearer\s+([^"]+)"', block, flags=re.IGNORECASE)
        return (url_match.group(1).strip() if url_match else None), (
            tok_match.group(1).strip() if tok_match else None
        )
    except Exception:
        return None, None


def discover_config(harness: str) -> Tuple[Optional[str], Optional[str], Optional[str]]:
    home = Path.home()
    candidates = []
    if harness == "codex":
        candidates = [
            ("toml", home / ".codex" / "config.toml"),
            ("json", home / ".gemini" / "config" / "mcp_config.json"),
            ("json", home / ".cursor" / "mcp.json"),
        ]
    elif harness == "cursor":
        candidates = [
            ("json", home / ".cursor" / "mcp.json"),
            ("json", home / ".gemini" / "config" / "mcp_config.json"),
            ("toml", home / ".codex" / "config.toml"),
        ]
    else:
        candidates = [
            ("json", home / ".gemini" / "config" / "mcp_config.json"),
            ("toml", home / ".codex" / "config.toml"),
            ("json", home / ".cursor" / "mcp.json"),
        ]

    for kind, path in candidates:
        url, token = _extract_codex_toml(path) if kind == "toml" else _extract_json_server(path)
        if url and token:
            return url, token, str(path)
    return None, None, None


def health_check(mcp_url: str, timeout: int = 6) -> Tuple[bool, str]:
    parsed = urllib.parse.urlparse(mcp_url)
    health_url = f"{parsed.scheme}://{parsed.netloc}/health"
    req = urllib.request.Request(health_url, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return True, resp.read().decode("utf-8", errors="replace").strip()
    except Exception as exc:
        return False, str(exc)


def call_mcp_tool(
    url: str,
    token: str,
    tool_name: str,
    arguments: dict,
    timeout: int = 65,
) -> Tuple[bool, str]:
    payload = json.dumps(
        {
            "jsonrpc": "2.0",
            "id": int(time.time() * 1000) % 1_000_000,
            "method": "tools/call",
            "params": {"name": tool_name, "arguments": arguments},
        },
        ensure_ascii=False,
    ).encode("utf-8")

    req = urllib.request.Request(
        url,
        data=payload,
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
            "Accept": "application/json",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        data = json.loads(resp.read().decode("utf-8", errors="replace"))
    if "error" in data:
        return False, str(data["error"])
    result = data.get("result") or {}
    is_error = bool(result.get("isError"))
    content = result.get("content") or []
    text = "\n".join(c.get("text", "") for c in content if isinstance(c, dict)).strip()
    return (not is_error), text


def parse_task_text(raw: str) -> Optional[Dict[str, str]]:
    if not raw.startswith("TASK_RECEIVED "):
        return None
    header = raw.splitlines()[0]
    id_m = re.search(r"\bid=([^\s]+)", header)
    prof_m = re.search(r"\bprofile=(.+?)\s+kind=", header)
    kind_m = re.search(r"\bkind=([^\s]+)", header)
    if not id_m:
        return None

    msg_m = re.search(r"(?ms)^Message:\s*(.*?)(?=^(?:Context|Session|\(Call )|\Z)", raw)
    ctx_m = re.search(r"(?ms)^Context:\s*(.*?)(?=^(?:Session|\(Call )|\Z)", raw)

    return {
        "id": id_m.group(1).strip(),
        "profile": prof_m.group(1).strip() if prof_m else "",
        "kind": kind_m.group(1).strip() if kind_m else "task",
        "message": msg_m.group(1).strip() if msg_m else raw.strip(),
        "context": ctx_m.group(1).strip() if ctx_m else "",
    }


def resolve_harness_binary(harness: str) -> Optional[str]:
    if harness == "antigravity":
        return shutil.which("agy")
    if harness == "codex":
        return shutil.which("codex")
    if harness == "claude":
        return shutil.which("claude")
    if harness == "cursor":
        return shutil.which("agent") or shutil.which("cursor-agent")
    return None


def resolve_harness_for_profile(profile_name: str) -> str:
    p = (profile_name or "").lower()
    if "antigravity" in p or "agy" in p:
        return "antigravity"
    if "codex" in p:
        return "codex"
    if "claude" in p:
        return "claude"
    if "cursor" in p:
        return "cursor"
    for candidate in ("antigravity", "codex", "claude", "cursor"):
        if resolve_harness_binary(candidate):
            return candidate
    return "antigravity"


def build_spoken_prompt(task: Dict[str, str]) -> str:
    extra = f" Context: {task['context']}" if task["context"] else ""
    return (
        f"Voice request from Leusis (kind={task['kind']}). "
        "Reply concisely in plain spoken text with no markdown or bullet lists, "
        "in the same language as the request (Greek if Greek). "
        "For quick questions, answer in 1 to 3 short sentences. "
        "Just print your plain-text answer to stdout — do NOT call leusis MCP tools to reply or ring the user (the watcher handles delivery). "
        f"Request: {task['message']}{extra}"
    )


def run_harness(
    harness: str,
    prompt: str,
    cwd: str,
    model: Optional[str],
    custom_cmd: Optional[str],
    task_timeout: int,
    auto_approve: bool = False,
) -> Tuple[bool, str]:
    if harness == "custom" or (harness == "cursor" and custom_cmd):
        if not custom_cmd:
            return False, f"Harness '{harness}' requires --cmd with {{prompt}} placeholder."
        cmd_str = custom_cmd.replace("{prompt}", shlex.quote(prompt))
        try:
            proc = subprocess.run(
                cmd_str,
                shell=True,
                cwd=cwd,
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=task_timeout,
            )
        except subprocess.TimeoutExpired:
            return False, f"Timed out after {task_timeout}s."
        out = strip_ansi((proc.stdout or "") or (proc.stderr or ""))
        return proc.returncode == 0, out or f"Exited with code {proc.returncode}."

    exe = resolve_harness_binary(harness)
    if not exe:
        return False, f"CLI binary for '{harness}' not found on PATH."

    if harness == "antigravity":
        cmd = [exe, "-p", prompt, "--output-format", "text"]
        if auto_approve:
            cmd.append("--dangerously-skip-permissions")
        else:
            cmd.extend(["--mode", "auto"])
        if model:
            cmd.extend(["--model", model])
    elif harness == "codex":
        cmd = [exe, "exec", prompt]
        if auto_approve:
            cmd.append("--full-auto")
        if model:
            cmd.extend(["--model", model])
    elif harness == "claude":
        cmd = [exe, "-p", prompt]
        if auto_approve:
            cmd.append("--dangerously-skip-permissions")
        if model:
            cmd.extend(["--model", model])
    elif harness == "cursor":
        cmd = [exe, "-p", prompt, "--output-format", "text"]
        if auto_approve:
            cmd.append("--force")
        if model:
            cmd.extend(["--model", model])
    else:
        return False, f"Unsupported harness: {harness}"

    try:
        proc = subprocess.run(
            cmd,
            cwd=cwd,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=task_timeout,
        )
    except subprocess.TimeoutExpired:
        return False, f"Timed out after {task_timeout}s."

    stdout = strip_ansi(proc.stdout or "")
    stderr = strip_ansi(proc.stderr or "")
    if proc.returncode != 0:
        detail = stderr or stdout or f"Exited with code {proc.returncode}"
        return False, detail[:MAX_REPLY_CHARS]

    reply = stdout or stderr or "Task completed."
    if len(reply) > MAX_REPLY_CHARS:
        reply = reply[: MAX_REPLY_CHARS - 3].rstrip() + "..."
    return True, reply


def main() -> int:
    parser = argparse.ArgumentParser(description="0-token PC voice-task watcher for Leusis.")
    parser.add_argument(
        "--harness",
        choices=["auto", "antigravity", "codex", "claude", "cursor", "custom"],
        default="antigravity",
        help="Target AI harness to wake on incoming voice tasks ('auto' routes by task profile).",
    )
    parser.add_argument("--profile", default=None, help="Leusis profile filter (defaults to harness label).")
    parser.add_argument("--url", default=os.environ.get("LEUSIS_URL"), help="Leusis MCP endpoint URL.")
    parser.add_argument("--token", default=os.environ.get("LEUSIS_TOKEN"), help="Leusis Bearer token.")
    parser.add_argument("--cwd", default=".", help="Working directory for the harness.")
    parser.add_argument("--cmd", default=None, help="Custom shell command template using {prompt}.")
    parser.add_argument("--model", default=None, help="Optional model override for the harness CLI.")
    parser.add_argument("--timeout", type=int, default=50, help="Long-poll timeout in seconds (5-55).")
    parser.add_argument("--task-timeout", type=int, default=300, help="Max harness runtime per task (seconds).")
    parser.add_argument("--auto-approve", action="store_true", help="Auto-approve harness tool permissions for headless execution.")
    parser.add_argument("--once", action="store_true", help="Handle a single task then exit.")
    parser.add_argument("--dry-run", action="store_true", help="Verify config, /health, and CLI then exit.")
    args = parser.parse_args()

    poll_timeout = max(5, min(55, args.timeout))
    if args.profile is not None:
        profile = args.profile
    elif args.harness == "auto":
        profile = ""
    else:
        profile = HARNESS_LABELS[args.harness]
    source_path = "env/args"

    url = args.url
    token = args.token
    if not url or not token:
        disc_url, disc_token, disc_src = discover_config(args.harness)
        url = url or disc_url
        token = token or disc_token
        if disc_src:
            source_path = disc_src

    if not url or not token:
        print("ERROR: Could not find Leusis URL/token. Pass --url and --token or run Leusis 1-line setup first.")
        return 1

    if token.lower().startswith("bearer "):
        token = token[7:].strip()

    binary = resolve_harness_binary(args.harness)
    profile_label = profile or "(all)"
    print(f"[leusis-watcher] harness={args.harness} profile='{profile_label}' cwd='{os.path.abspath(args.cwd)}'")
    print(f"[leusis-watcher] endpoint={url} token={mask_token(token)} (source={source_path})")
    if args.harness == "auto":
        agy_s = "OK" if resolve_harness_binary("antigravity") else "missing"
        codex_s = "OK" if resolve_harness_binary("codex") else "missing"
        claude_s = "OK" if resolve_harness_binary("claude") else "missing"
        cursor_s = "OK" if resolve_harness_binary("cursor") else "missing"
        print(f"[leusis-watcher] cli=auto (agy={agy_s}, codex={codex_s}, claude={claude_s}, cursor={cursor_s})")
    elif args.harness in ("antigravity", "codex", "claude", "cursor"):
        print(f"[leusis-watcher] cli={binary or 'NOT FOUND'}")

    ok_health, health_body = health_check(url)
    print(f"[leusis-watcher] health={'OK' if ok_health else 'FAIL'} {health_body}")

    if args.dry_run:
        return 0 if ok_health else 2

    print("[leusis-watcher] Listening with 0 LLM tokens idle (Ctrl+C to stop)...")
    try:
        while True:
            try:
                ok, text = call_mcp_tool(
                    url,
                    token,
                    "wait_for_voice_task",
                    {"timeout_sec": poll_timeout, "profile": profile},
                    timeout=poll_timeout + 15,
                )
            except urllib.error.HTTPError as exc:
                print(f"[leusis-watcher] HTTP {exc.code} — retrying in 5s...")
                time.sleep(5)
                continue
            except Exception as exc:
                print(f"[leusis-watcher] Poll error ({exc}) — retrying in 3s...")
                time.sleep(3)
                continue

            if not ok or text.startswith("NO_PENDING_TASKS"):
                continue

            task = parse_task_text(text)
            if not task:
                continue

            effective_harness = (
                resolve_harness_for_profile(task["profile"]) if args.harness == "auto" else args.harness
            )
            print(
                f"[leusis-watcher] Task [{task['id']}] ({task['kind']}, profile='{task['profile']}' -> {effective_harness}): {task['message']}"
            )
            prompt = build_spoken_prompt(task)
            t0 = time.time()
            succeeded, reply = run_harness(
                harness=effective_harness,
                prompt=prompt,
                cwd=args.cwd,
                model=args.model,
                custom_cmd=args.cmd,
                task_timeout=args.task_timeout,
                auto_approve=args.auto_approve,
            )
            elapsed = time.time() - t0
            print(f"[leusis-watcher] Finished [{task['id']}] ok={succeeded} ({elapsed:.1f}s)")

            try:
                done_ok, done_text = call_mcp_tool(
                    url,
                    token,
                    "complete_voice_task",
                    {
                        "id": task["id"],
                        "reply": reply,
                        "failed": not succeeded,
                        "ring_back": True,
                    },
                    timeout=15,
                )
                print(f"[leusis-watcher] Reply sent ok={done_ok}: {done_text}")
            except Exception as exc:
                print(f"[leusis-watcher] Failed to send completion for [{task['id']}]: {exc}")

            if args.once:
                return 0
    except KeyboardInterrupt:
        print("\n[leusis-watcher] Stopped.")
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
