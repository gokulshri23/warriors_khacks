# Shared settings for all TrackHER scripts
$Repo      = Split-Path $PSScriptRoot -Parent
$PhoneA    = "9947f976"           # realme: her phone (app)
$PhoneD    = "PFQKRK5PAAA6UOJN"   # SMS gateway phone
$Port      = 8001
$AppPkg    = "com.warriors.trackher"

function Find-Adb {
    foreach ($p in @("$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe", "$HOME\platform-tools\adb.exe")) {
        if (Test-Path $p) { return $p }
    }
    Write-Host "adb not found. Install it: see chat (platform-tools)." -ForegroundColor Red
    exit 1
}
function Ok($msg)   { Write-Host "  OK   $msg" -ForegroundColor Green }
function Bad($msg)  { Write-Host "  FIX  $msg" -ForegroundColor Red }
function Step($msg) { Write-Host "`n== $msg" -ForegroundColor Cyan }
