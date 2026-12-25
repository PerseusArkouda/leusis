<#
.SYNOPSIS
Zero-token PC voice-task watcher for Leusis (Windows PowerShell 5.1+, no Python required).

.DESCRIPTION
Long-polls Leusis MCP `wait_for_voice_task` over HTTP (0 LLM tokens while idle),
runs your local AI harness (antigravity, codex, claude, or custom) only when a voice
task arrives, and sends the reply back via `complete_voice_task(..., ring_back=true)`.
#>
param(
    [ValidateSet("auto", "antigravity", "codex", "claude", "cursor", "custom")]
    [string]$Harness = "antigravity",
    [string]$Profile = "",
    [string]$Url = $env:LEUSIS_URL,
    [string]$Token = $env:LEUSIS_TOKEN,
    [string]$Cwd = ".",
    [string]$Cmd = "",
    [string]$Model = "",
    [int]$TimeoutSec = 50,
    [switch]$AutoApprove,
    [switch]$Once,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8
$Utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$AnsiPattern = "\x1b\[[0-9;]*[A-Za-z]"
$MaxReplyChars = 1200

if ($Harness -ne "auto" -and [string]::IsNullOrWhiteSpace($Profile)) {
    switch ($Harness) {
        "antigravity" { $Profile = "Antigravity" }
        "codex"       { $Profile = "Codex" }
        "claude"      { $Profile = "Claude Code" }
        "cursor"      { $Profile = "Cursor" }
        default       { $Profile = "Agent" }
    }
}

function Get-CursorCli {
    $cmd = Get-Command agent -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd }
    return Get-Command cursor-agent -ErrorAction SilentlyContinue
}

function Resolve-HarnessForProfile([string]$ProfileName) {
    $p = ([string]$ProfileName).ToLowerInvariant()
    if ($p.Contains("antigravity") -or $p.Contains("agy")) { return "antigravity" }
    if ($p.Contains("codex")) { return "codex" }
    if ($p.Contains("claude")) { return "claude" }
    if ($p.Contains("cursor")) { return "cursor" }
    if (Get-Command agy -ErrorAction SilentlyContinue) { return "antigravity" }
    if (Get-Command codex -ErrorAction SilentlyContinue) { return "codex" }
    if (Get-Command claude -ErrorAction SilentlyContinue) { return "claude" }
    if (Get-CursorCli) { return "cursor" }
    return "antigravity"
}

function Get-MaskedToken([string]$Raw) {
    if ([string]::IsNullOrWhiteSpace($Raw)) { return "(none)" }
    if ($Raw.Length -ge 4) { return "••••" + $Raw.Substring($Raw.Length - 4) }
    return "••••"
}

function Find-LeusisConfig([string]$TargetHarness) {
    $candidates = if ($TargetHarness -eq "codex") {
        @(
            @{ Kind = "toml"; Path = "$env:USERPROFILE\.codex\config.toml" },
            @{ Kind = "json"; Path = "$env:USERPROFILE\.gemini\config\mcp_config.json" },
            @{ Kind = "json"; Path = "$env:USERPROFILE\.cursor\mcp.json" }
        )
    } else {
        @(
            @{ Kind = "json"; Path = "$env:USERPROFILE\.gemini\config\mcp_config.json" },
            @{ Kind = "toml"; Path = "$env:USERPROFILE\.codex\config.toml" },
            @{ Kind = "json"; Path = "$env:USERPROFILE\.cursor\mcp.json" }
        )
    }

    foreach ($c in $candidates) {
        if (-not (Test-Path $c.Path)) { continue }
        try {
            if ($c.Kind -eq "json") {
                $cfg = Get-Content -Raw -Encoding UTF8 $c.Path | ConvertFrom-Json
                $entry = $cfg.mcpServers.leusis
                if ($entry -and $entry.url -and $entry.headers.Authorization) {
                    $tok = ([string]$entry.headers.Authorization) -replace '^(?i)Bearer\s+', ''
                    return @{ Url = ([string]$entry.url).Trim(); Token = $tok.Trim(); Source = $c.Path }
                }
            } else {
                $raw = Get-Content -Raw -Encoding UTF8 $c.Path
                if ($raw -match '(?ms)^\[mcp_servers\.leusis\]\s*(.*?)(?=^\[|\z)') {
                    $block = $Matches[1]
                    $u = if ($block -match 'url\s*=\s*"([^"]+)"') { $Matches[1].Trim() } else { "" }
                    $t = if ($block -match '(?i)Authorization\s*=\s*"Bearer\s+([^"]+)"') { $Matches[1].Trim() } else { "" }
                    if ($u -and $t) {
                        return @{ Url = $u; Token = $t; Source = $c.Path }
                    }
                }
            }
        } catch {
        }
    }
    return $null
}

