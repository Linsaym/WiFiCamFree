# Run with .NET 10 SDK, JDK 17/21 and Android SDK Platform 36 available.
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$artifacts = Join-Path $project 'artifacts'
$publish = Join-Path $artifacts 'windows-x64'

Push-Location (Join-Path $project 'android')
try {
    .\gradlew.bat :app:assembleDebug :app:lintDebug
    if ($LASTEXITCODE -ne 0) { throw "Android build failed ($LASTEXITCODE)." }
}
finally {
    Pop-Location
}

New-Item -ItemType Directory -Path $artifacts -Force | Out-Null
Copy-Item (Join-Path $project 'android/app/build/outputs/apk/debug/app-debug.apk') `
    (Join-Path $artifacts 'WiFiCam-android-debug.apk') -Force

dotnet publish (Join-Path $project 'windows/WiFiCam/WiFiCam.csproj') `
    -c Release -r win-x64 --self-contained -o $publish
if ($LASTEXITCODE -ne 0) { throw "Windows publish failed ($LASTEXITCODE)." }

$packageFiles = Get-ChildItem -LiteralPath $publish |
    Where-Object { $_.PSIsContainer -or $_.Extension -ne '.pdb' }
Compress-Archive -LiteralPath $packageFiles.FullName `
    -DestinationPath (Join-Path $artifacts 'WiFiCam-windows-x64.zip') -Force
Write-Output "Build artifacts: $artifacts"
