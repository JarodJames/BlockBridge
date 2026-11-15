# Sends the same LAN discovery request Minecraft sends (UDP 7551) and prints every world that
# answers. Use it on a PC on the same network as the phone to find out whether discovery traffic
# gets between the two at all, without Minecraft in the picture:
#   powershell -ExecutionPolicy Bypass -File lan-probe.ps1                 # broadcast, like Minecraft
#   powershell -ExecutionPolicy Bypass -File lan-probe.ps1 -Target 192.168.1.50   # straight to the phone
# Every world card is printed in full (header, raw payload and each field), so a card from a real
# Minecraft LAN world can be compared with the bridge's when a console lists one but not the other.
param(
    [string]$Target,
    [int]$Seconds = 3
)
$ErrorActionPreference = 'Stop'

# Wire format (see docs/PROTOCOL_FINDINGS.md):
#   datagram = HMAC-SHA256(key, payload) || AES-256-ECB-PKCS7(key, payload), key = SHA-256(LE u64 0xdeadbeef)
$key = [Security.Cryptography.SHA256]::Create().ComputeHash([byte[]](0xef, 0xbe, 0xad, 0xde, 0, 0, 0, 0))
$hmac = [Security.Cryptography.HMACSHA256]::new($key)
$aes = [Security.Cryptography.Aes]::Create()
$aes.Mode = [Security.Cryptography.CipherMode]::ECB
$aes.Padding = [Security.Cryptography.PaddingMode]::PKCS7
$aes.Key = $key

# Request payload: u16le length 20 | u16le id 0 | u64le sender | 8 zero bytes
$sender = [BitConverter]::ToUInt64([Guid]::NewGuid().ToByteArray(), 0)
$payload = New-Object byte[] 20
[BitConverter]::GetBytes([uint16]20).CopyTo($payload, 0)
[BitConverter]::GetBytes([uint64]$sender).CopyTo($payload, 4)
$sealed = $aes.CreateEncryptor().TransformFinalBlock($payload, 0, $payload.Length)
[byte[]]$packet = $hmac.ComputeHash($payload) + $sealed

$targets = @()
if ($Target) {
    $targets += $Target
} else {
    $targets += '255.255.255.255'
    # Windows may send 255.255.255.255 out of one interface only, so also hit each subnet's broadcast.
    foreach ($a in Get-NetIPAddress -AddressFamily IPv4) {
        if ($a.IPAddress -like '127.*' -or $a.IPAddress -like '169.254.*' -or $a.PrefixLength -ge 31) { continue }
        $ip = [Net.IPAddress]::Parse($a.IPAddress).GetAddressBytes()
        [Array]::Reverse($ip)
        $n = [BitConverter]::ToUInt32($ip, 0)
        $hostBits = [uint32]([math]::Pow(2, 32 - $a.PrefixLength) - 1)
        $b = [BitConverter]::GetBytes([uint32]($n -bor $hostBits))
        [Array]::Reverse($b)
        $targets += ([Net.IPAddress]::new($b)).ToString() + " ($($a.InterfaceAlias), this PC is $($a.IPAddress)/$($a.PrefixLength))"
    }
}

$udp = [Net.Sockets.UdpClient]::new(0)
$udp.EnableBroadcast = $true
foreach ($t in $targets) {
    $addr = ($t -split ' ')[0]
    try {
        [void]$udp.Send($packet, $packet.Length, $addr, 7551)
        Write-Host "Sent discovery request to ${t}:7551"
    } catch {
        Write-Host "Could not send to ${t}: $($_.Exception.Message)"
    }
}

function Read-VarUInt([byte[]]$b, [ref]$i) {
    $v = [long]0; $shift = 0
    do { $x = $b[$i.Value]; $i.Value++; $v = $v -bor ([long]($x -band 0x7f) -shl $shift); $shift += 7 } while ($x -band 0x80)
    $v
}
function Read-Str([byte[]]$b, [ref]$i) {
    $len = [int](Read-VarUInt $b $i)
    $s = [Text.Encoding]::UTF8.GetString($b, $i.Value, $len); $i.Value += $len; $s
}

