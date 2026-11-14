# Collects what's needed to debug LAN discovery on the PC that runs Minecraft. Copy this file and
# lan-probe.ps1 into one folder on that PC, start the bridge on the phone, then run:
#   powershell -ExecutionPolicy Bypass -File lan-diag.ps1 -Phone 192.168.3.206
# and paste the whole output back. Nothing is changed on the PC; it only reads settings and sends
# two discovery requests.
param([string]$Phone)
$ErrorActionPreference = 'Continue'

function Section([string]$title) { Write-Host "`n=== $title ===" }
function Show { $input | Format-Table -AutoSize | Out-String -Width 220 | Write-Host }

Section 'IPv4 addresses'
Get-NetIPAddress -AddressFamily IPv4 |
    Where-Object { $_.IPAddress -notlike '127.*' } |
    Sort-Object InterfaceIndex |
    Select-Object InterfaceIndex, InterfaceAlias, IPAddress, PrefixLength | Show

Section 'Network profiles (Public blocks the replies)'
Get-NetConnectionProfile | Select-Object InterfaceAlias, NetworkCategory, IPv4Connectivity | Show

Section 'Interfaces a 255.255.255.255 broadcast can leave on (Windows uses the top one)'
$ifs = @{}
Get-NetIPInterface -AddressFamily IPv4 | ForEach-Object { $ifs[[int]$_.ifIndex] = $_ }
Get-NetRoute -AddressFamily IPv4 -DestinationPrefix '255.255.255.255/32' -ErrorAction SilentlyContinue |
    ForEach-Object {
        $i = $ifs[[int]$_.ifIndex]
        [pscustomobject]@{
            TotalMetric     = $_.RouteMetric + $i.InterfaceMetric
            Interface       = $i.InterfaceAlias
            State           = $i.ConnectionState
            RouteMetric     = $_.RouteMetric
            InterfaceMetric = $i.InterfaceMetric
        }
    } | Sort-Object TotalMetric | Show

Section 'Minecraft'
Get-AppxPackage -Name 'Microsoft.MinecraftUWP*' -ErrorAction SilentlyContinue | Select-Object Name, Version | Show
$mc = @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.ProcessName -match 'Minecraft' })
if ($mc.Count -eq 0) {
    Write-Host 'Minecraft is not running.'
} else {
    $mc | Select-Object ProcessName, Id | Show
    $ids = $mc.Id
    Write-Host 'UDP ports Minecraft has open:'
    Get-NetUDPEndpoint -ErrorAction SilentlyContinue |
        Where-Object { $ids -contains $_.OwningProcess } |
        Select-Object LocalAddress, LocalPort | Sort-Object LocalPort | Show
}

Section 'Firewall rules mentioning Minecraft'
Get-NetFirewallRule -ErrorAction SilentlyContinue |
    Where-Object { $_.DisplayName -match 'minecraft' } |
    Select-Object DisplayName, Enabled, Direction, Action, Profile | Show

$probe = Join-Path $PSScriptRoot 'lan-probe.ps1'
if (-not (Test-Path $probe)) {
    Write-Host "`nlan-probe.ps1 is not next to this script, so the discovery tests were skipped."
    return
}
Section 'Discovery test: broadcast (what Minecraft does)'
& $probe -Seconds 3
if ($Phone) {
    Section "Discovery test: straight to the phone ($Phone)"
    & $probe -Target $Phone -Seconds 3
}
