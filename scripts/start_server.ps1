# Stops any old server and starts a fresh one on port 8001. Keep this window open.
# Usage (SERVER terminal): powershell -ExecutionPolicy Bypass -File scripts\start_server.ps1
. "$PSScriptRoot\common.ps1"
Step "Stopping old servers"
Get-Process python -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 1
Step "Starting TrackHER server on port $Port"
Write-Host "  Police site:  http://localhost:$Port/police" -ForegroundColor Yellow
Write-Host "  City site:    http://localhost:$Port/city" -ForegroundColor Yellow
Write-Host "  Leave this window open. Ctrl+C stops the server.`n"
Set-Location "$Repo\server"
& ".\.venv\Scripts\python.exe" -m uvicorn main:app --host 0.0.0.0 --port $Port
