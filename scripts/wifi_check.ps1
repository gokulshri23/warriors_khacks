# WiFi demo check (no cables). Run in the WORK terminal AFTER start_server.ps1 is running.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\wifi_check.ps1
. "$PSScriptRoot\common.ps1"
$allGood = $true

Step "Laptop WiFi address"
$ips = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
       Where-Object { $_.IPAddress -notmatch '^(127\.|169\.254\.)' -and $_.InterfaceAlias -match 'Wi-Fi|WLAN|Wireless|Local Area Connection\*' }
if (-not $ips) { Bad "No WiFi address found. Connect the laptop to WiFi (or turn on Mobile hotspot)"; exit 1 }
foreach ($i in $ips) { Write-Host ("  {0,-30} {1}" -f $i.InterfaceAlias, $i.IPAddress) }
$ip = ($ips | Select-Object -First 1).IPAddress
Write-Host "`n  App -> Profile -> Log Out -> Server address:" -ForegroundColor Yellow
Write-Host "      http://$($ip):$Port" -ForegroundColor Yellow

Step "Network type (must be Private, or the phones are blocked)"
$prof = Get-NetConnectionProfile -ErrorAction SilentlyContinue | Where-Object { $_.InterfaceAlias -match 'Wi-Fi|WLAN|Wireless' }
foreach ($p in $prof) {
    if ($p.NetworkCategory -eq 'Private') { Ok "$($p.Name) is Private" }
    else { Bad "$($p.Name) is $($p.NetworkCategory). Settings > Network > Wi-Fi > this network > Private"; $allGood = $false }
}

Step "Server"
try { Invoke-WebRequest "http://$($ip):$Port/login/" -UseBasicParsing -TimeoutSec 4 | Out-Null; Ok "Server answers on http://$($ip):$Port" }
catch { Bad "Server not answering on $ip. Is start_server.ps1 running? Allow Python in the firewall pop-up"; $allGood = $false }

Step "SMS gateway (Phone D)"
$envFile = "$Repo\server\.env"
$gw = $null
if (Test-Path $envFile) {
    $line = Get-Content $envFile | Where-Object { $_ -match '^\s*GATEWAY_URL\s*=' } | Select-Object -First 1
    if ($line) { $gw = ($line -split '=', 2)[1].Trim() }
}
if (-not $gw) { Bad "GATEWAY_URL missing in server\.env"; $allGood = $false }
else {
    Write-Host "  .env GATEWAY_URL = $gw"
    if ($gw -match '127\.0\.0\.1|localhost') { Bad "That is the USB-cable address. Put Phone D's WiFi IP (shown in its SMS Gateway app), e.g. http://10.6.134.120:8080, then restart the server"; $allGood = $false }
    else {
        $u = [Uri]$gw
        $t = Test-NetConnection -ComputerName $u.Host -Port $u.Port -WarningAction SilentlyContinue
        if ($t.TcpTestSucceeded) { Ok "Phone D gateway reachable at $($u.Host):$($u.Port)" }
        else { Bad "Phone D not reachable. Same WiFi? SMS Gateway app open with Local Server ON? IP changed?"; $allGood = $false }
    }
}

Step "Open these on this laptop"
Write-Host "  Police control room:  http://localhost:$Port/police/"
Write-Host "  City administration:  http://localhost:$Port/city/"
Write-Host "  Phone test (realme Chrome): http://$($ip):$Port/login/"
if ($allGood) { Write-Host "`nAll good. Ready for the demo." -ForegroundColor Green }
else { Write-Host "`nFix the red lines above, then run this again." -ForegroundColor Red }
