param(
    [ValidateSet('ServerWithMod', 'ClientWithMod')]
    [string]$Mode = 'ServerWithMod',
    [int]$ServerTimeoutSec = 420,
    [int]$ClientTimeoutSec = 420
)
$ErrorActionPreference = "Stop"

# Mode:
#   ServerWithMod : crashkeeper 有りサーバー + 無しクライアント（サーバーのみ導入）
#   ClientWithMod : crashkeeper 無しサーバー + 有りクライアント（クライアントのみ導入）

$serverNoModFlag = @()
$clientNoModFlag = @()
if ($Mode -eq 'ServerWithMod') { $clientNoModFlag = @('-PclientNoMod') }
if ($Mode -eq 'ClientWithMod') { $serverNoModFlag = @('-PserverNoMod') }

# --- 0. free up ports 25565 / 25575 (leftover java) and any old Minecraft window ---
foreach ($port in 25565, 25575) {
    $conns = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    foreach ($c in $conns) {
        $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
        if ($p) { Stop-Process -Id $p.Id -Force }
    }
}
Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like '*Minecraft*' } | Stop-Process -Force
Start-Sleep -Seconds 2

# --- 0.5 delete old logs so detection cannot match a previous run ---
$serverDir = Join-Path $PSScriptRoot "runs\server"
$clientDir = Join-Path $PSScriptRoot "runs\client"
Remove-Item (Join-Path $serverDir "logs\latest.log") -ErrorAction SilentlyContinue
Remove-Item (Join-Path $serverDir "logs\debug.log") -ErrorAction SilentlyContinue
Remove-Item (Join-Path $clientDir "logs\latest.log") -ErrorAction SilentlyContinue
Remove-Item (Join-Path $clientDir "logs\debug.log") -ErrorAction SilentlyContinue

# --- 1. eula + rcon + offline mode ---
New-Item -ItemType Directory -Path $serverDir -Force | Out-Null
Set-Content -Path (Join-Path $serverDir "eula.txt") -Value "eula=true" -Encoding ascii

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

# --- 2. start server ---
$serverArgs = "gradlew.bat runServer $($serverNoModFlag -join ' ') --no-daemon --console=plain > server_console.log 2>&1"
$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = "cmd.exe"
$psi.Arguments = "/c $serverArgs"
$psi.WorkingDirectory = $PSScriptRoot
$psi.UseShellExecute = $false
$server = [System.Diagnostics.Process]::Start($psi)
Write-Host "SERVER LAUNCHED (pid=$($server.Id), args: $($serverNoModFlag -join ' ')|none)"

# --- 3. wait for Done ---
$logPath = Join-Path $serverDir "logs\latest.log"
$started = $false
$deadline = (Get-Date).AddSeconds($ServerTimeoutSec)
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    if ($server.HasExited) { break }
    if ((Test-Path $logPath) -and (Select-String -Path $logPath -Pattern "Done (" -SimpleMatch)) { $started = $true; break }
}
if (-not $started) {
    Write-Host "RESULT: SERVER_FAILED_TO_START"
    if (Test-Path $logPath) { Get-Content $logPath -Tail 40 | ForEach-Object { Write-Host $_ } }
    if (-not $server.HasExited) { $server.Kill() }
    exit 1
}
Write-Host "SERVER READY"

# --- rcon helpers (single Write per packet; vanilla RconClient requirement) ---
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

$rconClient = $null
$connectDeadline = (Get-Date).AddSeconds(30)
while ((Get-Date) -lt $connectDeadline) {
    try {
        $rconClient = New-Object System.Net.Sockets.TcpClient
        $rconClient.Connect("127.0.0.1", 25575)
        break
    } catch {
        $rconClient = $null
        Start-Sleep -Seconds 2
    }
}
if (-not $rconClient) { throw "RCON: could not connect within 30s" }
$stream = $rconClient.GetStream()
$writer = New-Object System.IO.BinaryWriter($stream)
$reader = New-Object System.IO.BinaryReader($stream)
[void](Invoke-Rcon $rconClient $writer $reader 3 "crashkeeper-test")

# --- 4. launch client ---
# dev client runs offline-mode as user "Dev"; -PquickPlay auto-connects to localhost:25565
$clientArgs = "gradlew.bat runClient $($clientNoModFlag -join ' ') -PquickPlay --no-daemon --console=plain > client_console.log 2>&1"
$psi2 = New-Object System.Diagnostics.ProcessStartInfo
$psi2.FileName = "cmd.exe"
$psi2.Arguments = "/c $clientArgs"
$psi2.WorkingDirectory = $PSScriptRoot
$psi2.UseShellExecute = $false
$client = [System.Diagnostics.Process]::Start($psi2)
Write-Host "CLIENT LAUNCHED (pid=$($client.Id), args: $($clientNoModFlag -join ' ')|none)"

# --- 5. wait for join on the SERVER log ---
$joined = $false
$deadline = (Get-Date).AddSeconds($ClientTimeoutSec)
while ((Get-Date) -lt $deadline) {
    Start-Sleep -Seconds 3
    if ((Test-Path $logPath) -and (Select-String -Path $logPath -Pattern "logged in with entity id" -SimpleMatch)) { $joined = $true; break }
}

Write-Host "=== JOIN RESULT: $joined ==="

# --- 6. verify with rcon list ---
Start-Sleep -Seconds 3
Write-Host ">>> rcon list"
Write-Host (Invoke-Rcon $rconClient $writer $reader 2 "list")

# --- 7. close client (Minecraft window = java process), then stop server ---
$mc = Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like '*Minecraft*' }
if ($mc) {
    $mc | Stop-Process -Force
    Write-Host "CLIENT WINDOW CLOSED"
} else {
    Write-Host "CLIENT WINDOW NOT FOUND (maybe already exited)"
}
[void](Invoke-Rcon $rconClient $writer $reader 2 "stop")
$rconClient.Close()

if (-not $server.WaitForExit(120000)) {
    $listener = Get-NetTCPConnection -LocalPort 25565 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) { Stop-Process -Id $listener.OwningProcess -Force -ErrorAction SilentlyContinue }
    $server.Kill()
}
Write-Host "SERVER STOPPED (exited=$($server.HasExited))"

# --- 8. collect evidence ---
Write-Host ""
Write-Host "=== SERVER: CrashKeeper lines ==="
if (Test-Path $logPath) { Select-String -Path $logPath -Pattern "CrashKeeper" | ForEach-Object { Write-Host $_.Line } }
Write-Host "=== SERVER: join lines ==="
if (Test-Path $logPath) { Select-String -Path $logPath -Pattern "logged in with entity id|joined the game|disconnected" | ForEach-Object { Write-Host $_.Line } }

$clientLog = Join-Path $clientDir "logs\latest.log"
if (Test-Path $clientLog) {
    Write-Host ""
    Write-Host "=== CLIENT: connection lines ==="
    Select-String -Path $clientLog -Pattern "Connecting to|Connected|logged in|joined" | ForEach-Object { Write-Host $_.Line } | Select-Object -First 20
    Write-Host "=== CLIENT: CrashKeeper lines ==="
    $ck = Select-String -Path $clientLog -Pattern "CrashKeeper" | ForEach-Object { $_.Line }
    if ($ck) { $ck | Write-Host } else { Write-Host "(none)" }
} else {
    Write-Host "=== CLIENT: no latest.log ==="
}
