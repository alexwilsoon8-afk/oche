# Builds Oche.apk (the Android app) from the "oche" screens and the "android" folder.
#   .\build-apk.ps1            normal build for the family
#   .\build-apk.ps1 -Test      test build (lets the PC inspect the app while testing)
#   .\build-apk.ps1 -Install   also installs it on the tablet/phone plugged into this PC
param([switch]$Test, [switch]$Install)
$ErrorActionPreference = 'Continue'
Set-Location $PSScriptRoot

$sdk = "$env:LOCALAPPDATA\Android\Sdk"
if ($env:ANDROID_HOME -and (Test-Path $env:ANDROID_HOME)) { $sdk = $env:ANDROID_HOME }   # GitHub's build machines
$bt  = Get-ChildItem "$sdk\build-tools" | Sort-Object { [version]$_.Name } | Select-Object -Last 1 -ExpandProperty FullName
$plat = Get-ChildItem "$sdk\platforms" | Where-Object { Test-Path "$($_.FullName)\android.jar" } | Sort-Object Name | Select-Object -Last 1 -ExpandProperty FullName
$jar = "$plat\android.jar"
$env:JAVA_HOME = Split-Path (Split-Path (Get-Command javac).Source)
function Check($what) { if ($LASTEXITCODE -ne 0) { Write-Host "$what failed" -ForegroundColor Red; exit 1 } }

$out = 'android\build'
Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory "$out\assets\www", "$out\classes", "$out\gen", "$out\dex" -Force | Out-Null

# 1. the app's screens
'index.html', 'tv.html', 'version.json', 'icon-192.png', 'icon-512.png' | ForEach-Object { Copy-Item "oche\$_" "$out\assets\www\" }
$ver  = (Get-Content oche\version.json -Raw | ConvertFrom-Json).version
$code = [int](([DateTime]::UtcNow - [DateTime]'2026-01-01').TotalMinutes)   # always increases
$url = ''
if (Test-Path update-url.txt) { $url = (Get-Content update-url.txt -Raw).Trim() }
"package app.oche.darts; final class BuildInfo { static final String UPDATE_URL = `"$url`"; }" |
    Set-Content "$out\gen\BuildInfo.java" -Encoding ascii

# 2. resources + manifest
& "$bt\aapt2.exe" compile --dir android\res -o "$out\res.zip"; Check 'Resource compile'
$manifest = 'android\AndroidManifest.xml'
if ($Test) {   # test builds may also fetch updates from this PC over plain http
    $manifest = "$out\AndroidManifest.xml"
    (Get-Content android\AndroidManifest.xml -Raw) -replace '<application', '<application android:usesCleartextTraffic="true"' | Set-Content $manifest -Encoding utf8
}
$link = @('link', '-o', "$out\base.apk", '-I', $jar, '--manifest', $manifest, '-A', "$out\assets",
          '--min-sdk-version', '24', '--target-sdk-version', '36', '--version-code', "$code", '--version-name', $ver, "$out\res.zip")
if ($Test) { $link += '--debug-mode' }
& "$bt\aapt2.exe" @link; Check 'Resource link'

# 3. code
$src = @(Get-ChildItem android\src -Recurse -Filter *.java | ForEach-Object FullName) + "$out\gen\BuildInfo.java"
& javac --release 11 -nowarn -encoding UTF-8 -cp $jar -d "$out\classes" @src; Check 'Java compile'
& jar cf "$out\classes.jar" -C "$out\classes" .; Check 'jar'
& "$bt\d8.bat" --release --min-api 24 --lib $jar --output "$out\dex" "$out\classes.jar"; Check 'Dex'

# 4. package, align, sign
& python -I android\tools\add_dex.py "$out\base.apk" "$out\dex\classes.dex" "$out\unsigned.apk"; Check 'Package'
& "$bt\zipalign.exe" -p -f 4 "$out\unsigned.apk" "$out\aligned.apk"; Check 'Align'
$ks = 'android\oche.keystore'; $pwf = 'android\keystore-password.txt'
if (-not (Test-Path $ks)) {
    $pw = -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 24 | ForEach-Object { [char]$_ })
    Set-Content $pwf $pw -NoNewline
    & keytool -genkeypair -keystore $ks -storetype PKCS12 -alias oche -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass $pw -keypass $pw -dname "CN=Oche Darts" 2>$null; Check 'Signing key'
}
$pw = (Get-Content $pwf -Raw).Trim()
& "$bt\apksigner.bat" sign --ks $ks --ks-key-alias oche --ks-pass "pass:$pw" --key-pass "pass:$pw" --out Oche.apk "$out\aligned.apk"; Check 'Sign'
Remove-Item Oche.apk.idsig -ErrorAction SilentlyContinue
Set-Content "$out\version-code.txt" $code
Write-Host ("Built Oche.apk  (version $ver" + $(if ($Test) { ', test build' } else { '' }) + ')') -ForegroundColor Green

if ($Install) {
    $adb = "$sdk\platform-tools\adb.exe"
    & $adb install -r Oche.apk; Check 'Install'
    & $adb shell am start -n app.oche.darts/.MainActivity | Out-Null
    Write-Host 'Installed and opened on the connected device.' -ForegroundColor Green
}
