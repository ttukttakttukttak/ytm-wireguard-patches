param(
    [string]$MorpheTag = "v2.8.0",
    [string]$BundleName = "YTM WireGuard Patches",
    [string]$OutputVersion = ""
)

$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$WorkDir = Join-Path $RootDir "work"
$DistDir = Join-Path $RootDir "dist"

Write-Host "==> Building all-in-one bundle (base=$MorpheTag, name=$BundleName)"

# 1. Test and build Go userspace WireGuard proxy for all 4 ABIs
Push-Location (Join-Path $RootDir "native-wgproxy")
try {
    go test -v ./...
    if ($LASTEXITCODE -ne 0) { throw "go test failed" }
    & .\build-android.ps1
    if ($LASTEXITCODE -ne 0) { throw "build-android.ps1 failed" }
} finally {
    Pop-Location
}

# 2. Clone official MorpheApp/morphe-patches at $MorpheTag
New-Item -ItemType Directory -Force -Path $WorkDir, $DistDir | Out-Null
$MpDir = Join-Path $WorkDir "morphe-patches"
if (Test-Path $MpDir) { Remove-Item -Recurse -Force $MpDir }
git clone --depth 1 --branch $MorpheTag https://github.com/MorpheApp/morphe-patches.git $MpDir
if ($LASTEXITCODE -ne 0) { throw "git clone morphe-patches failed" }

if (Test-Path (Join-Path $RootDir "local.properties")) {
    Copy-Item (Join-Path $RootDir "local.properties") (Join-Path $MpDir "local.properties") -Force
}

