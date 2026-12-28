@echo off
chcp 65001 >nul
title CarPlay OS - USB Kurulum ve Baglanti
cd /d "%~dp0"
set ADB="%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not exist %ADB% set ADB=adb

echo [1/3] Bagli tablet kontrol ediliyor...
%ADB% devices
echo.
echo [2/3] USB portu yonlendiriliyor (8787 -> 8787)...
%ADB% reverse tcp:8787 tcp:8787
if errorlevel 1 (
    echo [HATA] Tablet algilanamadi. USB Hata Ayiklama acik mi?
    pause
    exit /b 1
)
echo [3/3] APK tablete yuklensin mi? (E/H)
choice /c EH /n /m "Secim: "
if errorlevel 2 goto start_only
%ADB% install -r "CarPlayOS.apk"
:start_only
echo.
echo Hazir! Tablette CarPlay OS uygulamasini acip "USB (127.0.0.1)" butonuna dokunun.
echo Simdi baslat.bat otomatik baslatiliyor...
call baslat.bat
