param(
    [int]$StartupTimeoutSec = 420
)
# Raw-socket login probe: forces loading of network classes (CompressionDecoder /
# CompressionEncoder / DiscardedPayload) so the new mixins get applied, then checks
# debug.log for their "Mixing" lines. No GUI client needed. Requires online-mode=false.
$ErrorActionPreference = "Stop"

# --- 0. free up ports (leftover java) ---
foreach ($port in 25565, 25575) {
    $conns = Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue
    foreach ($c in $conns) {
        $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
        if ($p) { Stop-Process -Id $p.Id -Force }
    }
}
if ($conns) { Start-Sleep -Seconds 2 }

# --- 0.5 delete old logs so "Done" detection cannot match a previous run ---
$serverDir = Join-Path $PSScriptRoot "runs\server"
Remove-Item (Join-Path $serverDir "logs\latest.log") -ErrorAction SilentlyContinue
Remove-Item (Join-Path $serverDir "logs\debug.log") -ErrorAction SilentlyContinue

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
    if (Test-Path $logPath) { Get-Content $logPath -Tail 40 | ForEach-Object { Write-Host $_ } }
    if (-not $server.HasExited) { $server.Kill() }
    exit 1
}
Write-Host "SERVER READY"

# --- 4. probe: raw-socket login to force network class loading ---
function Write-Varint([System.IO.MemoryStream]$ms, [int]$value) {
    while ($true) {
        if (($value -band -0x80) -eq 0) { $ms.WriteByte([byte]$value); break }
        $ms.WriteByte([byte](($value -band 0x7F) -bor 0x80))
        $value = $value -shr 7
    }
}
function Read-VarintFromBytes([byte[]]$data, [ref]$offset) {
    $result = 0; $shift = 0
    while ($true) {
        $b = $data[$offset.Value]; $offset.Value = $offset.Value + 1
        $result = $result -bor (($b -band 0x7F) -shl $shift)
        if (($b -band 0x80) -eq 0) { break }
        $shift += 7
    }
    return $result
}
function Send-McPacket([System.Net.Sockets.NetworkStream]$stream, [int]$id, [byte[]]$body, [int]$threshold) {
    # Always send with the uncompressed framing: [size marker 0][packetData].
    # The receiver's CompressionDecoder accepts marker 0 regardless of length.
    $data = New-Object System.IO.MemoryStream
    Write-Varint $data $id
    if ($body.Length -gt 0) { $data.Write($body, 0, $body.Length) }
    $packetData = $data.ToArray()

    $frame = New-Object System.IO.MemoryStream
    if ($threshold -gt 0) { Write-Varint $frame 0 }
    $frame.Write($packetData, 0, $packetData.Length)
    $frameBytes = $frame.ToArray()

    $lenMs = New-Object System.IO.MemoryStream
    Write-Varint $lenMs $frameBytes.Length
    $lenBytes = $lenMs.ToArray()
    $stream.Write($lenBytes, 0, $lenBytes.Length)
    $stream.Write($frameBytes, 0, $frameBytes.Length)
    $stream.Flush()
}
function New-UnknownPayload([string]$channel, [int]$fillerLen) {
    # body of a custom payload packet: ResourceLocation (varint len + utf8) + filler
    $ms = New-Object System.IO.MemoryStream
    $ch = [System.Text.Encoding]::UTF8.GetBytes($channel)
    Write-Varint $ms $ch.Length
    $ms.Write($ch, 0, $ch.Length)
    $filler = New-Object byte[] $fillerLen
    for ($i = 0; $i -lt $fillerLen; $i++) { $filler[$i] = 0x41 }
    $ms.Write($filler, 0, $fillerLen)
    return $ms.ToArray()
}
function Read-McFrame([System.Net.Sockets.NetworkStream]$stream) {
    # varint length + payload. Returns $null on timeout / closed stream.
    try {
        $len = 0; $shift = 0
        for ($i = 0; $i -lt 3; $i++) {
            $b = $stream.ReadByte()
            if ($b -lt 0) { return $null }
            $len = $len -bor (($b -band 0x7F) -shl $shift)
            if (($b -band 0x80) -eq 0) { break }
            $shift += 7
        }
        if ($len -le 0) { return $null }
        $buf = New-Object byte[] $len
        $read = 0
        while ($read -lt $len) {
            $n = $stream.Read($buf, $read, $len - $read)
            if ($n -le 0) { return $null }
            $read += $n
        }
        return ,$buf
    } catch { return $null }
}

