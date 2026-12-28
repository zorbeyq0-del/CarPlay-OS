@echo off
cd /d "%~dp0"
powershell.exe -NoProfile -Command "Get-Process -Name carplay-os-bridge -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq (Join-Path $PWD 'carplay-os-bridge.exe') } | Stop-Process"
