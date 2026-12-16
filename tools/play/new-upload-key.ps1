# Creates the Google Play upload key for app.telemote, once, on the owner's machine (#46, ADR 0005).
#
#   powershell -ExecutionPolicy Bypass -File tools/play/new-upload-key.ps1
#
# - Keystore: %USERPROFILE%\.telemote\upload.jks (RSA 4096, alias "upload", valid 30 years), outside
#   the repository. Google Play App Signing keeps the real app signing key; this key only proves
#   that an upload comes from us. If it is ever lost, the owner asks for an upload key reset in
#   Play Console (Setup > App signing).
# - Password: 32 random characters, never shown and never written in plain text. It is stored in
#   %USERPROFILE%\.telemote\upload.password, encrypted with Windows DPAPI for this Windows user,
#   so only this user on this machine can decrypt it. tools/play/build-release.ps1 reads it.
# Refuses to run when a keystore already exists, so an existing key is never replaced by accident.
$ErrorActionPreference = 'Stop'

$dir = Join-Path $env:USERPROFILE '.telemote'
$keystore = Join-Path $dir 'upload.jks'
$passwordFile = Join-Path $dir 'upload.password'
if ((Test-Path $keystore) -or (Test-Path $passwordFile)) {
    throw "An upload key already exists in $dir. Nothing was changed."
}

$java = $env:JAVA_HOME
if (-not $java -or -not (Test-Path (Join-Path $java 'bin\keytool.exe'))) { $java = 'C:\Program Files\Android\Android Studio\jbr' }
$keytool = Join-Path $java 'bin\keytool.exe'
if (-not (Test-Path $keytool)) { throw 'keytool was not found (install Android Studio or set JAVA_HOME).' }

New-Item -ItemType Directory -Force $dir | Out-Null
$alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
$bytes = [byte[]]::new(32)
[System.Security.Cryptography.RandomNumberGenerator]::Fill($bytes)
$password = -join ($bytes | ForEach-Object { $alphabet[$_ % $alphabet.Length] })

# keytool reads both passwords from environment variables, so they never appear on a command line.
$env:TELEMOTE_KEYTOOL_PASSWORD = $password
try {
    & $keytool -genkeypair -keystore $keystore -storetype PKCS12 -alias upload -keyalg RSA -keysize 4096 `
        -validity 10950 -dname 'CN=Telemote, O=Telemote' `
        -storepass:env TELEMOTE_KEYTOOL_PASSWORD -keypass:env TELEMOTE_KEYTOOL_PASSWORD | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool failed ($LASTEXITCODE)." }
} finally {
    Remove-Item Env:TELEMOTE_KEYTOOL_PASSWORD -ErrorAction SilentlyContinue
}

ConvertTo-SecureString $password -AsPlainText -Force | ConvertFrom-SecureString | Set-Content -Path $passwordFile -Encoding ascii
$password = $null

# Only this Windows user may read the two files.
foreach ($path in @($keystore, $passwordFile)) {
    icacls $path /inheritance:r /grant:r "$($env:USERNAME):(R,W)" | Out-Null
}

Write-Host "Upload key created in $dir (keystore and DPAPI-encrypted password)."
Write-Host 'Back up the .telemote folder only together with this Windows account; Play App Signing can reset a lost upload key.'
