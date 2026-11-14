# Creates the release signing key (blockbridge-release.jks) and keystore.properties in the
# project root. Both are git-ignored. Run once:
#   powershell -ExecutionPolicy Bypass -File scripts\create-release-key.ps1
#
# Back up the .jks file and its password somewhere safe. Every future update must be signed
# with the same key, or phones will refuse to install it over the old version.
$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$jks = Join-Path $root 'blockbridge-release.jks'
$props = Join-Path $root 'keystore.properties'

if (Test-Path $jks) {
    throw "$jks already exists. Only delete it if no APK signed with it has been shared."
}

$keytool = Join-Path $env:ProgramFiles 'Android\Android Studio\jbr\bin\keytool.exe'
if (-not (Test-Path $keytool)) { $keytool = 'keytool' }

function Read-Plain([string]$prompt) {
    $secure = Read-Host $prompt -AsSecureString
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try { [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

$name = Read-Host 'Name to put in the certificate (for example: Jarod)'
if ([string]::IsNullOrWhiteSpace($name)) { $name = 'Block Bridge' }
$name = $name -replace '[,=+<>#;"\\]', ' '

while ($true) {
    $pass = Read-Plain 'Choose a password for the key (at least 6 characters)'
    $again = Read-Plain 'Type it again'
    if ($pass -ne $again) { Write-Host 'The two passwords differ. Try again.'; continue }
    if ($pass.Length -lt 6) { Write-Host 'Too short. Use at least 6 characters.'; continue }
    break
}

# Hand the password to keytool through the environment, not the command line.
$env:BLOCKBRIDGE_KEY_PASS = $pass
try {
    & $keytool -genkeypair -keystore $jks -storetype PKCS12 -alias blockbridge `
        -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=$name, O=Block Bridge" `
        -storepass:env BLOCKBRIDGE_KEY_PASS -keypass:env BLOCKBRIDGE_KEY_PASS
    if ($LASTEXITCODE -ne 0) { throw "keytool failed with exit code $LASTEXITCODE" }
}
finally {
    Remove-Item Env:BLOCKBRIDGE_KEY_PASS -ErrorAction SilentlyContinue
}

# Java properties treat backslash as an escape character.
$escaped = $pass.Replace('\', '\\')
@(
    '# Release signing for Block Bridge. Git-ignored: never commit this file.'
    'storeFile=blockbridge-release.jks'
    "storePassword=$escaped"
    'keyAlias=blockbridge'
    "keyPassword=$escaped"
) | Set-Content -Path $props -Encoding ASCII

Write-Host ''
Write-Host "Created $jks"
Write-Host "Created $props"
Write-Host 'Back up blockbridge-release.jks and the password now (e.g. in a password manager).'
