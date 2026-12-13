# Prepares a new version of Oche for the update site (GitHub Pages).
# GitHub runs this automatically after a pull request is merged into main; you don't need to run it.
#   .\publish.ps1 -Notes "Bigger buttons"     builds and fills the 'site' folder
# The new version number is the live version + 1. Phones only reinstall the whole app when its
# Android part has changed; otherwise they just download the new screens (quicker, no install prompt).
param([string]$Notes)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
function Save-Text($path, $text) { [IO.File]::WriteAllText((Join-Path $PSScriptRoot $path), $text, (New-Object Text.UTF8Encoding $false)) }
function Check($what) { if ($LASTEXITCODE -ne 0) { throw "$what failed." } }

$url = (Get-Content update-url.txt -Raw).Trim()

# 1. what's live now (nothing the first time)
$live = $null
try { $live = Invoke-RestMethod "$url/version.json?t=$([DateTime]::UtcNow.Ticks)" -TimeoutSec 30 } catch { Write-Host 'No version published yet.' }
$base = if ($live -and $live.version) { $live.version } else { (Get-Content oche\version.json -Raw | ConvertFrom-Json).version }
$p = $base.Split('.'); $p[2] = [string]([int]$p[2] + 1); $new = $p -join '.'
if (-not $Notes) { $Notes = 'Improvements and fixes.' }
Save-Text 'oche\version.json' (([ordered]@{ version = $new; notes = $Notes }) | ConvertTo-Json)

# 2. build the app
$files = @(Get-ChildItem android\src, android\res -Recurse -File | Sort-Object FullName) + @(Get-Item android\AndroidManifest.xml)
$sha = [Security.Cryptography.SHA256]::Create()
$nativeHash = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes((($files | Get-FileHash).Hash) -join ''))).Replace('-', '')
& .\build-apk.ps1
Check 'Building the app'
$apkCode = [long](Get-Content android\build\version-code.txt)
if ($live -and $live.nativeHash -eq $nativeHash -and $live.apkCode) { $apkCode = [long]$live.apkCode }

# 3. the folder that goes on the update site
$out = 'site'
Remove-Item $out -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory $out | Out-Null
$screens = 'index.html', 'tv.html', 'icon-192.png', 'icon-512.png'
$screens + 'manifest.webmanifest', 'sw.js' | ForEach-Object { Copy-Item "oche\$_" $out }
Copy-Item Oche.apk $out
New-Item "$out\.nojekyll" -ItemType File | Out-Null
Save-Text "$out\version.json" (([ordered]@{ version = $new; notes = $Notes; files = $screens; apk = 'Oche.apk'; apkCode = $apkCode; nativeHash = $nativeHash }) | ConvertTo-Json)
Write-Host "Prepared Oche $new ($(if ($live -and $apkCode -eq [long]$live.apkCode) { 'screens only' } else { 'full app' }))." -ForegroundColor Green
