# Builds the Rust core (libenergy_core.so) for Android ARM ABIs and copies the
# libraries into app/src/main/jniLibs/<abi>/.
#
# Requirements:
#   - Rust toolchain with targets aarch64-linux-android and armv7-linux-androideabi
#   - cargo-ndk (`cargo install cargo-ndk --locked`)
#   - Android NDK 30.0.16248370 (override with ANDROID_NDK_HOME)

param(
    [ValidateSet("all", "arm64-v8a", "armeabi-v7a")]
    [string]$Abi = "all",
    [int]$Platform = 26
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Path $PSScriptRoot -Parent
$crate = Join-Path $root "rust\energy-core"
$outDir = Join-Path $root "app\src\main\jniLibs"

if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME) -or -not (Test-Path -LiteralPath $env:ANDROID_HOME -PathType Container)) {
    throw "ANDROID_HOME is not set or does not exist. Point it to your Android SDK installation."
}
if ($null -eq $env:ANDROID_NDK_HOME -or $env:ANDROID_NDK_HOME.Length -eq 0) {
    $candidate = Join-Path $env:ANDROID_HOME "ndk\30.0.16248370"
    if (-not (Test-Path -LiteralPath $candidate -PathType Container)) {
        throw "NDK 30.0.16248370 not found at $candidate. Set ANDROID_NDK_HOME."
    }
    $env:ANDROID_NDK_HOME = $candidate
} elseif ([string]::IsNullOrWhiteSpace($env:ANDROID_NDK_HOME) -or -not (Test-Path -LiteralPath $env:ANDROID_NDK_HOME -PathType Container)) {
    throw "ANDROID_NDK_HOME must be a non-empty path to an existing directory: '$($env:ANDROID_NDK_HOME)'"
}

$targets = switch ($Abi) {
    "all" { @("arm64-v8a", "armeabi-v7a") }
    default { @($Abi) }
}

# Build flags: 16 KB ELF page alignment plus path remapping so the resulting
# .so files (and release APKs) never embed the build machine's local Windows
# user path from Rust panic-location strings. Cargo reads the unit-separated
# CARGO_ENCODED_RUSTFLAGS variable, which keeps paths with spaces intact.
$userHome = $env:USERPROFILE
$cargoHome = if ($env:CARGO_HOME) { $env:CARGO_HOME } else { Join-Path $userHome ".cargo" }
$projectRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..")).Path
$encodedFlags = @(
    "-C", "link-arg=-Wl,-z,max-page-size=16384",
    "-C", "link-arg=-Wl,-z,common-page-size=16384",
    "--remap-path-prefix=$userHome=/home",
    "--remap-path-prefix=$cargoHome=/cargo",
    "--remap-path-prefix=$projectRoot=/project"
) -join ([string][char]0x1F)
$previousEncodedFlags = $env:CARGO_ENCODED_RUSTFLAGS

Push-Location -LiteralPath $crate
try {
    $env:CARGO_ENCODED_RUSTFLAGS = $encodedFlags
    foreach ($target in $targets) {
        Write-Host "Building libenergy_core.so for $target (API $Platform)..."
        # Cargo writes progress to stderr; Windows PowerShell 5.1 with
        # ErrorActionPreference=Stop would treat that as a terminating error if
        # the caller redirects streams, so relax it just for the native call.
        $previousPreference = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            & cargo ndk -t $target -P $Platform -o $outDir build --release --locked --lib
            $cargoExit = $LASTEXITCODE
        }
        finally {
            $ErrorActionPreference = $previousPreference
        }
        if ($cargoExit -ne 0) { throw "cargo ndk failed for $target" }
    }
}
finally {
    $env:CARGO_ENCODED_RUSTFLAGS = $previousEncodedFlags
    Pop-Location
}

$readelf = $null
$prebuiltRoot = Join-Path $env:ANDROID_NDK_HOME "toolchains\llvm\prebuilt"
if (Test-Path -LiteralPath $prebuiltRoot -PathType Container) {
    foreach ($hostDir in (Get-ChildItem -LiteralPath $prebuiltRoot -Directory)) {
        foreach ($name in @("llvm-readelf.exe", "llvm-readelf")) {
            $candidate = Join-Path (Join-Path $hostDir.FullName "bin") $name
            if (Test-Path -LiteralPath $candidate -PathType Leaf) {
                $readelf = $candidate
                break
            }
        }
        if ($readelf) { break }
    }
}

if (-not $readelf) {
    throw "llvm-readelf not found under $prebuiltRoot; cannot verify 16 KB ELF alignment. Set ANDROID_NDK_HOME to a complete NDK."
}
foreach ($target in $targets) {
    $soPath = Join-Path (Join-Path $outDir $target) "libenergy_core.so"
    if (-not (Test-Path -LiteralPath $soPath -PathType Leaf)) {
        throw "Expected built library not found: $soPath"
    }
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $phOutput = & $readelf -lW $soPath
        $readelfExit = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previousPreference
    }
    if ($readelfExit -ne 0) {
        throw "llvm-readelf failed for $soPath (exit code $readelfExit)"
    }
    $loadLines = @($phOutput | Where-Object { $_ -match '^\s*LOAD\s+' })
    if ($loadLines.Count -eq 0) {
        throw "No PT_LOAD segments found in $soPath"
    }
    foreach ($line in $loadLines) {
        $parts = $line.Trim() -split '\s+'
        $alignToken = $parts[-1]
        $align = if ($alignToken -match '^0[xX]') {
            [Convert]::ToInt64($alignToken.Substring(2), 16)
        } else {
            [Convert]::ToInt64($alignToken)
        }
        if ($align -lt 0x4000) {
            throw "PT_LOAD p_align ($alignToken) is less than 0x4000 in $soPath"
        }
    }
    Write-Host "Verified 16 KB PT_LOAD alignment: $target"
}

Get-ChildItem -LiteralPath $outDir -Recurse -Filter "libenergy_core.so" |
    Select-Object FullName, Length |
    Format-Table -AutoSize