# 3. Check if upstream settings.gradle.kts still requires GitHub Packages (legacy < v2.8.0).
$SettingsContent = Get-Content (Join-Path $MpDir "settings.gradle.kts") -Raw
if ($SettingsContent -notmatch 'maven\.pkg\.github\.com/MorpheApp/registry') {
    Write-Host "==> Upstream uses Maven Central / Gradle Plugin Portal; removing stale local sibling clones..."
    foreach ($stale in @("morphe-patcher", "morphe-patches-library")) {
        $staleDir = Join-Path $WorkDir $stale
        if (Test-Path $staleDir) {
            Remove-Item -Recurse -Force $staleDir
        }
    }
} elseif (-not $env:GITHUB_TOKEN) {
    Write-Host "==> Legacy GitHub Packages detected and no GITHUB_TOKEN set; preparing local composite dependencies..."
    foreach ($repo in @("morphe-patches-gradle-plugin", "morphe-patcher", "morphe-patches-library", "quackjs-java")) {
        $dir = Join-Path $WorkDir $repo
        if (Test-Path $dir) {
            Remove-Item -Recurse -Force $dir
        }
        git clone --depth 1 "https://github.com/MorpheApp/$repo.git" $dir
        if ($LASTEXITCODE -ne 0) { throw "git clone $repo failed" }
        if (Test-Path (Join-Path $RootDir "local.properties")) {
            Copy-Item (Join-Path $RootDir "local.properties") (Join-Path $dir "local.properties") -Force
        }
    }

    foreach ($repo in @("morphe-patches-gradle-plugin", "morphe-patcher")) {
        $f = Join-Path $WorkDir "$repo\build.gradle.kts"
        $txt = Get-Content $f -Raw
        $txt = [regex]::Replace($txt, 'signing\s*\{[^}]*\}', 'signing { isRequired = false }', 'Singleline')
        Set-Content $f $txt -NoNewline
    }

    foreach ($rel in @("morphe-patches\settings.gradle.kts", "morphe-patches-library\settings.gradle.kts", "morphe-patcher\build.gradle.kts")) {
        $f = Join-Path $WorkDir $rel
        $txt = Get-Content $f -Raw
        $txt = [regex]::Replace($txt, '(?s)maven\s*\{[^{}]*maven\.pkg\.github\.com/MorpheApp/registry[^{}]*credentials\s*\{[^{}]*\}[^{}]*\}', '')
        Set-Content $f $txt -NoNewline
    }

    $spFile = Join-Path $WorkDir "morphe-patches-gradle-plugin\src\main\kotlin\app\morphe\patches\gradle\SettingsPlugin.kt"
    if (Test-Path $spFile) {
        $spTxt = Get-Content $spFile -Raw
        $spTxt = [regex]::Replace($spTxt, '(?s)maven\s*\{\s*repository\s*->[^{}]*maven\.pkg\.github\.com/MorpheApp/registry[^{}]*credentials\s*\{[^{}]*\}[^{}]*\}', '')
        Set-Content $spFile $spTxt -NoNewline
    }

    foreach ($step in @(
        @{ Dir = "morphe-patches-gradle-plugin"; Task = "publishToMavenLocal" },
        @{ Dir = "morphe-patcher";               Task = "publishToMavenLocal" },
        @{ Dir = "morphe-patches-library";       Task = "publishToMavenLocal" },
        @{ Dir = "quackjs-java";                 Task = ":core:publishToMavenLocal" }
    )) {
        Push-Location (Join-Path $WorkDir $step.Dir)
        try {
            & .\gradlew.bat $step.Task --no-daemon
            if ($LASTEXITCODE -ne 0) { throw "Failed $($step.Dir) $($step.Task)" }
        } finally {
            Pop-Location
        }
    }
    # Remove morphe-patches-library clone after publishing to mavenLocal so settings.gradle.kts
    # does not includeBuild() it with a mismatched Android Gradle Plugin version.
    Remove-Item -Recurse -Force (Join-Path $WorkDir "morphe-patches-library") -ErrorAction SilentlyContinue

    # Fetch prebuilt libass-jni .aar + .pom from public GitHub Releases if declared in libs.versions.toml
    $tomlPath = Join-Path $MpDir "gradle\libs.versions.toml"
    if (Test-Path $tomlPath) {
        $m = Select-String -Path $tomlPath -Pattern '^\s*libass-jni\s*=\s*"([^"]+)"' | Select-Object -First 1
        if ($m) {
            $libassVer = $m.Matches[0].Groups[1].Value
            $m2Dir = Join-Path $env:USERPROFILE ".m2\repository\app\morphe\libass-jni\$libassVer"
            $aarPath = Join-Path $m2Dir "libass-jni-$libassVer.aar"
            $pomPath = Join-Path $m2Dir "libass-jni-$libassVer.pom"
            if (-not (Test-Path $aarPath) -or -not (Test-Path $pomPath)) {
                New-Item -ItemType Directory -Force -Path $m2Dir | Out-Null
                $baseUrl = "https://github.com/MorpheApp/libass-jni/releases/download/v$libassVer"
                Write-Host "==> Downloading app.morphe:libass-jni:$libassVer into local Maven repository..."
                Invoke-WebRequest -Uri "$baseUrl/libass-jni-$libassVer.aar" -OutFile $aarPath -UseBasicParsing
                Invoke-WebRequest -Uri "$baseUrl/libass-jni-$libassVer.pom" -OutFile $pomPath -UseBasicParsing
            }
        }
    }
}

