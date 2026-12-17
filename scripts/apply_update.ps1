# Copies the newest trackher_*.zip from Downloads into the project.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\apply_update.ps1
param([string]$Zip = "")
. "$PSScriptRoot\common.ps1"

if (-not $Zip) {
    $latest = Get-ChildItem "$HOME\Downloads\trackher_*.zip" -ErrorAction SilentlyContinue |
              Where-Object { $_.Name -notlike "*scripts*" } |
              Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $latest) { Bad "No trackher_*.zip found in Downloads."; exit 1 }
    $Zip = $latest.FullName
}
Step "Applying update: $Zip"
$tmp = Join-Path $env:TEMP "trackher_update"
Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
Expand-Archive $Zip -DestinationPath $tmp -Force

$appDir = Get-ChildItem $tmp -Recurse -Directory -Filter "app_files" | Select-Object -First 1
if ($appDir) {
    $dest = "$Repo\app\app\src\main\java\com\warriors\trackher"
    Copy-Item "$($appDir.FullName)\*.kt" $dest -Force
    if (Test-Path "$($appDir.FullName)\AndroidManifest.xml") {
        Copy-Item "$($appDir.FullName)\AndroidManifest.xml" "$Repo\app\app\src\main\" -Force
    }
    Ok "App files copied: $((Get-ChildItem "$($appDir.FullName)\*.kt").Name -join ', ')"
}
$srvDir = Get-ChildItem $tmp -Recurse -Directory -Filter "server" | Select-Object -First 1
if ($srvDir) {
    Copy-Item "$($srvDir.FullName)\*" "$Repo\server\" -Recurse -Force
    Ok "Server files copied (restart the server to use them)"
}
$assets = Get-ChildItem $tmp -Recurse -Directory -Filter "assets" | Select-Object -First 1
if ($assets) {
    New-Item -ItemType Directory -Force "$Repo\app\app\src\main\assets" | Out-Null
    Copy-Item "$($assets.FullName)\*" "$Repo\app\app\src\main\assets\" -Force
    Ok "App assets copied: $((Get-ChildItem $assets.FullName).Name -join ', ')"
}
$res = Get-ChildItem $tmp -Recurse -Directory -Filter "res" | Select-Object -First 1
if ($res) {
    Copy-Item "$($res.FullName)\*" "$Repo\app\app\src\main\res\" -Recurse -Force
    Ok "App resources copied (icon, name)"
}
$gi = Get-ChildItem $tmp -Recurse -Filter "gitignore_add.txt" | Select-Object -First 1
if ($gi) {
    $cur = Get-Content "$Repo\.gitignore" -Raw
    foreach ($line in Get-Content $gi.FullName) { if ($line.Trim() -and -not $cur.Contains($line.Trim())) { Add-Content "$Repo\.gitignore" $line; Ok ".gitignore: $line" } }
}
$deps = Get-ChildItem $tmp -Recurse -Filter "gradle_dependencies.txt" | Select-Object -First 1
if ($deps) {
    $gradle = "$Repo\app\app\build.gradle.kts"
    $text = Get-Content $gradle -Raw
    foreach ($line in Get-Content $deps.FullName) {
        $l = $line.Trim()
        if ($l -and -not $text.Contains($l)) {
            $text = $text -replace '(?m)^dependencies\s*\{', "dependencies {`n    $l"
            Ok "Gradle library added: $l"
        }
    }
    Set-Content $gradle $text -NoNewline
}
$scrDir = Get-ChildItem $tmp -Recurse -Directory -Filter "scripts" | Select-Object -First 1
if ($scrDir) { Copy-Item "$($scrDir.FullName)\*" "$Repo\scripts\" -Force; Ok "Scripts updated" }
Write-Host "`nDone. Next: build_install_app.ps1 (and restart the server if server files changed)." -ForegroundColor Yellow
