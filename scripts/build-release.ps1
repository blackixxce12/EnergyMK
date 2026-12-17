# One-command release build:
#   1. compiles the Rust core for arm64-v8a + armeabi-v7a;
#   2. builds minified release APKs split by ABI (arm64-v8a, armeabi-v7a) plus
#      a universal APK containing both ABIs (R8 + resource shrinking);
#   3. copies the APKs to dist\EnergyMK-<version>-<abi>.apk and verifies
#      16 KB zip alignment and (when signed) the APK signature.
#
# Environment:
#   JAVA_HOME      JDK 21 (required)
#   ANDROID_HOME   Android SDK (required; e.g. %LOCALAPPDATA%\Android\Sdk)
#   ANDROID_NDK_HOME (optional; defaults to <SDK>\ndk\30.0.16248370)
#
# Signing: if keystore.properties + the keystore file exist in the project root
# the release APKs are signed with that key; otherwise unsigned release APKs
# are produced (useful for public clones).

param(
    [switch]$SkipRust
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Path $PSScriptRoot -Parent
if (-not $env:ANDROID_HOME) {
    throw "ANDROID_HOME is not set. Point it to your Android SDK installation."
}
$buildTools = Join-Path $env:ANDROID_HOME "build-tools\37.0.0"

if (-not $SkipRust) {
    & (Join-Path $PSScriptRoot "build-rust.ps1")
    if ($LASTEXITCODE -ne 0) { throw "Rust build failed" }
}

Push-Location $root
try {
    if (-not $env:JAVA_HOME) { throw "JAVA_HOME is not set (JDK 21 required)." }
    & (Join-Path $root "gradlew.bat") :app:assembleRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw "Gradle release build failed" }

    $outDir = Join-Path $root "app\build\outputs\apk\release"
    $meta = Get-Content (Join-Path $outDir "output-metadata.json") -Raw | ConvertFrom-Json
    $version = $meta.elements[0].versionName
    $dist = Join-Path $root "dist"
    New-Item -ItemType Directory -Force -Path $dist | Out-Null

    $zipalign = Join-Path $buildTools "zipalign.exe"
    $apksigner = Join-Path $buildTools "apksigner.bat"

    foreach ($element in $meta.elements) {
        $fileName = $element.outputFile
        $apk = Join-Path $outDir $fileName
        if (-not (Test-Path -LiteralPath $apk)) { throw "APK not found: $apk" }
        $abi = if ($fileName -match "arm64-v8a") {
            "arm64-v8a"
        } elseif ($fileName -match "armeabi-v7a") {
            "armeabi-v7a"
        } elseif ($fileName -match "universal") {
            "universal"
        } else {
            throw "Unrecognised split APK name: $fileName"
        }
        $target = Join-Path $dist "EnergyMK-$version-$abi.apk"
        Copy-Item -LiteralPath $apk -Destination $target -Force

        Write-Host "Verifying 16 KB zip alignment: $abi ..."
        & $zipalign -c -P 16 4 $target
        if ($LASTEXITCODE -ne 0) { throw "zipalign -P 16 verification failed for $abi" }

        if (Test-Path -LiteralPath $apksigner) {
            & $apksigner verify --verbose $target | Out-Null
            if ($LASTEXITCODE -eq 0) {
                Write-Host "Signature verified: $abi"
            } elseif ((Test-Path (Join-Path $root "keystore.properties"))) {
                throw "apksigner verification failed for signed APK $abi"
            } else {
                Write-Host "APK is unsigned (no keystore.properties): $abi"
            }
        }

        $item = Get-Item -LiteralPath $target
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $target).Hash.ToLowerInvariant()
        Write-Host ("APK ready: {0} ({1} bytes, SHA-256 {2})" -f $item.FullName, $item.Length, $hash)
    }
    if ($meta.elements.Count -ne 3) {
        throw "Expected 3 split APKs (arm64-v8a, armeabi-v7a, universal), got $($meta.elements.Count)"
    }
}
finally {
    Pop-Location
}
