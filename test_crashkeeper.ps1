param(
    [int]$StartupTimeoutSec = 420
)
$ErrorActionPreference = "Stop"

# --- 0. free up port 25565 (leftover java) ---
$conns = Get-NetTCPConnection -LocalPort 25565 -State Listen -ErrorAction SilentlyContinue
foreach ($c in $conns) {
    $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
    if ($p) { Stop-Process -Id $p.Id -Force }
}
if ($conns) { Start-Sleep -Seconds 2 }

# --- 0.5 delete old logs so "Done" detection cannot match a previous run ---
$serverDir0 = Join-Path $PSScriptRoot "runs\server"
Remove-Item (Join-Path $serverDir0 "logs\latest.log") -ErrorAction SilentlyContinue
Remove-Item (Join-Path $serverDir0 "logs\debug.log") -ErrorAction SilentlyContinue

# --- 1. eula + enable rcon ---
$serverDir = Join-Path $PSScriptRoot "runs\server"
New-Item -ItemType Directory -Path $serverDir -Force | Out-Null
Set-Content -Path (Join-Path $serverDir "eula.txt") -Value "eula=true" -Encoding ascii

# enable rcon in server.properties (idempotent; stdin to runServer is unreliable with gradle)
$propsPath = Join-Path $serverDir "server.properties"
$props = @()
if (Test-Path $propsPath) { $props = @(Get-Content $propsPath) }
function Set-Prop([object[]]$lines, [string]$key, [string]$val) {
    $out = @(); $found = $false
    foreach ($l in $lines) {
        if ($l -match "^$([regex]::Escape($key))=") { $out += "$key=$val"; $found = $true }
        else { $out += $l }
    }
    if (-not $found) { $out += "$key=$val" }
    return $out
}
$props = Set-Prop $props 'enable-rcon' 'true'
$props = Set-Prop $props 'rcon.port' '25575'
$props = Set-Prop $props 'rcon.password' 'crashkeeper-test'
$props = Set-Prop $props 'online-mode' 'false'
Set-Content -Path $propsPath -Value $props -Encoding ascii

# --- 2. start server (stdout to file; commands go via rcon) ---
$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = "cmd.exe"
$psi.Arguments = "/c set JAVA_HOME=C:\tools\jdk21&& gradlew.bat runServer --no-daemon --console=plain > server_console.log 2>&1"
$psi.WorkingDirectory = $PSScriptRoot
$psi.UseShellExecute = $false
$server = [System.Diagnostics.Process]::Start($psi)
Write-Host "SERVER LAUNCHED (pid=$($server.Id))"

# --- 3. wait for Done in latest.log ---
$logPath = Join-Path $serverDir "logs\latest.log"
$started = $false
$deadline = (Get-Date).AddSeconds($StartupTimeoutSec)
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    if ($server.HasExited) { break }
    if ((Test-Path $logPath) -and (Select-String -Path $logPath -Pattern "Done (" -SimpleMatch)) { $started = $true; break }
}
if (-not $started) {
    Write-Host "RESULT: SERVER_FAILED_TO_START"
    if (Test-Path $logPath) {
        Get-Content $logPath -Tail 40 | ForEach-Object { Write-Host $_ }
    }
    if (-not $server.HasExited) { $server.Kill() }
    exit 1
}
Write-Host "SERVER READY"

# --- rcon helpers (vanilla Source RCON protocol) ---
# NOTE: vanilla RconClient reads the whole buffer once and bails out when fewer
# than 10 bytes arrive, so the packet MUST be sent in a single Write call.
$script:rconSeq = 1
function Invoke-Rcon {
    param([System.Net.Sockets.TcpClient]$client, [System.IO.BinaryWriter]$writer, [System.IO.BinaryReader]$reader, [int]$type, [string]$payloadText)
    $payload = [System.Text.Encoding]::UTF8.GetBytes($payloadText)
    $len = 4 + 4 + $payload.Length + 2
    $pkt = New-Object byte[] (4 + $len)
    [BitConverter]::GetBytes([int]$len).CopyTo($pkt, 0)
    [BitConverter]::GetBytes([int]$script:rconSeq).CopyTo($pkt, 4)
    [BitConverter]::GetBytes([int]$type).CopyTo($pkt, 8)
    [Array]::Copy($payload, 0, $pkt, 12, $payload.Length)
    $pkt[12 + $payload.Length] = 0
    $pkt[13 + $payload.Length] = 0
    $writer.Write($pkt)
    $writer.Flush()
    $script:rconSeq = $script:rconSeq + 1
    Start-Sleep -Milliseconds 800
    if ($client.Available -ge 4) {
        $rlen = $reader.ReadInt32()
        [void]$reader.ReadInt32()
        [void]$reader.ReadInt32()
        $body = New-Object byte[] ([Math]::Max(0, $rlen - 10))
        if ($body.Length -gt 0) { [void]$reader.Read($body, 0, $body.Length) }
        return [System.Text.Encoding]::UTF8.GetString($body)
    }
    return ""
}

# --- 4. run commands via rcon (retry connect: rcon starts up around "Done") ---
$client = $null
$connectDeadline = (Get-Date).AddSeconds(30)
while ((Get-Date) -lt $connectDeadline) {
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $client.Connect("127.0.0.1", 25575)
        break
    } catch {
        $client = $null
        Start-Sleep -Seconds 2
    }
}
if (-not $client) { throw "RCON: could not connect to 127.0.0.1:25575 within 30s" }
$stream = $client.GetStream()
$writer = New-Object System.IO.BinaryWriter($stream)
$reader = New-Object System.IO.BinaryReader($stream)

$auth = Invoke-Rcon $client $writer $reader 3 "crashkeeper-test"
if ($auth.Length -eq 0) { Write-Host "RCON: authenticated" } else { Write-Host "RCON: unexpected auth response: $auth" }

Write-Host ">>> crashkeeper status (before)"
Write-Host (Invoke-Rcon $client $writer $reader 2 "crashkeeper status")
Write-Host ">>> crashkeeper testcrash"
Write-Host (Invoke-Rcon $client $writer $reader 2 "crashkeeper testcrash")
Start-Sleep -Seconds 6
Write-Host ">>> crashkeeper status (after crash)"
Write-Host (Invoke-Rcon $client $writer $reader 2 "crashkeeper status")
Start-Sleep -Seconds 2
Write-Host ">>> stop"
[void](Invoke-Rcon $client $writer $reader 2 "stop")
$client.Close()

# --- 5. wait for exit ---
if (-not $server.WaitForExit(120000)) {
    # killing the cmd wrapper leaves the java child alive; kill the port holder too
    $listener = Get-NetTCPConnection -LocalPort 25565 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) { Stop-Process -Id $listener.OwningProcess -Force -ErrorAction SilentlyContinue }
    $server.Kill()
}
Write-Host "SERVER STOPPED (exited=$($server.HasExited))"

# --- 6. verify log ---
Write-Host "=== CrashKeeper log lines ==="
Select-String -Path $logPath -Pattern "CrashKeeper" | ForEach-Object { Write-Host $_.Line }
Write-Host "=== Done ==="
