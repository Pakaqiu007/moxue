# Check the signed Android artifact before attaching it to GitHub Releases.
param([string]$Apk = "$PSScriptRoot/dist/Moxue.apk")
$ErrorActionPreference = "Stop"
$Apk = (Resolve-Path -LiteralPath $Apk).Path
$tools = Join-Path $env:ANDROID_HOME 'build-tools/37.0.0'
$cert = & "$tools/apksigner.bat" verify --verbose --print-certs $Apk
if ($LASTEXITCODE -or $cert -match 'certificate DN:.*Android Debug') { throw "Invalid or debug signature" }
# aapt on Windows cannot open absolute paths containing some non-ASCII folder names.
$relative = Resolve-Path -LiteralPath $Apk -Relative
$info = & "$tools/aapt.exe" dump badging $relative
if ($LASTEXITCODE -or !($info -match "^package: name='org\.moxue\.notes' ") -or
    !($info -match "^native-code:.*'arm64-v8a'") -or ($info -match 'application-debuggable|^package:.*-dev')) {
    throw "Wrong package, ABI or build type"
}
$manifest = & "$tools/aapt.exe" dump xmltree $relative AndroidManifest.xml
if ($LASTEXITCODE -or $manifest -match 'PenButtonTestActivity|E: instrumentation|android:(testOnly|debuggable)\(.*0xffffffff') {
    throw "Test entry point or debug flags in manifest"
}
$archive = [IO.Compression.ZipFile]::OpenRead($Apk)
try {
    foreach ($entry in $archive.Entries) {
        if ($entry.FullName -match 'rain-practice\.pdf|androidTest/|\.(p12|keystore|jks)$') {
            throw "Unexpected test or signing asset"
        }
        if ($entry.FullName -notmatch '^classes\d*\.dex$') { continue }
        $reader = [IO.StreamReader]::new($entry.Open(), [Text.Encoding]::UTF8)
        try {
            if ($reader.ReadToEnd() -match 'PenButtonTestActivity|离线试课|模拟老师|rain-practice\.pdf|DualPenTest') {
                throw "Diagnostic screen, test class or practice UI in DEX"
            }
        } finally { $reader.Dispose() }
    }
} finally { $archive.Dispose() }
$info | Select-String '^package:|^native-code:'
$cert | Select-String 'certificate SHA-256 digest'
Get-FileHash -LiteralPath $Apk -Algorithm SHA256
