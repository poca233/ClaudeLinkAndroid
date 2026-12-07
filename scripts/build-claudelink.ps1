param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$AndroidSdk = $env:ANDROID_HOME,
    [string]$LibboxAar = "",
    [switch]$DeviceTests
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
if (-not (Test-Path -LiteralPath "$JavaHome\bin\java.exe")) { throw 'Supply a JDK 21 directory with -JavaHome.' }
if (-not (Test-Path -LiteralPath "$AndroidSdk\platform-tools\adb.exe")) { throw 'Supply an Android SDK directory with -AndroidSdk.' }
if ($LibboxAar) {
    if (-not (Test-Path -LiteralPath $LibboxAar)) { throw 'The libbox AAR does not exist.' }
    New-Item -ItemType Directory -Force -Path "$projectRoot\app\libs" | Out-Null
    Copy-Item -LiteralPath $LibboxAar -Destination "$projectRoot\app\libs\libbox.aar" -Force
}
if (-not (Test-Path -LiteralPath "$projectRoot\app\libs\libbox.aar")) { throw 'Build libbox 1.14.8 first; see README-Android-zh.md.' }
$env:JAVA_HOME = $JavaHome
$env:ANDROID_HOME = $AndroidSdk
$env:PATH = "$JavaHome\bin;" + ($env:PATH -replace '"', '')
Push-Location $projectRoot
try {
    & .\gradlew.bat :app:testOtherDebugUnitTest :app:assembleOtherDebug --console plain --max-workers=4
    if ($LASTEXITCODE -ne 0) { throw 'Build or unit tests failed.' }
    if ($DeviceTests) {
        & .\gradlew.bat :app:connectedOtherDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=io.nekohasekai.sfa.claudelink.AndroidConfigTest' --console plain --max-workers=4
        if ($LASTEXITCODE -ne 0) { throw 'Device tests failed.' }
    }
    Get-ChildItem -LiteralPath "$projectRoot\app\build\outputs\apk\other\debug" -Filter '*.apk' | Select-Object FullName,Length
} finally { Pop-Location }
