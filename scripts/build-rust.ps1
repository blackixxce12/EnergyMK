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

if (-not $env:ANDROID_HOME) {
    throw "ANDROID_HOME is not set. Point it to your Android SDK installation."
}
if (-not $env:ANDROID_NDK_HOME) {
    $candidate = Join-Path $env:ANDROID_HOME "ndk\30.0.16248370"
    if (-not (Test-Path -LiteralPath $candidate)) {
        throw "NDK 30.0.16248370 not found at $candidate. Set ANDROID_NDK_HOME."
    }
    $env:ANDROID_NDK_HOME = $candidate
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
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$encodedFlags = @(
    "-C", "link-arg=-Wl,-z,max-page-size=16384",
    "-C", "link-arg=-Wl,-z,common-page-size=16384",
    "--remap-path-prefix=$userHome=/home",
    "--remap-path-prefix=$cargoHome=/cargo",
    "--remap-path-prefix=$projectRoot=/project"
) -join ([string][char]0x1F)
$previousEncodedFlags = $env:CARGO_ENCODED_RUSTFLAGS
$env:CARGO_ENCODED_RUSTFLAGS = $encodedFlags

Push-Location $crate
try {
    foreach ($target in $targets) {
        Write-Host "Building libenergy_core.so for $target (API $Platform)..."
        # Cargo writes progress to stderr; Windows PowerShell 5.1 with
        # ErrorActionPreference=Stop would treat that as a terminating error if
        # the caller redirects streams, so relax it just for the native call.
        $previousPreference = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        try {
            & cargo ndk -t $target -P $Platform -o $outDir build --release --lib
            $cargoExit = $LASTEXITCODE
        }
        finally {
            $ErrorActionPreference = $previousPreference
        }
        if ($cargoExit -ne 0) { throw "cargo ndk failed for $target" }
    }
}
finally {
    Pop-Location
    $env:CARGO_ENCODED_RUSTFLAGS = $previousEncodedFlags
}

Get-ChildItem -Path $outDir -Recurse -Filter "libenergy_core.so" |
    Select-Object FullName, Length |
    Format-Table -AutoSize