$probe = $null
$loginOk = $false
try {
    $probe = New-Object System.Net.Sockets.TcpClient
    $probe.Connect("127.0.0.1", 25565)
    $stream = $probe.GetStream()
    $stream.ReadTimeout = 30000
    Write-Host "PROBE: connected to 25565"

    # Handshake: protocol=767, host, port (big-endian, 25565 = 0x63DD), intent=LOGIN(2)
    $hs = New-Object System.IO.MemoryStream
    Write-Varint $hs 767
    $hostBytes = [System.Text.Encoding]::UTF8.GetBytes("127.0.0.1")
    Write-Varint $hs $hostBytes.Length
    $hs.Write($hostBytes, 0, $hostBytes.Length)
    $hs.WriteByte(0x63); $hs.WriteByte(0xDD)
    Write-Varint $hs 2
    Send-McPacket $stream 0x00 $hs.ToArray() 0

    # Hello (login start): name + UUID (16 bytes)
    $hello = New-Object System.IO.MemoryStream
    $nameBytes = [System.Text.Encoding]::UTF8.GetBytes("MixinProbe")
    Write-Varint $hello $nameBytes.Length
    $hello.Write($nameBytes, 0, $nameBytes.Length)
    $hello.Write((New-Object byte[] 16), 0, 16)
    Send-McPacket $stream 0x00 $hello.ToArray() 0
    Write-Host "PROBE: handshake + login start sent"

    $threshold = 0
    $deadline = (Get-Date).AddSeconds(60)
    while ((Get-Date) -lt $deadline) {
        $frame = Read-McFrame $stream
        if ($null -eq $frame) { Write-Host "PROBE: stream closed/timeout"; break }
        if ($threshold -gt 0) {
            # post-compression framing: [size marker][data]; marker 0 = uncompressed
            if ($frame[0] -ne 0) { Write-Host "PROBE: compressed payload (unsupported, stopping read)"; break }
            $offset = 1
        } else {
            # pre-compression framing: no size marker, frame starts with packet id
            $offset = 0
        }
        $refOff = [ref]$offset
        $id = Read-VarintFromBytes $frame $refOff
        switch ($id) {
            3 { # set compression: server-side codec handlers are now installed
                $threshold = Read-VarintFromBytes $frame $refOff
                Write-Host "PROBE: set compression threshold=$threshold"
            }
            4 { # custom query (NeoForge negotiation) -> answer with null payload
                $txId = Read-VarintFromBytes $frame $refOff
                $ans = New-Object System.IO.MemoryStream
                Write-Varint $ans $txId
                $ans.WriteByte(0x00)
                Send-McPacket $stream 2 $ans.ToArray() $threshold
                Write-Host "PROBE: answered custom query txId=$txId"
            }
            2 { # game profile (login success) -> login acknowledged -> server enters CONFIG
                Send-McPacket $stream 3 @() $threshold
                $loginOk = $true
                Write-Host "PROBE: login success -> login acknowledged sent"
            }
            0 { # login disconnect
                Write-Host "PROBE: login disconnect (payload bytes=$($frame.Length - $offset))"
            }
            default { Write-Host "PROBE: login packet id=0x$('{0:X2}' -f $id) len=$($frame.Length)" }
        }
        if ($loginOk) { break }
    }

    if ($loginOk) {
        # keep the socket open while the server processes the login acknowledgement
        # and switches to the CONFIG phase (this is when CONFIG packet classes load)
        $stream.ReadTimeout = 3000
        for ($i = 0; $i -lt 3; $i++) {
            $frame = Read-McFrame $stream
            if ($null -eq $frame) { break }
            if ($frame[0] -eq 0) { Write-Host "PROBE: CONFIG frame (uncompressed) id=$($frame[1]) len=$($frame.Length)" }
            else { Write-Host "PROBE: CONFIG frame (compressed, marker=$($frame[0])) len=$($frame.Length)" }
        }

        # --- functional test of DiscardedPayloadMixin ---
        # Send an unknown-channel CONFIG payload of 40000 bytes. The vanilla
        # fallback limit for serverbound payloads is 32767 bytes, so without the
        # mixin the server throws "Payload may not be larger than 32767 bytes"
        # and disconnects. With the mixin the limit is max(32767, 1048576) = 1MB,
        # so the payload is silently discarded and the connection survives.
        # This also forces DiscardedPayload.codec to run (its reference lives in
        # a lazily-invoked lambda), which is when the class loads and the mixin
        # gets applied.
        Send-McPacket $stream 2 (New-UnknownPayload "crashkeeper:probe" 40000) $threshold
        Write-Host "PROBE: sent 40000-byte unknown CONFIG payload"
        Start-Sleep -Seconds 2
        Send-McPacket $stream 2 (New-UnknownPayload "crashkeeper:probe" 100) $threshold
        Write-Host "PROBE: sent small unknown CONFIG payload (connection liveness check)"
        $got = 0
        for ($i = 0; $i -lt 3; $i++) {
            $frame = Read-McFrame $stream
            if ($null -eq $frame) { break }
            $got++
        }
        Write-Host "PROBE: frames received after payload test: $got"
    }
} catch {
    Write-Host "PROBE ERROR: $($_.Exception.Message)"
} finally {
    if ($probe) { $probe.Close() }
}
Write-Host "PROBE: login reached=$loginOk"