function Invoke-LeusisTool([string]$Endpoint, [string]$Bearer, [string]$ToolName, [hashtable]$ArgsMap, [int]$MaxTimeSec) {
    $reqObj = @{
        jsonrpc = "2.0"
        id      = [int](Get-Random -Minimum 1 -Maximum 999999)
        method  = "tools/call"
        params  = @{
            name      = $ToolName
            arguments = $ArgsMap
        }
    }
    $body = $reqObj | ConvertTo-Json -Depth 8 -Compress
    $tmp = [System.IO.Path]::GetTempFileName()
    try {
        [System.IO.File]::WriteAllText($tmp, $body, $Utf8NoBom)
        $raw = curl.exe -s --max-time $MaxTimeSec -X POST $Endpoint `
            -H "Expect:" `
            -H "Content-Type: application/json" `
            -H "Authorization: Bearer $Bearer" `
            --data-binary "@$tmp"
    } finally {
        Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    }
    if ([string]::IsNullOrWhiteSpace($raw)) {
        return @{ Ok = $false; Text = "Empty response or timeout" }
    }
    $parsed = $raw | ConvertFrom-Json
    if ($parsed.error) {
        return @{ Ok = $false; Text = ($parsed.error | ConvertTo-Json -Compress) }
    }
    $isErr = [bool]($parsed.result.isError)
    $txt = ($parsed.result.content | ForEach-Object { $_.text }) -join "`n"
    return @{ Ok = (-not $isErr); Text = $txt.Trim() }
}

function Parse-VoiceTask([string]$RawText) {
    if (-not $RawText.StartsWith("TASK_RECEIVED ")) { return $null }
    $header = ($RawText -split "`r?`n")[0]
    if ($header -notmatch '\bid=([^\s]+)') { return $null }
    $id = $Matches[1]
    $prof = if ($header -match '\bprofile=(.+?)\s+kind=') { $Matches[1].Trim() } else { "" }
    $kind = if ($header -match '\bkind=([^\s]+)') { $Matches[1] } else { "task" }
    $msg = if ($RawText -match '(?ms)^Message:\s*(.*?)(?=^(?:Context|Session|\(Call )|\z)') { $Matches[1].Trim() } else { $RawText.Trim() }
    $ctx = if ($RawText -match '(?ms)^Context:\s*(.*?)(?=^(?:Session|\(Call )|\z)') { $Matches[1].Trim() } else { "" }
    return @{ Id = $id; Profile = $prof; Kind = $kind; Message = $msg; Context = $ctx }
}

