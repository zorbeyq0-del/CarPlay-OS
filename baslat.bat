@echo off
chcp 65001 >nul
title CarPlay OS Bridge
cd /d "%~dp0"
powershell.exe -NoProfile -Command "if (Get-Process -Name carplay-os-bridge -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq (Join-Path $PWD 'carplay-os-bridge.exe') }) { exit 10 }"
if errorlevel 10 (
    echo Kopru zaten calisiyor. Yeniden baslatmak icin once durdur.bat dosyasini acin.
    pause
    exit /b 0
)
if not exist "carplay-os-bridge.exe" (
    echo [HATA] carplay-os-bridge.exe bulunamadi!
    pause
    exit /b 1
)
carplay-os-bridge.exe --fps 45 --quality 92
pause