# grace period so the server initializes the CONFIG phase (class loading)
Start-Sleep -Seconds 10

# --- 5. check debug.log for Mixing lines of the new mixins ---
$debugLog = Join-Path $serverDir "logs\debug.log"
$latestLog = Join-Path $serverDir "logs\latest.log"
$targets = "CompressionDecoderMixin", "CompressionEncoderMixin", "DiscardedPayloadMixin"
$applied = 0
foreach ($t in $targets) {
    $hit = Select-String -Path $debugLog -Pattern ("Mixing $t from crashkeeper.mixins.json")
    if ($hit) {
        Write-Host "MIXIN APPLIED: $($hit.Line.Trim())"
        $applied++
    } else {
        Write-Host "MIXIN NOT SEEN: $t"
    }
}

# --- 5.5 functional check: the 40KB unknown payload must not trip the vanilla limit ---
$limitError = Select-String -Path $latestLog, $debugLog -Pattern "Payload may not be larger" -ErrorAction SilentlyContinue
if ($limitError) {
    Write-Host "SIZE LIMIT ERROR (relaxation not effective): $($limitError | Select-Object -First 1 | ForEach-Object { $_.Line.Trim() })"
} else {
    Write-Host "NO SIZE LIMIT ERROR: 40KB unknown payload was accepted (vanilla would disconnect at 32KB)"
}

# --- 6. rcon stop ---
$stopOk = $false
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
if ($client) {
    $stream2 = $client.GetStream()
    $writer = New-Object System.IO.BinaryWriter($stream2)
    $reader = New-Object System.IO.BinaryReader($stream2)
    # NOTE: vanilla RconClient reads the whole buffer once, so one Write per packet.
    $payload = [System.Text.Encoding]::UTF8.GetBytes("stop")
    $len = 4 + 4 + $payload.Length + 2
    $pkt = New-Object byte[] (4 + $len)
    [BitConverter]::GetBytes([int]$len).CopyTo($pkt, 0)
    [BitConverter]::GetBytes([int]1).CopyTo($pkt, 4)
    [BitConverter]::GetBytes([int]2).CopyTo($pkt, 8)
    [Array]::Copy($payload, 0, $pkt, 12, $payload.Length)
    $writer.Write($pkt)
    $writer.Flush()
    Start-Sleep -Milliseconds 800
    if ($stream2.Available -ge 4) { [void]$reader.ReadInt32(); [void]$reader.ReadInt32(); [void]$reader.ReadInt32() }
    $client.Close()
    $stopOk = $true
    Write-Host "RCON: stop sent"
} else {
    Write-Host "RCON: could not connect"
}

# --- 7. wait for exit ---
if (-not $server.WaitForExit(120000)) {
    $listener = Get-NetTCPConnection -LocalPort 25565 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($listener) { Stop-Process -Id $listener.OwningProcess -Force -ErrorAction SilentlyContinue }
    $server.Kill()
}
Write-Host "SERVER STOPPED (exited=$($server.HasExited))"

# --- 8. result ---
if ($applied -eq $targets.Count -and -not $limitError) { Write-Host "RESULT: ALL_NEW_MIXINS_APPLIED" }
else { Write-Host "RESULT: INCOMPLETE (mixins $applied/$($targets.Count), limitError=$([bool]$limitError), loginOk=$loginOk)"; exit 1 }