function Invoke-Harness([string]$TargetHarness, [string]$Prompt, [string]$WorkDir, [string]$ModelOpt, [string]$CustomCmd, [bool]$AllowAutoApprove) {
    Push-Location $WorkDir
    try {
        $output = ""
        if ($TargetHarness -eq "custom") {
            if ([string]::IsNullOrWhiteSpace($CustomCmd)) {
                return @{ Ok = $false; Reply = "Custom harness requires -Cmd with {prompt}." }
            }
            $escaped = $Prompt.Replace('"', '\"')
            $expanded = $CustomCmd.Replace("{prompt}", "`"$escaped`"")
            $output = Invoke-Expression $expanded 2>&1 | Out-String
        } elseif ($TargetHarness -eq "antigravity") {
            if (-not (Get-Command agy -ErrorAction SilentlyContinue)) {
                return @{ Ok = $false; Reply = "'agy' CLI not found on PATH." }
            }
            $cliArgs = @("-p", $Prompt, "--output-format", "text")
            if ($AllowAutoApprove) {
                $cliArgs += "--dangerously-skip-permissions"
            } else {
                $cliArgs += @("--mode", "auto")
            }
            if ($ModelOpt) {
                $cliArgs += @("--model", $ModelOpt)
            }
            $output = (& agy @cliArgs 2>&1 | Out-String)
        } elseif ($TargetHarness -eq "codex") {
            if (-not (Get-Command codex -ErrorAction SilentlyContinue)) {
                return @{ Ok = $false; Reply = "'codex' CLI not found on PATH." }
            }
            $cliArgs = @("exec", $Prompt)
            if ($AllowAutoApprove) {
                $cliArgs += "--full-auto"
            }
            if ($ModelOpt) {
                $cliArgs += @("--model", $ModelOpt)
            }
            $output = (& codex @cliArgs 2>&1 | Out-String)
        } elseif ($TargetHarness -eq "claude") {
            if (-not (Get-Command claude -ErrorAction SilentlyContinue)) {
                return @{ Ok = $false; Reply = "'claude' CLI not found on PATH." }
            }
            $cliArgs = @("-p", $Prompt)
            if ($AllowAutoApprove) {
                $cliArgs += "--dangerously-skip-permissions"
            }
            if ($ModelOpt) {
                $cliArgs += @("--model", $ModelOpt)
            }
            $output = (& claude @cliArgs 2>&1 | Out-String)
        } elseif ($TargetHarness -eq "cursor") {
            if (-not [string]::IsNullOrWhiteSpace($CustomCmd)) {
                $escaped = $Prompt.Replace('"', '\"')
                $expanded = $CustomCmd.Replace("{prompt}", "`"$escaped`"")
                $output = Invoke-Expression $expanded 2>&1 | Out-String
            } else {
                $cursorExe = Get-CursorCli
                if (-not $cursorExe) {
                    return @{ Ok = $false; Reply = "'agent' (Cursor CLI) not found on PATH." }
                }
                $cliArgs = @("-p", $Prompt, "--output-format", "text")
                if ($AllowAutoApprove) {
                    $cliArgs += "--force"
                }
                if ($ModelOpt) {
                    $cliArgs += @("--model", $ModelOpt)
                }
                $output = (& $cursorExe.Source @cliArgs 2>&1 | Out-String)
            }
        }
        $code = $LASTEXITCODE
        $clean = ([regex]::Replace($output, $AnsiPattern, "")).Trim()
        if ($clean.Length -gt $MaxReplyChars) {
            $clean = $clean.Substring(0, $MaxReplyChars - 3).TrimEnd() + "..."
        }
        if ($code -ne 0 -and -not [string]::IsNullOrWhiteSpace($clean)) {
            return @{ Ok = $false; Reply = $clean }
        }
        if ([string]::IsNullOrWhiteSpace($clean)) { $clean = "Task completed." }
        return @{ Ok = ($code -eq 0); Reply = $clean }
    } catch {
        return @{ Ok = $false; Reply = $_.Exception.Message }
    } finally {
        Pop-Location
    }
}

$source = "env/args"
if ([string]::IsNullOrWhiteSpace($Url) -or [string]::IsNullOrWhiteSpace($Token)) {
    $found = Find-LeusisConfig $Harness
    if ($found) {
        if ([string]::IsNullOrWhiteSpace($Url)) { $Url = $found.Url }
        if ([string]::IsNullOrWhiteSpace($Token)) { $Token = $found.Token }
        $source = $found.Source
    }
}

if ([string]::IsNullOrWhiteSpace($Url) -or [string]::IsNullOrWhiteSpace($Token)) {
    Write-Error "Could not find Leusis URL/token. Pass -Url and -Token or run Leusis 1-line setup first."
    exit 1
}

$Token = ($Token -replace '^(?i)Bearer\s+', '').Trim()
$PollSec = [Math]::Max(5, [Math]::Min(55, $TimeoutSec))
$ResolvedCwd = (Resolve-Path $Cwd).Path
$CliCmd = switch ($Harness) {
    "antigravity" { Get-Command agy -ErrorAction SilentlyContinue }
    "codex"       { Get-Command codex -ErrorAction SilentlyContinue }
    "claude"      { Get-Command claude -ErrorAction SilentlyContinue }
    "cursor"      { Get-CursorCli }
    default       { $null }
}

