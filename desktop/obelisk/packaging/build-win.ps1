<#
.SYNOPSIS
    Builds Obelisk Desktop for Windows x64, bundles Qt/FFmpeg/qrencode DLLs,
    produces a portable .zip, and (when Inno Setup 6 is installed) builds a
    Windows installer (-setup.exe).

.EXAMPLE
    .\desktop\obelisk\packaging\build-win.ps1
    .\desktop\obelisk\packaging\build-win.ps1 -QtDir "C:\Qt\6.7.2\msvc2019_64" -VcpkgRoot "C:\vcpkg"
#>
param(
    [string]$QtDir = $env:QT_DIR,
    [string]$VcpkgRoot = $env:VCPKG_ROOT,
    [string]$Version = "",
    [string]$BuildType = "Release",
    [switch]$SkipInstaller
)

$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$DesktopDir = (Resolve-Path (Join-Path $ScriptDir "..")).Path
$RepoRoot = (Resolve-Path (Join-Path $DesktopDir "..\..")).Path
$BuildDir = Join-Path $DesktopDir "build-win"
$DistDir = Join-Path $RepoRoot "dist"

# --- Resolve version from CMakeLists.txt -------------------------------
if ([string]::IsNullOrWhiteSpace($Version)) {
    $CMakeText = Get-Content (Join-Path $DesktopDir "CMakeLists.txt") -Raw
    if ($CMakeText -match "project\(\s*obelisk\s+VERSION\s+([^\s\)]+)") {
        $Version = $Matches[1]
    } else {
        $Version = "0.1.0"
    }
}

# --- Auto-detect CMake, Qt6, and vcpkg ---------------------------------
if (-not (Get-Command cmake -ErrorAction SilentlyContinue)) {
    throw "cmake not found in PATH. Install CMake 3.21+ and retry."
}

if ([string]::IsNullOrWhiteSpace($QtDir)) {
    $QtCandidate = Get-ChildItem -Path "C:\Qt\6.*\msvc*_64" -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending |
        Select-Object -First 1
    if ($QtCandidate) {
        $QtDir = $QtCandidate.FullName
    }
}
if ([string]::IsNullOrWhiteSpace($QtDir) -or -not (Test-Path (Join-Path $QtDir "bin\windeployqt.exe"))) {
    throw "Qt 6 MSVC kit not found. Pass -QtDir 'C:\Qt\6.x.y\msvc2022_64' or set QT_DIR."
}

if ([string]::IsNullOrWhiteSpace($VcpkgRoot) -and (Test-Path "C:\vcpkg\scripts\buildsystems\vcpkg.cmake")) {
    $VcpkgRoot = "C:\vcpkg"
}

Write-Host "==> Configuring Obelisk $Version ($BuildType)..." -ForegroundColor Cyan
Write-Host "    QtDir:     $QtDir"
if ($VcpkgRoot) {
    Write-Host "    VcpkgRoot: $VcpkgRoot"
} else {
    Write-Warning "vcpkg not found. Make sure libqrencode (and optionally ffmpeg) are discoverable via CMAKE_PREFIX_PATH."
}

$CMakeArgs = @(
    "-S", $DesktopDir,
    "-B", $BuildDir,
    "-DCMAKE_PREFIX_PATH=$QtDir"
)
if ($VcpkgRoot -and (Test-Path (Join-Path $VcpkgRoot "scripts\buildsystems\vcpkg.cmake"))) {
    $CMakeArgs += "-DCMAKE_TOOLCHAIN_FILE=$(Join-Path $VcpkgRoot 'scripts\buildsystems\vcpkg.cmake')"
    $CMakeArgs += "-DVCPKG_TARGET_TRIPLET=x64-windows"
}

& cmake @CMakeArgs
if ($LASTEXITCODE -ne 0) { throw "CMake configure failed." }

Write-Host "==> Building Obelisk ($BuildType)..." -ForegroundColor Cyan
& cmake --build $BuildDir --config $BuildType --target obelisk
if ($LASTEXITCODE -ne 0) { throw "CMake build failed." }

# Find built obelisk.exe (handles both multi-config Release/ and single-config output)
$ExePath = @(
    (Join-Path $BuildDir "$BuildType\obelisk.exe"),
    (Join-Path $BuildDir "obelisk.exe")
) | Where-Object { Test-Path $_ } | Select-Object -First 1

