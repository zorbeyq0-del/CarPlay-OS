param([string]$OutputDir=(Split-Path $PSScriptRoot -Parent))
$ErrorActionPreference='Stop'
$fx=Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319'
$logo=Join-Path $PSScriptRoot '..\android\res\drawable-nodpi\carplay_logo.png'
$ico=Join-Path $env:TEMP ("carplay-"+[guid]::NewGuid()+".ico")
Add-Type -AssemblyName System.Drawing
$original=[Drawing.Image]::FromFile($logo)
$icon=[Drawing.Bitmap]::new($original,256,256)
$ms=[IO.MemoryStream]::new()
try {
    $icon.Save($ms,[Drawing.Imaging.ImageFormat]::Png)
    $bw=[IO.BinaryWriter]::new([IO.File]::Create($ico))
    try {
        $bw.Write([byte[]](0,0,1,0,1,0,0,0,0,0,1,0,32,0))
        $bw.Write([int]$ms.Length)
        $bw.Write([int]22)
        $bw.Write($ms.ToArray())
    } finally {$bw.Dispose()}
    $null=New-Item -ItemType Directory -Path $OutputDir -Force
    $exe=Join-Path $OutputDir 'CarPlayOS.exe'
    & "$fx\csc.exe" /nologo /target:winexe /platform:x64 /optimize+ /codepage:65001 "/win32icon:$ico" "/out:$exe" "/resource:$logo,logo.png" "/resource:$PSScriptRoot\westplay.png,westplay.png" "/resource:$PSScriptRoot\..\docs\trip.png,trip.png" "/resource:$PSScriptRoot\Main.xaml,Main.xaml" "/r:$fx\WPF\PresentationFramework.dll" "/r:$fx\WPF\PresentationCore.dll" "/r:$fx\WPF\WindowsBase.dll" "/r:$fx\System.Xaml.dll" "$PSScriptRoot\Desktop.cs"
    if($LASTEXITCODE -ne 0){throw 'CarPlay OS derlenemedi.'}
    Write-Output $exe
} finally {
    $ms.Dispose()
    $icon.Dispose()
    $original.Dispose()
    Remove-Item -LiteralPath $ico -ErrorAction SilentlyContinue
}
