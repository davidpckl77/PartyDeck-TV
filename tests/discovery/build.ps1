# Standalone test fixture. Each build uses a new signing key and needs a clean emulator.
param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$BuildTools,
    [string]$Platform
)
$ErrorActionPreference = 'Stop'
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $Platform) { $Platform = "$sdk\platforms\android-35" }
if (-not $BuildTools) {
    $BuildTools = Get-ChildItem -LiteralPath "$sdk\build-tools" -Directory |
        Where-Object { $_.Name -match '^35\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $Jdk -or -not $BuildTools -or -not (Test-Path -LiteralPath "$Platform\android.jar")) {
    throw 'Supply -Jdk, -BuildTools and -Platform for JDK 17 and Android SDK 35.'
}

function Invoke-AdvertiserTool([string]$Program) {
    & $Program @args
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE" }
}

$root = (Get-Item -LiteralPath $PSScriptRoot).Parent.Parent.FullName
$local = Join-Path $root '.local'
$work = Join-Path $local ("advertiser-" + [Guid]::NewGuid().ToString('N'))
$java = "$Jdk\bin\java.exe"
$jar = "$Jdk\bin\jar.exe"
$android = "$Platform\android.jar"
$signer = "$BuildTools\lib\apksigner.jar"
$key = "$work\fixture.jks"
$output = "$local\Advertiser.apk"
New-Item -ItemType Directory -Force -Path $local | Out-Null
New-Item -ItemType Directory -Path $work, "$work\classes", "$work\dex" | Out-Null
try {
    Invoke-AdvertiserTool "$BuildTools\aapt2.exe" link -I $android --manifest "$PSScriptRoot\AndroidManifest.xml" -o "$work\app.apk"
    Invoke-AdvertiserTool "$Jdk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 -bootclasspath $android -d "$work\classes" "$PSScriptRoot\Advertiser.java"
    Invoke-AdvertiserTool $jar cf "$work\classes.jar" -C "$work\classes" .
    Invoke-AdvertiserTool $java -cp "$BuildTools\lib\d8.jar" com.android.tools.r8.D8 --min-api 21 --lib $android --output "$work\dex" "$work\classes.jar"
    Invoke-AdvertiserTool $jar uf "$work\app.apk" -C "$work\dex" .
    Invoke-AdvertiserTool "$BuildTools\zipalign.exe" -f 4 "$work\app.apk" "$work\aligned.apk"

    $oldPass = $env:PARTYDECK_FIXTURE_PASS
    try {
        $env:PARTYDECK_FIXTURE_PASS = [Guid]::NewGuid().ToString('N')
        Invoke-AdvertiserTool "$Jdk\bin\keytool.exe" -genkeypair -keystore $key -alias fixture -keyalg RSA -keysize 2048 -validity 30 -dname 'CN=Discovery Fixture' '-storepass:env' PARTYDECK_FIXTURE_PASS '-keypass:env' PARTYDECK_FIXTURE_PASS
        Invoke-AdvertiserTool $java -jar $signer sign --ks $key --ks-key-alias fixture --ks-pass env:PARTYDECK_FIXTURE_PASS --v4-signing-enabled false --out "$work\fixture.apk" "$work\aligned.apk"
    } finally {
        $env:PARTYDECK_FIXTURE_PASS = $oldPass
    }
    Invoke-AdvertiserTool $java -jar $signer verify "$work\fixture.apk"
    Copy-Item -LiteralPath "$work\fixture.apk" -Destination $output -Force
    Write-Output "Built $output"
} finally {
    $path = (Resolve-Path -LiteralPath $work).Path
    if ((Split-Path -Parent $path) -eq $local -and (Split-Path -Leaf $path) -match '^advertiser-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $path -Recurse -Force
    }
}
