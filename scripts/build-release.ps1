# One-command release build:
#   1. compiles the Rust core for arm64-v8a + armeabi-v7a;
#   2. builds minified release APKs split by ABI (arm64-v8a, armeabi-v7a) plus
#      a universal APK containing both ABIs (R8 + resource shrinking);
#   3. validates every APK (package/version/ABIs, 16 KB ZIP and ELF alignment,
#      native version marker, signature certificate) and only then copies it
#      to dist\EnergyMK-<version>-<abi>.apk.
#
# Environment:
#   JAVA_HOME        JDK 21 (required)
#   ANDROID_HOME     Android SDK (required; e.g. %LOCALAPPDATA%\Android\Sdk)
#   ANDROID_NDK_HOME (optional; defaults to <SDK>\ndk\30.0.16248370)
#
# Signing: if keystore.properties + the keystore file exist in the project root
# the release APKs must be signed with the expected release certificate;
# otherwise unsigned release APKs are produced (useful for public clones).

param(
    [switch]$SkipRust
)

$ErrorActionPreference = "Stop"
$EXPECTED_PACKAGE = "ua.mk.energy.app"
$EXPECTED_VERSION_CODE = 5
$EXPECTED_VERSION_NAME = "1.3.0"
# SHA-256 of the pkcs7 signing certificate for the Energy MK release key.
$EXPECTED_CERT_SHA256 = "59de268a283d7a31990a30a45ccc79909ac5601cd5a5f140664ec1a34f8d405d"
$EXPECTED_ABIS = @("arm64-v8a", "armeabi-v7a")

function Invoke-NativeCapture {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @()
    )
    # Windows PowerShell 5.1 with ErrorActionPreference=Stop can turn native
    # stderr output into terminating errors when streams are redirected, so
    # relax it strictly around the native invocation.
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $lines = @(& $FilePath @Arguments 2>&1 | ForEach-Object { $_.ToString() })
        $exitCode = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previousPreference
    }
    return [pscustomobject]@{ ExitCode = $exitCode; Lines = $lines }
}

function Invoke-Native {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @(),
        [string]$FailureMessage = "",
        [switch]$Quiet,
        [switch]$AllowFailure
    )
    $result = Invoke-NativeCapture -FilePath $FilePath -Arguments $Arguments
    if (-not $AllowFailure -and $result.ExitCode -ne 0) {
        if ($FailureMessage) { throw $FailureMessage }
        throw "$FilePath failed with exit code $($result.ExitCode)"
    }
    if (-not $Quiet) {
        foreach ($line in $result.Lines) {
            Write-Host $line
        }
    }
    return $result.ExitCode
}

function Get-GitHeadRevision {
    param([Parameter(Mandatory = $true)][string]$Root)
    if (-not (Test-Path -LiteralPath (Join-Path $Root ".git"))) { return $null }
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) { return $null }
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = @(& git -C $Root rev-parse HEAD 2>$null)
        $code = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previousPreference
    }
    if ($code -ne 0 -or $out.Count -eq 0) { return $null }
    return $out[0].ToString().Trim()
}

function Assert-CleanGitWorktree {
    param(
        [Parameter(Mandatory = $true)][string]$Root,
        [string]$Stage = "before build-release.ps1"
    )
    if (-not (Test-Path -LiteralPath (Join-Path $Root ".git"))) { return }
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) { return }
    $previousPreference = $ErrorActionPreference
    $ErrorActionPreference = "continue"
    try {
        $dirty = @(& git -C $Root status --porcelain 2>$null)
        $code = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previousPreference
    }
    if ($code -ne 0) { throw "git status failed; cannot verify release provenance." }
    if ($dirty.Count -gt 0) {
        throw "Git working tree is dirty $Stage. Commit all source, native libraries and documentation changes before release so the APK contains exactly the committed tree."
    }
}

