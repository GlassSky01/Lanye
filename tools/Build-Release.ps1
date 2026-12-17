#requires -Version 7.0
[CmdletBinding()]
param(
    [string] $Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }),
    [string] $BuildTools = '35.0.0',
    [switch] $Offline
)
$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'This signing helper uses Windows DPAPI. On other systems sign the Gradle release output with your own signing key.' }
$root = Split-Path -Parent $PSScriptRoot
$bin = Join-Path $Sdk "build-tools\$BuildTools"
$signer = Join-Path $bin 'lib\apksigner.jar'
$align = Join-Path $bin 'zipalign.exe'
$aapt = Join-Path $bin 'aapt.exe'
foreach ($tool in @($signer, $align, $aapt)) {
    if (-not (Test-Path -LiteralPath $tool)) { throw "Missing Android build tool $tool" }
}
$directory = Join-Path $env:USERPROFILE '.android\lanye-release'
$store = Join-Path $directory 'lanye.p12'
$credential = Join-Path $directory 'password.dpapi'
$alias = 'lanye-release'
$dist = Join-Path $root 'dist'
$temp = Join-Path $root '.work\signing'
$unsigned = Join-Path $root 'app\build\outputs\apk\release\app-release-unsigned.apk'
$originalHome = $env:ANDROID_HOME
$originalPassword = $env:LANYE_LOCAL_KEY_PASSWORD

function Assert-LanyeCommand([string] $Step) {
    if ($LASTEXITCODE -ne 0) { throw "$Step failed ($LASTEXITCODE)" }
}

function Get-LanyeSigner([string] $Path) {
    $report = & java -jar $signer verify --print-certs $Path
    Assert-LanyeCommand 'Verify signing identity'
    if (($report -join "`n") -notmatch '(?im)^Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})\s*$') {
        throw 'Unable to determine the APK signer.'
    }
    $Matches[1]
}

Push-Location $root
try {
    $env:ANDROID_HOME = $Sdk
    $tasks = @('testDebugUnitTest', 'lintDebug', 'assembleRelease', '--max-workers=2', '--console=plain')
    if ($Offline) { $tasks += '--offline' }
    & .\gradlew.bat @tasks
    Assert-LanyeCommand 'Gradle release build'
    if (-not (Test-Path -LiteralPath $unsigned)) { throw 'Missing unsigned release artifact.' }

    $manifest = & $aapt dump badging $unsigned
    Assert-LanyeCommand 'Read APK metadata'
    if (($manifest -join "\n") -notmatch "package: name='app\.lanye\.editor' versionCode='\d+' versionName='([0-9.]+)'") {
        throw 'Unexpected package name or version.'
    }
    $version = $Matches[1]
    $permissions = @($manifest | Where-Object { $_ -match '^uses-permission' })
    if (($manifest -match '^application-debuggable') -or $permissions.Count -ne 1 -or
        $permissions[0] -notmatch "^uses-permission: name='android\.permission\.INTERNET'\s*$") {
        throw 'The release must be non-debuggable and request only INTERNET for HTTPS images.'
    }

    New-Item -ItemType Directory -Force -Path $directory, $dist, $temp | Out-Null
    if (Test-Path -LiteralPath $store) {
        if (-not (Test-Path -LiteralPath $credential)) { throw 'Restore the matching DPAPI file. The signing key will not be replaced.' }
        $secret = ConvertTo-SecureString (Get-Content -LiteralPath $credential -Raw).Trim()
        $env:LANYE_LOCAL_KEY_PASSWORD = [System.Net.NetworkCredential]::new('', $secret).Password
    } else {
        if (Test-Path -LiteralPath $credential) { throw 'Restore the original .p12. Never generate a new key for an existing app.' }
        if (Get-ChildItem -LiteralPath $dist -Filter 'Lanye-*.apk') { throw 'A signed build already exists. Restore its key before signing an update.' }
        $random = [byte[]]::new(36)
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($random) } finally { $rng.Dispose() }
        $env:LANYE_LOCAL_KEY_PASSWORD = [Convert]::ToBase64String($random)
        [Array]::Clear($random, 0, $random.Length)
        $secret = ConvertTo-SecureString $env:LANYE_LOCAL_KEY_PASSWORD -AsPlainText -Force
        $secret | ConvertFrom-SecureString | Set-Content -LiteralPath $credential -Encoding ascii -NoNewline
        & keytool -genkeypair -keystore $store -storetype PKCS12 -alias $alias -keyalg RSA -keysize 3072 -validity 12784 -dname 'CN=Lanye Android' -storepass:env LANYE_LOCAL_KEY_PASSWORD -keypass:env LANYE_LOCAL_KEY_PASSWORD
        Assert-LanyeCommand 'Generate local signing key'
    }

    $staged = Join-Path $temp "Lanye-$version.apk"
    & java -jar $signer sign --ks $store --ks-type PKCS12 --ks-key-alias $alias --ks-pass env:LANYE_LOCAL_KEY_PASSWORD --key-pass env:LANYE_LOCAL_KEY_PASSWORD --v4-signing-enabled false --out $staged $unsigned
    Assert-LanyeCommand 'Sign APK'
    $env:LANYE_LOCAL_KEY_PASSWORD = $null
    & java -jar $signer verify --verbose --print-certs $staged
    Assert-LanyeCommand 'Verify signature'
    & $align -c -P 16 4 $staged
    Assert-LanyeCommand 'Verify alignment'

    $previous = Get-ChildItem -LiteralPath $dist -File -Filter 'Lanye-*.apk' |
        Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1
    if ($previous -and (Get-LanyeSigner $previous.FullName) -ne (Get-LanyeSigner $staged)) {
        throw 'Signing certificate differs from the last release. Restore the original key before publishing an update.'
    }
    $apk = Join-Path $dist "Lanye-$version.apk"
    Copy-Item -LiteralPath $staged -Destination $apk -Force
    $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content -LiteralPath "$apk.sha256" -Encoding ascii -Value "$hash  Lanye-$version.apk"
    Write-Host "Ready: $apk ($((Get-Item -LiteralPath $apk).Length) bytes)"
    Write-Host "SHA-256: $hash"
} finally {
    $env:LANYE_LOCAL_KEY_PASSWORD = $originalPassword
    $env:ANDROID_HOME = $originalHome
    Pop-Location
}