Write-Host "Listening for $Seconds s..."
$found = 0
$deadline = (Get-Date).AddSeconds($Seconds)
while ((Get-Date) -lt $deadline) {
    if ($udp.Available -eq 0) { Start-Sleep -Milliseconds 50; continue }
    $from = [Net.IPEndPoint]::new([Net.IPAddress]::Any, 0)
    $data = $udp.Receive([ref]$from)
    try {
        if ($data.Length -lt 48 -or ($data.Length - 32) % 16 -ne 0) { throw "length $($data.Length)" }
        $ct = $data[32..($data.Length - 1)]
        $plain = $aes.CreateDecryptor().TransformFinalBlock($ct, 0, $ct.Length)
        if ([BitConverter]::ToString($data, 0, 32) -ne [BitConverter]::ToString($hmac.ComputeHash($plain))) { throw 'checksum mismatch' }
        $id = [BitConverter]::ToUInt16($plain, 2)
        $who = [BitConverter]::ToUInt64($plain, 4)
        if ($who -eq $sender) { continue }
        if ($id -ne 1) { Write-Host "  $from sent packet type $id (not a world card)"; continue }
        $found++
        # Everything below is printed so a real Minecraft host's card can be compared with the bridge's.
        $declared = [BitConverter]::ToUInt16($plain, 0)
        $nested = [BitConverter]::ToUInt32($plain, 20)
        $hex = [Text.Encoding]::ASCII.GetString($plain, 24, $plain.Length - 24)
        Write-Host "`n  WORLD from ${from}"
        Write-Host "    datagram $($data.Length) bytes, payload $($plain.Length) bytes, declared length $declared, sender $who"
        Write-Host "    nested length $nested, hex text $($hex.Length) chars, case: $(if ($hex -cmatch '[a-f]') { 'lower' } elseif ($hex -cmatch '[A-F]') { 'upper' } else { 'digits only' })"
        Write-Host "    payload: $(([BitConverter]::ToString($plain, 0, 24)) -replace '-', ' ') | $hex"
        [byte[]]$sd = for ($k = 0; $k -lt $hex.Length; $k += 2) { [Convert]::ToByte($hex.Substring($k, 2), 16) }
        $i = 1
        $zz = { param($v) ($v -shr 1) -bxor (-($v -band 1)) }
        $fields = [ordered]@{ 'card format' = $sd[0] }
        try {
            $fields['serverName'] = "'" + (Read-Str $sd ([ref]$i)) + "'"
            $fields['protocol'] = & $zz (Read-VarUInt $sd ([ref]$i))
            $fields['version'] = "'" + (Read-Str $sd ([ref]$i)) + "'"
            $fields['levelName'] = "'" + (Read-Str $sd ([ref]$i)) + "'"
            $fields['players'] = & $zz (Read-VarUInt $sd ([ref]$i))
            $fields['maxPlayers'] = & $zz (Read-VarUInt $sd ([ref]$i))
            $fields['gameType'] = & $zz (Read-VarUInt $sd ([ref]$i))
            foreach ($f in 'editorWorld', 'hardcore', 'acceptsOnlineAuth', 'acceptsSelfSignedAuth') { $fields[$f] = $sd[$i]; $i++ }
            $fields['nonce'] = "'" + (Read-Str $sd ([ref]$i)) + "'"
            $fields['connectionType'] = & $zz (Read-VarUInt $sd ([ref]$i))
            $fields['unread bytes'] = $sd.Length - $i
        } catch {
            $fields['decode stopped'] = "at byte $i of $($sd.Length): $_"
        }
        foreach ($k in $fields.Keys) { Write-Host ("    {0,-22} {1}" -f $k, $fields[$k]) }
    } catch {
        Write-Host "  $($data.Length)-byte packet from $from that isn't valid discovery: $_"
    }
}
$udp.Close()

if ($found -gt 0) {
    Write-Host "`nDiscovery works between this PC and the host(s) above."
} else {
    Write-Host "`nNo world answered. Either no LAN world is open there (the bridge isn't running, or the"
    Write-Host "game's world isn't set to Visible to LAN Players), the request never reached the host"
    Write-Host "(different subnet/VLAN, Wi-Fi client isolation, broadcast filtering), or the reply was"
    Write-Host "blocked on the way back. Try both with and without -Target <host IP>."
}