$profileLabel = if ([string]::IsNullOrWhiteSpace($Profile)) { "(all)" } else { $Profile }
Write-Host "[leusis-watcher] harness=$Harness profile='$profileLabel' cwd='$ResolvedCwd'"
Write-Host "[leusis-watcher] endpoint=$Url token=$(Get-MaskedToken $Token) (source=$source)"
if ($Harness -eq "auto") {
    $agyState = if (Get-Command agy -ErrorAction SilentlyContinue) { "OK" } else { "missing" }
    $codexState = if (Get-Command codex -ErrorAction SilentlyContinue) { "OK" } else { "missing" }
    $claudeState = if (Get-Command claude -ErrorAction SilentlyContinue) { "OK" } else { "missing" }
    $cursorState = if (Get-CursorCli) { "OK" } else { "missing" }
    Write-Host "[leusis-watcher] cli=auto (agy=$agyState, codex=$codexState, claude=$claudeState, cursor=$cursorState)"
} elseif ($Harness -ne "custom") {
    $cliPath = if ($CliCmd) { $CliCmd.Source } else { "NOT FOUND" }
    Write-Host "[leusis-watcher] cli=$cliPath"
}

$Uri = [System.Uri]$Url
$HealthUrl = "$($Uri.Scheme)://$($Uri.Authority)/health"
$HealthRaw = curl.exe -s --max-time 6 $HealthUrl
if ($LASTEXITCODE -eq 0 -and -not [string]::IsNullOrWhiteSpace($HealthRaw)) {
    Write-Host "[leusis-watcher] health=OK $HealthRaw"
    $HealthOk = $true
} else {
    Write-Host "[leusis-watcher] health=FAIL (unreachable)"
    $HealthOk = $false
}

if ($DryRun) {
    if ($HealthOk) { exit 0 } else { exit 2 }
}

Write-Host "[leusis-watcher] Listening with 0 LLM tokens idle (Ctrl+C to stop)..."
while ($true) {
    try {
        $poll = Invoke-LeusisTool -Endpoint $Url -Bearer $Token -ToolName "wait_for_voice_task" -ArgsMap @{
            timeout_sec = $PollSec
            profile     = $Profile
        } -MaxTimeSec ($PollSec + 15)
    } catch {
        Write-Host "[leusis-watcher] Poll error ($($_.Exception.Message)) — retrying in 3s..."
        Start-Sleep -Seconds 3
        continue
    }

    if (-not $poll.Ok -or $poll.Text.StartsWith("NO_PENDING_TASKS")) {
        continue
    }

    $task = Parse-VoiceTask $poll.Text
    if (-not $task) { continue }

    $effectiveHarness = if ($Harness -eq "auto") { Resolve-HarnessForProfile $task.Profile } else { $Harness }
    Write-Host "[leusis-watcher] Task [$($task.Id)] ($($task.Kind), profile='$($task.Profile)' -> $effectiveHarness): $($task.Message)"
    $extra = if ($task.Context) { " Context: $($task.Context)" } else { "" }
    $prompt = "Voice request from Leusis (kind=$($task.Kind)). Reply concisely in plain spoken text with no markdown or bullet lists, in the same language as the request (Greek if Greek). For quick questions, answer in 1 to 3 short sentences. Just print your plain-text answer to stdout — do NOT call leusis MCP tools to reply or ring the user (the watcher handles delivery). Request: $($task.Message)$extra"

    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $res = Invoke-Harness -TargetHarness $effectiveHarness -Prompt $prompt -WorkDir $ResolvedCwd -ModelOpt $Model -CustomCmd $Cmd -AllowAutoApprove ([bool]$AutoApprove)
    $sw.Stop()
    Write-Host "[leusis-watcher] Finished [$($task.Id)] ok=$($res.Ok) ($([Math]::Round($sw.Elapsed.TotalSeconds, 1))s)"

    try {
        $done = Invoke-LeusisTool -Endpoint $Url -Bearer $Token -ToolName "complete_voice_task" -ArgsMap @{
            id        = $task.Id
            reply     = $res.Reply
            failed    = (-not $res.Ok)
            ring_back = $true
        } -MaxTimeSec 15
        Write-Host "[leusis-watcher] Reply sent ok=$($done.Ok): $($done.Text)"
    } catch {
        Write-Host "[leusis-watcher] Failed to send completion for [$($task.Id)]: $($_.Exception.Message)"
    }

    if ($Once) { break }
}