# 4. Overlay WireGuard extension
$ExtDst = Join-Path $MpDir "extensions\wireguard"
New-Item -ItemType Directory -Force -Path (Join-Path $ExtDst "src\main\java\app\ytmwg\extension\ui") | Out-Null
Copy-Item (Join-Path $RootDir "extensions\wireguard\src\main\AndroidManifest.xml") (Join-Path $ExtDst "src\main\AndroidManifest.xml") -Force
Copy-Item (Join-Path $RootDir "extensions\wireguard\src\main\java\app\ytmwg\extension\*.java") (Join-Path $ExtDst "src\main\java\app\ytmwg\extension\") -Force
Copy-Item (Join-Path $RootDir "extensions\wireguard\src\main\java\app\ytmwg\extension\ui\*.java") (Join-Path $ExtDst "src\main\java\app\ytmwg\extension\ui\") -Force

@'
import com.android.build.api.dsl.ApplicationExtension

extension {
    name = "extensions/wireguard.mpe"
}

dependencies {
    compileOnly(project(":extensions:shared-youtube:stub"))
}

configure<ApplicationExtension> {
    namespace = "app.ytmwg.extension"
    defaultConfig {
        minSdk = 26
    }
}
'@ | Set-Content (Join-Path $ExtDst "build.gradle.kts") -NoNewline

$ProguardFile = Join-Path $MpDir "extensions\proguard-rules.pro"
$pgTxt = Get-Content $ProguardFile -Raw
if ($pgTxt -notmatch 'app\.ytmwg\.\*\*') {
    Add-Content $ProguardFile "`r`n-keep class app.ytmwg.** {`r`n  *;`r`n}"
}

# 5. Copy native binaries & Kotlin overlay patches
$WgResDst = Join-Path $MpDir "patches\src\main\resources\wgproxy"
if (Test-Path $WgResDst) { Remove-Item -Recurse -Force $WgResDst }
Copy-Item -Recurse (Join-Path $RootDir "patches\src\main\resources\wgproxy") $WgResDst -Force

$PatchDst = Join-Path $MpDir "patches\src\main\kotlin\app\morphe\patches\music\misc\wireguard"
New-Item -ItemType Directory -Force -Path $PatchDst | Out-Null
Copy-Item (Join-Path $RootDir "scripts\overlay\*.kt") $PatchDst -Force

# 5b. Keep original app icon as default in Custom branding
$BrandingFile = Join-Path $MpDir "patches\src\main\kotlin\app\morphe\patches\shared\layout\branding\BaseCustomBrandingPatch.kt"
if (Test-Path $BrandingFile) {
    $bTxt = Get-Content $BrandingFile -Raw
    $bTxt = $bTxt.Replace('private const val DEFAULT_ICON_STYLE_NAME = "black"', 'private const val DEFAULT_ICON_STYLE_NAME = ORIGINAL_USER_ICON_STYLE_NAME')
    Set-Content $BrandingFile $bTxt -NoNewline
}

# 6. Build all-in-one Android .mpp bundle
Push-Location $MpDir
try {
    & .\gradlew.bat :patches:buildAndroid "-PpatchesName=$BundleName" --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "buildAndroid failed" }
} finally {
    Pop-Location
}

$verLine = (Select-String -Path (Join-Path $MpDir "gradle.properties") -Pattern '^version\s*=' | Select-Object -First 1).Line
$GradleVersion = ($verLine -split '=', 2)[1].Trim()
$FinalVersion = if ($OutputVersion) { $OutputVersion } else { $GradleVersion }
$BuiltMpp = Join-Path $MpDir "patches\build\libs\patches-$GradleVersion.mpp"
$OutMpp = Join-Path $DistDir "ytm-wireguard-allinone-$FinalVersion.mpp"
Copy-Item $BuiltMpp $OutMpp -Force

# Verify critical entries exist inside the built .mpp
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($OutMpp)
try {
    $entrySet = [System.Collections.Generic.HashSet[string]]::new(
        [string[]]($zip.Entries | ForEach-Object { $_.FullName })
    )
} finally {
    $zip.Dispose()
}
foreach ($expected in @(
    "classes.dex",
    "extensions/wireguard.mpe",
    "wgproxy/arm64-v8a/libwgproxy.so",
    "wgproxy/armeabi-v7a/libwgproxy.so",
    "wgproxy/x86_64/libwgproxy.so",
    "wgproxy/x86/libwgproxy.so"
)) {
    if (-not $entrySet.Contains($expected)) {
        throw "Missing expected entry '$expected' in $OutMpp"
    }
}

$sha = (Get-FileHash $OutMpp -Algorithm SHA256).Hash.ToLower()
"$sha  $(Split-Path -Leaf $OutMpp)" | Set-Content (Join-Path $DistDir "SHA256SUMS.txt")
Write-Host "==> Done: $OutMpp"
Write-Host "    SHA256: $sha"
