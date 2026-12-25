param(
    [string]$OutDir = "..\patches\src\main\resources\wgproxy"
)

$ErrorActionPreference = "Stop"

$targets = @(
    @{ Abi = "arm64-v8a";   GoArch = "arm64"; GoArm = ""  },
    @{ Abi = "armeabi-v7a"; GoArch = "arm";   GoArm = "7" },
    @{ Abi = "x86_64";      GoArch = "amd64"; GoArm = ""  },
    @{ Abi = "x86";         GoArch = "386";   GoArm = ""  }
)

Push-Location $PSScriptRoot
try {
    foreach ($t in $targets) {
        $dir = Join-Path $OutDir $t.Abi
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        $outFile = Join-Path $dir "libwgproxy.so"

        $env:CGO_ENABLED = "0"
        $env:GOOS = "linux"
        $env:GOARCH = $t.GoArch
        if ($t.GoArm -ne "") {
            $env:GOARM = $t.GoArm
        } else {
            Remove-Item Env:GOARM -ErrorAction SilentlyContinue
        }

        Write-Host "Building $($t.Abi) (linux/$($t.GoArch)) -> $outFile"
        go build -trimpath -ldflags="-s -w" -o $outFile .
        if ($LASTEXITCODE -ne 0) {
            throw "go build failed for $($t.Abi)"
        }
        $sizeMB = [math]::Round((Get-Item $outFile).Length / 1MB, 2)
        Write-Host "  OK: $sizeMB MB"
    }
} finally {
    Remove-Item Env:CGO_ENABLED -ErrorAction SilentlyContinue
    Remove-Item Env:GOOS -ErrorAction SilentlyContinue
    Remove-Item Env:GOARCH -ErrorAction SilentlyContinue
    Remove-Item Env:GOARM -ErrorAction SilentlyContinue
    Pop-Location
}
