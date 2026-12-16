# Builds the signed release bundle (AAB) of the Android app on the owner's machine (#46, ADR 0005).
#
#   & tools/play/build-release.ps1 -VersionCode 2
#
# Reads the upload key that tools/play/new-upload-key.ps1 created (keystore + DPAPI-encrypted
# password in %USERPROFILE%\.telemote) and passes it to Gradle through environment variables of the
# Gradle process only; nothing is printed or written elsewhere. The configuration cache is off for
# this build, so the passwords never reach Gradle's cache on disk.
# The RevenueCat public SDK key (goog_...) comes from the GitHub variable REVENUECAT_ANDROID_KEY that
# the owner sets; without it the build still works and the app reports purchases as unavailable.
# Output: android/app/build-release/outputs/bundle/release/app-release.aab
# With -UniversalApk it also writes the same build as one signed APK for a device or emulator check
# before the upload: android/app/build-release/outputs/apk_from_bundle/release/app-release-universal.apk
param(
    [Parameter(Mandatory = $true)] [ValidateRange(1, 2100000000)] [int] $VersionCode,
    [switch] $UniversalApk
)
$ErrorActionPreference = 'Stop'

$dir = Join-Path $env:USERPROFILE '.telemote'
$keystore = Join-Path $dir 'upload.jks'
$passwordFile = Join-Path $dir 'upload.password'
if (-not (Test-Path $keystore) -or -not (Test-Path $passwordFile)) {
    throw 'No upload key: the owner runs tools/play/new-upload-key.ps1 once.'
}

$secure = Get-Content $passwordFile | ConvertTo-SecureString
$password = [System.Net.NetworkCredential]::new('', $secure).Password

$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$revenueCatKey = ''
try {
    $revenueCatKey = (& gh variable get REVENUECAT_ANDROID_KEY --repo haliluguracikgoz-max/telemote 2>$null)
} catch { $revenueCatKey = '' }
if (-not $revenueCatKey) { Write-Warning 'REVENUECAT_ANDROID_KEY is not set: this build cannot sell the subscription.' }

$env:TELEMOTE_UPLOAD_STORE_FILE = $keystore
$env:TELEMOTE_UPLOAD_STORE_PASSWORD = $password
$env:TELEMOTE_UPLOAD_KEY_ALIAS = 'upload'
$env:TELEMOTE_UPLOAD_KEY_PASSWORD = $password
$env:TELEMOTE_VERSION_CODE = "$VersionCode"
$env:TELEMOTE_REVENUECAT_ANDROID_KEY = "$revenueCatKey"
$password = $null
try {
    $tasks = @(':app:bundleRelease')
    if ($UniversalApk) { $tasks += ':app:packageReleaseUniversalApk' }
    & (Join-Path $repo 'android\gw.ps1') -Tag release @tasks --no-configuration-cache --console=plain
    if ($LASTEXITCODE -ne 0) { throw "The release build failed ($LASTEXITCODE)." }
} finally {
    foreach ($name in 'TELEMOTE_UPLOAD_STORE_FILE', 'TELEMOTE_UPLOAD_STORE_PASSWORD', 'TELEMOTE_UPLOAD_KEY_ALIAS',
        'TELEMOTE_UPLOAD_KEY_PASSWORD', 'TELEMOTE_VERSION_CODE', 'TELEMOTE_REVENUECAT_ANDROID_KEY') {
        Remove-Item "Env:$name" -ErrorAction SilentlyContinue
    }
}

$bundle = Join-Path $repo 'android\app\build-release\outputs\bundle\release\app-release.aab'
if (-not (Test-Path $bundle)) { throw "No bundle at $bundle." }
$size = [math]::Round((Get-Item $bundle).Length / 1MB, 1)
Write-Host "Signed bundle: $bundle ($size MB, version code $VersionCode)"
if ($UniversalApk) {
    $apk = Join-Path $repo 'android\app\build-release\outputs\apk_from_bundle\release\app-release-universal.apk'
    if (-not (Test-Path $apk)) { throw "No universal APK at $apk." }
    Write-Host "Signed universal APK: $apk"
}
