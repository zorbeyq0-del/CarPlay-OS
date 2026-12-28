$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $Root
$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
$BuildTools = "$Sdk\build-tools\36.0.0"
$AndroidJar = "$Sdk\platforms\android-37.0\android.jar"
$JbrBin = "C:\Program Files\Android\Android Studio\jbr\bin"

if (!(Test-Path $AndroidJar)) { throw "android.jar bulunamadi: $AndroidJar" }
if (!(Test-Path "$BuildTools\aapt2.exe")) { throw "aapt2 bulunamadi: $BuildTools" }
if (!(Test-Path "$JbrBin\javac.exe")) {
    $JbrBin = Split-Path (Get-Command javac).Source
}

$Javac = "$JbrBin\javac.exe"
$Keytool = "$JbrBin\keytool.exe"
$Aapt2 = "$BuildTools\aapt2.exe"
$D8 = "$BuildTools\d8.bat"
$ZipAlign = "$BuildTools\zipalign.exe"
$ApkSigner = "$BuildTools\apksigner.bat"

# Stage inside an ASCII-only temp path because aapt2.exe on Windows does not handle non-ASCII paths like "Masaustu"
$Stage = Join-Path $env:TEMP ("wp_tablet_" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path "$Stage\gen", "$Stage\obj", "$Stage\dex", "$Stage\res", "$Stage\src" | Out-Null

Copy-Item -Recurse -Force "$Root\res\*" "$Stage\res\"
Copy-Item -Recurse -Force "$Root\src\*" "$Stage\src\"
Copy-Item -Force "$Root\AndroidManifest.xml" "$Stage\AndroidManifest.xml"

$ResZip = "$Stage\res.zip"
$UnsignedApk = "$Stage\unsigned.apk"
$AlignedApk = "$Stage\aligned.apk"
$SignedApk = "$Stage\CarPlayOS.apk"
$Keystore = "$Stage\debug.keystore"
$FinalApk = if ($env:CARPLAY_APK_OUTPUT) { $env:CARPLAY_APK_OUTPUT } else { "$ProjectRoot\CarPlayOS.apk" }

# Persist keystore in android\ folder if possible so APK upgrades keep the same signature
$SavedKeystore = if ($env:CARPLAY_DEBUG_KEY) { $env:CARPLAY_DEBUG_KEY } else { "$Root\debug.keystore" }
if ($env:CARPLAY_DEBUG_KEY -and !(Test-Path -LiteralPath $SavedKeystore)) { throw "Keystore bulunamadı" }
if (Test-Path $SavedKeystore) {
    Copy-Item -Force $SavedKeystore $Keystore
}

Write-Host "[1/6] Kaynaklar derleniyor (aapt2 compile)..."
& $Aapt2 compile --dir "$Stage\res" -o $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile basarisiz" }

Write-Host "[2/6] Manifest ve kaynaklar baglaniyor (aapt2 link)..."
& $Aapt2 link `
    -o $UnsignedApk `
    -I $AndroidJar `
    --manifest "$Stage\AndroidManifest.xml" `
    --java "$Stage\gen" `
    --min-sdk-version 26 `
    --target-sdk-version 35 `
    $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link basarisiz" }

Write-Host "[3/6] Java kodu derleniyor (javac)..."
$JavaFiles = @()
$JavaFiles += Get-ChildItem -Recurse -Filter "*.java" "$Stage\src" | ForEach-Object { $_.FullName }
$JavaFiles += Get-ChildItem -Recurse -Filter "*.java" "$Stage\gen" | ForEach-Object { $_.FullName }
& $Javac -encoding UTF-8 --release 17 -cp $AndroidJar -d "$Stage\obj" $JavaFiles
if ($LASTEXITCODE -ne 0) { throw "javac basarisiz" }

Write-Host "[4/6] DEX olusturuluyor (d8)..."
$ClassFiles = Get-ChildItem -Recurse -Filter "*.class" "$Stage\obj" | ForEach-Object { $_.FullName }
& $D8 --lib $AndroidJar --min-api 26 --output "$Stage\dex" $ClassFiles
if ($LASTEXITCODE -ne 0) { throw "d8 basarisiz" }

Write-Host "[5/6] classes.dex APK icine ekleniyor ve hizalaniyor..."
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($UnsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$Stage\dex\classes.dex", "classes.dex", [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
$zip.Dispose()

& $ZipAlign -f -p 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign basarisiz" }

Write-Host "[6/6] APK imzalaniyor (apksigner)..."
if (!(Test-Path $Keystore)) {
    & $Keytool -genkeypair -keystore $Keystore -alias androiddebugkey `
        -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=CarPlayOS,O=Local,C=TR" | Out-Null
    Copy-Item -Force $Keystore $SavedKeystore
}
& $ApkSigner sign --ks $Keystore --ks-pass pass:android --key-pass pass:android --out $SignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner basarisiz" }

& $ApkSigner verify $SignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify basarisiz" }

Copy-Item -Force $SignedApk $FinalApk
$sizeKB = [Math]::Round((Get-Item $FinalApk).Length / 1KB, 1)
Write-Host ""
Write-Host "BASARILI! APK hazir: $FinalApk ($sizeKB KB)" -ForegroundColor Green
