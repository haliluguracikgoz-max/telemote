# Runs Gradle for one session on the owner's Windows machine (CI calls ./gradlew directly).
#   ./android/gw.ps1 -Tag samsung :protocols:samsung:test
# -Tag gives the session its own build-<tag>/ folders, .gradle-<tag>/ project cache and .kotlin-<tag>/
# Kotlin cache, so sessions sharing this checkout never wait on each other's locks. Use the PowerShell tool: the Bash tool's
# sandbox blocks the loopback socket Gradle needs.
param(
    [string] $Tag = $env:TELEMOTE_BUILD_TAG,
    [Parameter(ValueFromRemainingArguments = $true)] [string[]] $GradleArgs
)
$ErrorActionPreference = 'Stop'

# A JAVA_HOME that points at a removed JDK breaks Gradle: fall back to Android Studio's runtime.
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $studio = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path (Join-Path $studio 'bin\java.exe')) { $env:JAVA_HOME = $studio }
}

$extra = @()
if ($Tag) {
    if ($Tag -cnotmatch '^[a-z0-9-]{1,32}$') { throw 'The tag must match [a-z0-9-]{1,32}.' }
    $env:TELEMOTE_BUILD_TAG = $Tag
    $extra = @('--project-cache-dir', ".gradle-$Tag", "-Pkotlin.project.persistent.dir=.kotlin-$Tag")
}

Push-Location $PSScriptRoot
try {
    & .\gradlew.bat @extra @GradleArgs
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
