# Builds the app, installs it on the realme and opens it.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\build_install_app.ps1
. "$PSScriptRoot\common.ps1"
$adb = Find-Adb
if (-not $env:JAVA_HOME) {
    foreach ($j in @("C:\Program Files\Android\Android Studio\jbr", "$env:LOCALAPPDATA\Programs\Android Studio\jbr")) {
        if (Test-Path $j) { $env:JAVA_HOME = $j; break }
    }
}
Step "Building the app (1-3 minutes)"
Set-Location "$Repo\app"
& .\gradlew.bat assembleDebug --quiet
if ($LASTEXITCODE -ne 0) { Bad "Build failed. Copy the first red error above and send it."; exit 1 }
$apk = "$Repo\app\app\build\outputs\apk\debug\app-debug.apk"
Ok "Built: $apk"

Step "Installing on the realme"
$out = (& $adb -s $PhoneA install -r -t $apk) -join " "
Write-Host "  $out"
if ($out -notmatch "Success") { Bad "Install failed: unlock the realme, accept any popup, run this again."; exit 1 }
& $adb -s $PhoneA reverse tcp:$Port tcp:$Port | Out-Null
& $adb -s $PhoneA shell am start -n "$AppPkg/.MainActivity" | Out-Null
Ok "App installed and opened. Check: 'Background protection: RUNNING' on the phone."
