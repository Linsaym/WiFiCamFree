param(
    [switch]$WindowsOnly,
    [switch]$Installer
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$artifacts = Join-Path $project 'artifacts'
$publish = Join-Path $artifacts 'windows-x64'
New-Item -ItemType Directory -Path $artifacts -Force | Out-Null

if (!$WindowsOnly) {
    Push-Location (Join-Path $project 'android')
    try {
        .\gradlew.bat :app:assembleDebug :app:lintDebug
        if ($LASTEXITCODE -ne 0) { throw "Android build failed ($LASTEXITCODE)." }
    }
    finally {
        Pop-Location
    }

    Copy-Item (Join-Path $project 'android/app/build/outputs/apk/debug/app-debug.apk') `
        (Join-Path $artifacts 'WiFiCam-android-debug.apk') -Force
}

dotnet publish (Join-Path $project 'windows/WiFiCam/WiFiCam.csproj') `
    -c Release -r win-x64 --self-contained -o $publish
if ($LASTEXITCODE -ne 0) { throw "Windows publish failed ($LASTEXITCODE)." }

$packageFiles = Get-ChildItem -LiteralPath $publish |
    Where-Object { $_.PSIsContainer -or $_.Extension -ne '.pdb' }
Compress-Archive -LiteralPath $packageFiles.FullName `
    -DestinationPath (Join-Path $artifacts 'WiFiCam-windows-x64.zip') -Force

if ($Installer) {
    $compiler = Get-Command makensis.exe -ErrorAction Stop
    $version = (Get-Item (Join-Path $publish 'WiFiCam.exe')).VersionInfo.FileVersion
    $uninstallList = Join-Path $artifacts 'wificam-uninstall.nsh'
    $payload = Get-ChildItem -LiteralPath $publish -Recurse
    $uninstallCommands = foreach ($file in $payload | Where-Object { !$_.PSIsContainer -and $_.Extension -ne '.pdb' }) {
        'Delete "$INSTDIR\{0}"' -f $file.FullName.Substring($publish.Length + 1)
    }
    $uninstallCommands += foreach ($directory in $payload | Where-Object PSIsContainer | Sort-Object FullName -Descending) {
        'RMDir "$INSTDIR\{0}"' -f $directory.FullName.Substring($publish.Length + 1)
    }
    Set-Content -LiteralPath $uninstallList -Value $uninstallCommands -Encoding UTF8

    & $compiler.Source /WX /INPUTCHARSET UTF8 "/DVERSION=$version" "/DPAYLOAD=$publish" "/DUNINSTALL_LIST=$uninstallList" `
        "/DOUTPUT=$(Join-Path $artifacts 'WiFiCam-windows-x64-setup.exe')" `
        (Join-Path $project 'windows/installer/WiFiCam.nsi')
    if ($LASTEXITCODE -ne 0) { throw "Windows installer build failed ($LASTEXITCODE)." }
}

Write-Output "Build artifacts: $artifacts"