if (-not $ExePath) {
    throw "Built obelisk.exe not found under $BuildDir."
}

$ExeDir = Split-Path -Parent $ExePath
$StageDir = Join-Path $DistDir "obelisk-$Version-windows-x64"
$ZipPath = Join-Path $DistDir "obelisk-$Version-windows-x64-portable.zip"

Write-Host "==> Staging portable bundle in $StageDir..." -ForegroundColor Cyan
if (Test-Path $StageDir) { Remove-Item $StageDir -Recurse -Force }
New-Item -ItemType Directory -Path $StageDir -Force | Out-Null

Copy-Item $ExePath (Join-Path $StageDir "obelisk.exe") -Force
# Copy any DLLs already placed next to obelisk.exe (e.g. vcpkg applocal)
Get-ChildItem -Path $ExeDir -Filter "*.dll" -ErrorAction SilentlyContinue | ForEach-Object {
    Copy-Item $_.FullName $StageDir -Force
}

Write-Host "==> Running windeployqt..." -ForegroundColor Cyan
& (Join-Path $QtDir "bin\windeployqt.exe") `
    --qmldir (Join-Path $DesktopDir "qml") `
    --release `
    --no-translations `
    --compiler-runtime `
    (Join-Path $StageDir "obelisk.exe")
if ($LASTEXITCODE -ne 0) { throw "windeployqt failed." }

# Ensure FFmpeg & libqrencode runtime DLLs are bundled if installed via vcpkg
if ($VcpkgRoot) {
    $VcpkgBin = Join-Path $VcpkgRoot "installed\x64-windows\bin"
    if (Test-Path $VcpkgBin) {
        $Patterns = @("avcodec*.dll", "avutil*.dll", "swscale*.dll", "swresample*.dll", "qrencode*.dll")
        foreach ($Pat in $Patterns) {
            Get-ChildItem -Path $VcpkgBin -Filter $Pat -ErrorAction SilentlyContinue | ForEach-Object {
                $Dest = Join-Path $StageDir $_.Name
                if (-not (Test-Path $Dest)) {
                    Copy-Item $_.FullName $Dest -Force
                }
            }
        }
    }
}

Write-Host "==> Creating portable archive $ZipPath..." -ForegroundColor Cyan
New-Item -ItemType Directory -Path $DistDir -Force | Out-Null
if (Test-Path $ZipPath) { Remove-Item $ZipPath -Force }
Compress-Archive -Path (Join-Path $StageDir "*") -DestinationPath $ZipPath -Force

# --- Optional Inno Setup installer (.exe) ------------------------------
if (-not $SkipInstaller) {
    $Iscc = (Get-Command iscc.exe -ErrorAction SilentlyContinue).Source
    if (-not $Iscc) {
        $IsccCandidates = @(
            "${env:ProgramFiles(x86)}\Inno Setup 6\ISCC.exe",
            "${env:ProgramFiles}\Inno Setup 6\ISCC.exe"
        )
        $Iscc = $IsccCandidates | Where-Object { Test-Path $_ } | Select-Object -First 1
    }

    if ($Iscc) {
        Write-Host "==> Building Inno Setup installer..." -ForegroundColor Cyan
        & $Iscc `
            "/DAppVersion=$Version" `
            "/DStageDir=$StageDir" `
            "/DOutputDir=$DistDir" `
            (Join-Path $ScriptDir "obelisk.iss")
        if ($LASTEXITCODE -ne 0) { throw "Inno Setup compilation failed." }
        $SetupPath = Join-Path $DistDir "obelisk-$Version-windows-x64-setup.exe"
        Write-Host "==> Installer ready: $SetupPath" -ForegroundColor Green
    } else {
        Write-Warning "Inno Setup 6 (iscc.exe) not found — skipped installer .exe."
        Write-Host "    Install Inno Setup 6 (https://jrsoftware.org/isinfo.php) and re-run to produce obelisk-$Version-windows-x64-setup.exe."
    }
}

Write-Host ""
Write-Host "==> Portable folder: $StageDir" -ForegroundColor Green
Write-Host "==> Portable zip:    $ZipPath" -ForegroundColor Green
