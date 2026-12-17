# Safely commits and pushes. Refuses if a secret or database would be uploaded.
# Usage: powershell -ExecutionPolicy Bypass -File scripts\commit.ps1 "what you did"
param([Parameter(Mandatory = $true)][string]$Message)
. "$PSScriptRoot\common.ps1"
Set-Location $Repo
git add .
$staged = git diff --cached --name-only
$bad = $staged | Where-Object { $_ -match '(^|/)\.env$|\.db$|local\.properties$|/build/|\.venv/' }
if ($bad) {
    Bad "These must NOT be uploaded: $($bad -join ', ')"
    git reset -q
    exit 1
}
if (-not $staged) { Ok "Nothing new to commit."; exit 0 }
Write-Host ($staged -join "`n")
git commit -q -m $Message
git push
if ($LASTEXITCODE -eq 0) { Ok "Pushed to GitHub" } else { Bad "Push failed: send the message above" }