function Assert-ApkVcsRevision {
    param(
        [Parameter(Mandatory = $true)][string]$Apk,
        [string]$ExpectedRevision
    )
    if ([string]::IsNullOrWhiteSpace($ExpectedRevision)) { return }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Apk)
    try {
        $entry = $zip.GetEntry("META-INF/version-control-info.textproto")
        if ($null -eq $entry) {
            throw "Missing META-INF/version-control-info.textproto in $Apk; cannot verify release revision."
        }
        $reader = New-Object System.IO.StreamReader($entry.Open())
        try {
            $text = $reader.ReadToEnd()
        }
        finally {
            $reader.Dispose()
        }
    }
    finally {
        $zip.Dispose()
    }
    if ($text -notmatch 'revision:\s*"([0-9a-fA-F]+)"') {
        throw "Unable to parse the embedded VCS revision in $Apk"
    }
    $actualRevision = $Matches[1].ToLowerInvariant()
    if ($actualRevision -ne $ExpectedRevision.ToLowerInvariant()) {
        throw "APK $Apk embeds revision $actualRevision but HEAD is $ExpectedRevision; rebuild from the committed tree."
    }
}

function Assert-ElfAlignment {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$ReadElf,
        [Parameter(Mandatory = $true)][string]$Label
    )
    $result = Invoke-NativeCapture -FilePath $ReadElf -Arguments @("-lW", $Path)
    if ($result.ExitCode -ne 0) {
        throw "llvm-readelf failed for $Label (exit code $($result.ExitCode))"
    }
    $loadLines = @($result.Lines | Where-Object { $_ -match '^\s*LOAD\s+' })
    if ($loadLines.Count -eq 0) {
        throw "No PT_LOAD segments found in $Label"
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
            throw "PT_LOAD p_align ($alignToken) is less than 0x4000 in $Label"
        }
    }
}

function Assert-ApkNativeLibs {
    param(
        [Parameter(Mandatory = $true)][string]$Apk,
        [Parameter(Mandatory = $true)][string]$ExpectedAbi,
        [Parameter(Mandatory = $true)][string]$Version,
        [Parameter(Mandatory = $true)][string]$ReadElf,
        [Parameter(Mandatory = $true)][string]$TempRoot
    )
    $expectedAbis = if ($ExpectedAbi -eq "universal") { $EXPECTED_ABIS } else { @($ExpectedAbi) }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $tmp = Join-Path $TempRoot ("apkcheck-" + [guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    try {
        $foundAbis = @{}
        $zip = [System.IO.Compression.ZipFile]::OpenRead($Apk)
        try {
            foreach ($entry in $zip.Entries) {
                if (-not $entry.FullName.StartsWith("lib/")) { continue }
                if ($entry.FullName.EndsWith("/")) { continue }
                if ($entry.FullName -match '^lib/([^/]+)/(.+)$') {
                    $abiDir = $Matches[1]
                    $rel = $Matches[2]
                    if ($abiDir -notin $EXPECTED_ABIS) {
                        throw "Unexpected native ABI directory '$abiDir' in $Apk"
                    }
                    $foundAbis[$abiDir] = $true
                    $dest = Join-Path (Join-Path $tmp $abiDir) ($rel -replace '/', '\')
                    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dest) | Out-Null
                    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dest, $true)
                } else {
                    throw "Unexpected native lib entry '$($entry.FullName)' in $Apk"
                }
            }
        }
        finally {
            $zip.Dispose()
        }
        foreach ($abi in $expectedAbis) {
            if (-not $foundAbis.ContainsKey($abi)) {
                throw "Missing native ABI '$abi' in $Apk"
            }
        }
        foreach ($abi in $foundAbis.Keys) {
            if ($abi -notin $expectedAbis) {
                throw "Unexpected native ABI '$abi' in $Apk"
            }
        }
        foreach ($abi in $expectedAbis) {
            $coreSo = Join-Path (Join-Path $tmp $abi) "libenergy_core.so"
            if (-not (Test-Path -LiteralPath $coreSo -PathType Leaf)) {
                throw "libenergy_core.so missing for $abi in $Apk"
            }
            $ascii = [System.Text.Encoding]::ASCII.GetString([System.IO.File]::ReadAllBytes($coreSo))
            $marker = "EnergyMK/$Version"
            if (-not $ascii.Contains($marker)) {
                throw "libenergy_core.so for $abi in $Apk does not contain version marker '$marker'"
            }
        }
        $soFiles = @(Get-ChildItem -LiteralPath $tmp -Recurse -File -Filter "*.so")
        if ($soFiles.Count -eq 0) {
            throw "No native libraries extracted from $Apk"
        }
        foreach ($so in $soFiles) {
            $label = $so.FullName.Substring($tmp.Length + 1) + " in $Apk"
            Assert-ElfAlignment -Path $so.FullName -ReadElf $ReadElf -Label $label
        }
    }
    finally {
        Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }
}

$root = Split-Path -Path $PSScriptRoot -Parent
if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME) -or -not (Test-Path -LiteralPath $env:ANDROID_HOME -PathType Container)) {
    throw "ANDROID_HOME is not set or does not exist. Point it to your Android SDK installation."
}
$buildTools = Join-Path $env:ANDROID_HOME "build-tools\37.0.0"

