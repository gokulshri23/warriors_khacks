# Connects the realme (app) and Phone D (SMS gateway) through USB.
# Run again after any replug.  Usage: powershell -ExecutionPolicy Bypass -File scripts\connect_phones.ps1
. "$PSScriptRoot\common.ps1"
$adb = Find-Adb
Step "Starting adb"
& $adb start-server | Out-Null
$list = (& $adb devices) -join "`n"
Write-Host $list

$allGood = $true
if ($list -match "$PhoneA\s+device") {
    & $adb -s $PhoneA reverse tcp:$Port tcp:$Port | Out-Null
    Ok "Realme (her phone) linked to server port $Port"
} elseif ($list -match "$PhoneA\s+unauthorized") {
    Bad "Realme: unlock it and tap ALLOW (tick Always allow), then run this again"; $allGood = $false
} else { Bad "Realme not connected: plug in cable, USB debugging ON"; $allGood = $false }

if ($list -match "$PhoneD\s+device") {
    & $adb -s $PhoneD forward tcp:8080 tcp:8080 | Out-Null
    Ok "Phone D (SMS gateway) linked. Keep its SMS Gateway app open, Local Server ON"
} elseif ($list -match "$PhoneD\s+unauthorized") {
    Bad "Phone D: unlock it and tap ALLOW (tick Always allow), then run this again"; $allGood = $false
} else { Bad "Phone D not connected: plug in cable, USB debugging ON"; $allGood = $false }

try {
    Invoke-WebRequest "http://127.0.0.1:$Port/api/live" -UseBasicParsing -TimeoutSec 3 | Out-Null
    Ok "Server is running"
} catch { Bad "Server is NOT running: start it with start_server.ps1 in the SERVER terminal"; $allGood = $false }

if ($allGood) { Write-Host "`nAll connected." -ForegroundColor Green }
