param([switch]$Test,[switch]$Offline,[switch]$Classroom)
$ErrorActionPreference = "Stop"
$tools = Join-Path $env:LOCALAPPDATA "MoxueTools"
if (!$env:JAVA_HOME -and (Test-Path "$tools/jdk-21.0.13.1+2/bin/java.exe")) {
    $env:JAVA_HOME = "$tools/jdk-21.0.13.1+2"
}
if (!$env:ANDROID_HOME -and (Test-Path "$tools/sdk/platforms/android-37.2/android.jar")) {
    $env:ANDROID_HOME = "$tools/sdk"
}
$gradle = "$PSScriptRoot/apps/mobile/gradlew.bat"
if (Test-Path "$tools/gradle-9.9.4/bin/gradle.bat") { $gradle = "$tools/gradle-9.9.4/bin/gradle.bat" }
if ($Classroom) {
    Push-Location "$PSScriptRoot/classroom"
    try {
        npm.cmd ci
        if ($LASTEXITCODE) { throw "npm ci failed" }
        node build.mjs
        if ($LASTEXITCODE) { throw "classroom build failed" }
        if ($Test) { node test.mjs; if ($LASTEXITCODE) { throw "classroom tests failed" } }
    } finally { Pop-Location }
}
Push-Location "$PSScriptRoot/apps/mobile"
try {
    $tasks = @(":androidApp:assembleDebug", "--no-configuration-cache", "--max-workers=6")
    if ($Test) { $tasks += @(":shared:testAndroidHostTest", ":link:test",":androidApp:assembleDebugAndroidTest") }
    if ($Offline) { $tasks += "--offline" }
    & $gradle @tasks
    if ($LASTEXITCODE) { throw "Gradle failed" }
    New-Item "$PSScriptRoot/dist" -ItemType Directory -Force | Out-Null
    Copy-Item -LiteralPath androidApp/build/outputs/apk/debug/androidApp-debug.apk -Destination "$PSScriptRoot/dist/Moxue-debug.apk"
    Get-FileHash "$PSScriptRoot/dist/Moxue-debug.apk"
} finally { Pop-Location }