$ndkHome = $env:ANDROID_NDK_HOME
if ([string]::IsNullOrWhiteSpace($ndkHome)) {
    $ndkHome = Join-Path $env:ANDROID_HOME "ndk\30.0.16248370"
}
if (-not (Test-Path -LiteralPath $ndkHome -PathType Container)) {
    throw "Android NDK not found at '$ndkHome'. Set ANDROID_NDK_HOME or install NDK 30.0.16248370."
}
$readelf = $null
$prebuiltRoot = Join-Path $ndkHome "toolchains\llvm\prebuilt"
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
    throw "llvm-readelf not found under $prebuiltRoot; cannot verify 16 KB ELF alignment."
}

# Match Gradle's hasReleaseKeystore check: keystore.properties must exist and
# point to an existing storeFile.
$hasReleaseKeystore = $false
$keystorePropsPath = Join-Path $root "keystore.properties"
if (Test-Path -LiteralPath $keystorePropsPath -PathType Leaf) {
    $props = @{}
    foreach ($rawLine in (Get-Content -LiteralPath $keystorePropsPath)) {
        $line = $rawLine.Trim()
        if (-not $line -or $line.StartsWith("#") -or $line.StartsWith("!")) { continue }
        $sep = $line.IndexOfAny([char[]]@('=', ':'))
        if ($sep -lt 0) { continue }
        $key = $line.Substring(0, $sep).Trim()
        $val = $line.Substring($sep + 1).Trim().Replace('\\', '\').Replace('\:', ':').Replace('\=', '=')
        $props[$key] = $val
    }
    $storeFile = $props["storeFile"]
    if (-not [string]::IsNullOrWhiteSpace($storeFile)) {
        $storePath = if ([System.IO.Path]::IsPathRooted($storeFile)) {
            $storeFile
        } else {
            Join-Path $root $storeFile
        }
        if (Test-Path -LiteralPath $storePath -PathType Leaf) {
            $hasReleaseKeystore = $true
        }
    }
}

Assert-CleanGitWorktree -Root $root
$headRevision = Get-GitHeadRevision -Root $root

if (-not $SkipRust) {
    & (Join-Path $PSScriptRoot "build-rust.ps1")
    if ($LASTEXITCODE -ne 0) { throw "Rust build failed" }
    # build-rust.ps1 writes into tracked app/src/main/jniLibs. Re-check that
    # rebuilding did not change tracked bytes (different toolchain/stale .so):
    # publishing is allowed only when the committed native libraries are exactly
    # what the clean tree builds.
    Assert-CleanGitWorktree -Root $root -Stage "after rebuilding Rust native libraries (tracked libenergy_core.so bytes differ from the committed files)"
}

Push-Location -LiteralPath $root
try {
    if (-not $env:JAVA_HOME) { throw "JAVA_HOME is not set (JDK 21 required)." }
    Invoke-Native -FilePath (Join-Path $root "gradlew.bat") `
        -Arguments @(":app:assembleRelease", "--console=plain", "--no-configuration-cache") `
        -FailureMessage "Gradle release build failed" | Out-Null

    $outDir = Join-Path $root "app\build\outputs\apk\release"
    $meta = Get-Content -LiteralPath (Join-Path $outDir "output-metadata.json") -Raw | ConvertFrom-Json
    $elements = @($meta.elements)
    if ($elements.Count -ne 3) {
        throw "Expected 3 split APKs (arm64-v8a, armeabi-v7a, universal), got $($elements.Count)"
    }
    $version = [string]$elements[0].versionName
    $versionCode = [int]$elements[0].versionCode
    if ([string]::IsNullOrWhiteSpace($version) -or $versionCode -le 0) {
        throw "Invalid version metadata in output-metadata.json"
    }
    if ($versionCode -ne $EXPECTED_VERSION_CODE -or $version -ne $EXPECTED_VERSION_NAME) {
        throw "Unexpected release version $version ($versionCode); release gates expect $EXPECTED_VERSION_NAME ($EXPECTED_VERSION_CODE)."
    }
    foreach ($element in $elements) {
        if ([string]$element.versionName -ne $version -or [int]$element.versionCode -ne $versionCode) {
            throw "Inconsistent version metadata between split APKs in output-metadata.json"
        }
    }
    Assert-CleanGitWorktree -Root $root -Stage "after Gradle release build (tracked files changed during the build)"
    $dist = Join-Path $root "dist"
    New-Item -ItemType Directory -Force -Path $dist | Out-Null

    $zipalign = Join-Path $buildTools "zipalign.exe"
    $apksigner = Join-Path $buildTools "apksigner.bat"
    $aapt2 = Join-Path $buildTools "aapt2.exe"
    if (-not (Test-Path -LiteralPath $zipalign -PathType Leaf)) {
        throw "zipalign not found at $zipalign"
    }
    if (-not (Test-Path -LiteralPath $aapt2 -PathType Leaf)) {
        throw "aapt2 not found at $aapt2"
    }
    if ($hasReleaseKeystore -and -not (Test-Path -LiteralPath $apksigner -PathType Leaf)) {
        throw "apksigner not found at $apksigner; cannot verify signed APK"
    }

    $tempRoot = [System.IO.Path]::GetTempPath()
    $seenAbis = @{}
    foreach ($element in $elements) {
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
        if ($seenAbis.ContainsKey($abi)) { throw "Duplicate split APK for $abi" }
        $seenAbis[$abi] = $true
        $target = Join-Path $dist "EnergyMK-$version-$abi.apk"
        # Remove any previous artifact for this split so a failed build cannot
        # leave a stale APK in dist.
        if (Test-Path -LiteralPath $target) {
            Remove-Item -LiteralPath $target -Force
        }

        Write-Host "Validating APK: $abi ..."
        $badgingResult = Invoke-NativeCapture -FilePath $aapt2 -Arguments @("dump", "badging", $apk)
        if ($badgingResult.ExitCode -ne 0) {
            throw "aapt2 dump badging failed for $abi (exit code $($badgingResult.ExitCode))"
        }
        $badgingText = $badgingResult.Lines -join "`n"
        if ($badgingText -notmatch "package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'") {
            throw "Unable to parse package metadata from aapt2 badging for $abi"
        }
        $actualPackage = $Matches[1]
        $actualCode = [int]$Matches[2]
        $actualName = $Matches[3]
        if ($actualPackage -ne $EXPECTED_PACKAGE) {
            throw "Unexpected package name '$actualPackage' in $apk (expected '$EXPECTED_PACKAGE')"
        }
        if ($actualCode -ne $versionCode -or $actualName -ne $version) {
            throw "Version mismatch in $apk : got $actualName ($actualCode), expected $version ($versionCode)"
        }
        if ($badgingText -match 'application-debuggable') {
            throw "Release APK $apk is marked debuggable"
        }
        $nativeLine = @($badgingResult.Lines | Where-Object { $_ -like 'native-code:*' } | Select-Object -First 1)
        if ($nativeLine.Count -eq 0) {
            throw "No native-code metadata found in $apk"
        }
        $nativeAbis = if ($abi -eq "universal") { $EXPECTED_ABIS } else { @($abi) }
        foreach ($expectedNativeAbi in $nativeAbis) {
            if (-not $nativeLine[0].Contains("'$expectedNativeAbi'")) {
                throw "APK $apk does not advertise native ABI '$expectedNativeAbi': $($nativeLine[0])"
            }
        }
        Assert-ApkVcsRevision -Apk $apk -ExpectedRevision $headRevision
        Assert-ApkNativeLibs -Apk $apk -ExpectedAbi $abi -Version $version -ReadElf $readelf -TempRoot $tempRoot

        Write-Host "Verifying 16 KB zip alignment: $abi ..."
        Invoke-Native -FilePath $zipalign `
            -Arguments @("-c", "-P", "16", "4", $apk) `
            -FailureMessage "zipalign -P 16 verification failed for $abi" | Out-Null

        if (Test-Path -LiteralPath $apksigner -PathType Leaf) {
            $signResult = Invoke-NativeCapture -FilePath $apksigner `
                -Arguments @("verify", "--verbose", "--print-certs", $apk)
            if ($signResult.ExitCode -eq 0) {
                if (-not $hasReleaseKeystore) {
                    Write-Host "APK is signed (no release keystore configured for comparison): $abi"
                } else {
                    $certLine = @($signResult.Lines | Where-Object {
                        $_ -match 'certificate SHA-256 digest:\s*([0-9a-fA-F]{64})'
                    }) | Select-Object -First 1
                    if (-not $certLine) {
                        throw "Unable to read signer certificate digest for $abi"
                    }
                    $null = $certLine -match 'certificate SHA-256 digest:\s*([0-9a-fA-F]{64})'
                    $certDigest = $Matches[1].ToLowerInvariant()
                    if ($certDigest -ne $EXPECTED_CERT_SHA256) {
                        throw "Unexpected signer certificate for $abi : $certDigest (expected $EXPECTED_CERT_SHA256)"
                    }
                    Write-Host "Signature and certificate verified: $abi"
                }
            } elseif ($hasReleaseKeystore) {
                throw "apksigner verification failed for signed APK $abi"
            } else {
                Write-Host "APK is unsigned (no release keystore configured): $abi"
            }
        } elseif ($hasReleaseKeystore) {
            throw "apksigner not found at $apksigner; cannot verify signed APK $abi"
        } else {
            Write-Warning "apksigner not found at $apksigner; skipping signature verification for unsigned APK $abi"
        }

        # Every gate passed; publish the artifact to dist only now.
        Copy-Item -LiteralPath $apk -Destination $target -Force
        $item = Get-Item -LiteralPath $target
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $target).Hash.ToLowerInvariant()
        Write-Host ("APK ready: {0} ({1} bytes, SHA-256 {2})" -f $item.FullName, $item.Length, $hash)
    }
    if ($seenAbis.Count -ne 3 -or
        -not $seenAbis.ContainsKey("arm64-v8a") -or
        -not $seenAbis.ContainsKey("armeabi-v7a") -or
        -not $seenAbis.ContainsKey("universal")) {
        throw "Expected exactly three split APKs (arm64-v8a, armeabi-v7a, universal)"
    }
}
finally {
    Pop-Location
}
