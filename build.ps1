# Standalone Windows build. Use JAVA_HOME and ANDROID_HOME for a standard SDK.
# -Toolchain also accepts a folder of separately extracted JDK and SDK archives.
param(
    [string]$Toolchain,
    [string]$Jdk,
    [string]$Platform,
    [string]$BuildTools,
    [switch]$CheckTools
)
$ErrorActionPreference = 'Stop'

if ($Toolchain) {
    $sdk = $Toolchain
    if (-not $Jdk) {
        $Jdk = Get-ChildItem -LiteralPath $Toolchain -Directory -Filter 'jdk-17*' |
            Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
    }
    if (-not $Platform -and (Test-Path -LiteralPath "$Toolchain\android-35\android.jar")) {
        $Platform = "$Toolchain\android-35"
    }
    if (-not $BuildTools -and (Test-Path -LiteralPath "$Toolchain\android-15\aapt2.exe")) {
        $BuildTools = "$Toolchain\android-15"
    }
} else {
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
    if (-not $sdk -and $env:LOCALAPPDATA) { $sdk = "$env:LOCALAPPDATA\Android\Sdk" }
}
if (-not $Jdk) { $Jdk = $env:JAVA_HOME }
if (-not $Jdk) { throw 'Set JAVA_HOME to your JDK 17 directory or use -Jdk.' }
if (-not $Platform) { $Platform = "$sdk\platforms\android-35" }
if (-not $BuildTools -and (Test-Path -LiteralPath "$sdk\build-tools")) {
    $BuildTools = Get-ChildItem -LiteralPath "$sdk\build-tools" -Directory |
        Where-Object { $_.Name -match '^35\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $BuildTools) {
    throw 'Install Android SDK Build Tools 35.x and set ANDROID_HOME, or use -BuildTools.'
}
foreach ($file in @('java.exe', 'javac.exe', 'jar.exe', 'keytool.exe')) {
    if (-not (Test-Path -LiteralPath "$Jdk\bin\$file" -PathType Leaf)) {
        throw "Missing $file under $Jdk\bin. Set JAVA_HOME to your JDK 17 directory or use -Jdk."
    }
}
if (-not (Test-Path -LiteralPath "$Platform\android.jar" -PathType Leaf)) {
    throw "Missing $Platform\android.jar. Install Android SDK Platform 35 and set ANDROID_HOME, or use -Platform."
}
foreach ($file in @('aapt2.exe', 'zipalign.exe', 'core-lambda-stubs.jar', 'lib\apksigner.jar', 'lib\d8.jar')) {
    if (-not (Test-Path -LiteralPath "$BuildTools\$file" -PathType Leaf)) {
        throw "Missing $file under $BuildTools. Install Android SDK Build Tools 35.x or use -BuildTools."
    }
}
if ($CheckTools) {
    [pscustomobject]@{ Jdk = $Jdk; Platform = $Platform; BuildTools = $BuildTools }
    return
}

function Invoke-BuildTool([string]$Program) {
    & $Program @args
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE" }
}

$main = "$PSScriptRoot\app\src\main"
$local = "$PSScriptRoot\.local"
$output = "$PSScriptRoot\build"
$work = "$local\build-$([Guid]::NewGuid().ToString('N'))"
$android = "$Platform\android.jar"
$java = "$Jdk\bin\java.exe"
$jar = "$Jdk\bin\jar.exe"
$aapt = "$BuildTools\aapt2.exe"
$signer = "$BuildTools\lib\apksigner.jar"
$dependencies = @(
    @{
        Url = 'https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar'
        Sha256 = '8D8064C1636FDAEF7189DD9055C7D59950A8940A12F2293956446EC3C109FD82'
    }
    @{
        Url = 'https://repo.maven.apache.org/maven2/org/minidns/minidns-core/1.1.3/minidns-core-1.1.3.jar'
        Sha256 = 'EB3EF0E4A60086C317C6041C6BECDAC2A8C434C91F1B24E8EC0B5DE551EAB207'
    }
    @{
        Url = 'https://repo.maven.apache.org/maven2/org/java-websocket/Java-WebSocket/1.6.0/Java-WebSocket-1.6.0.jar'
        Sha256 = 'EAE29213E4F16515639C28957200F011B3967FFFCADA1962CF0255D24919C22F'
    }
    @{
        Url = 'https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/2.0.17/slf4j-api-2.0.17.jar'
        Sha256 = '7B751D952061954D5ABFED7181C1F645D336091B679891591D63329C622EB832'
    }
)

New-Item -ItemType Directory -Force -Path $local, $output | Out-Null
New-Item -ItemType Directory -Path $work, "$work\gen", "$work\classes", "$work\dex" | Out-Null
try {
    # Only pass the pinned dependencies to javac and D8. Verify even cached files.
    $libs = @(foreach ($dependency in $dependencies) {
        $name = [System.IO.Path]::GetFileName($dependency.Url)
        $library = "$PSScriptRoot\app\libs\$name"
        $candidate = $library
        if (-not (Test-Path -LiteralPath $library)) {
            $candidate = "$work\$name"
            Invoke-WebRequest -UseBasicParsing -Uri $dependency.Url -OutFile $candidate -TimeoutSec 60 | Out-Null
        }
        if ((Get-FileHash -LiteralPath $candidate -Algorithm SHA256).Hash -ne $dependency.Sha256) {
            throw "SHA-256 verification failed for $candidate. Expected $($dependency.Sha256)."
        }
        if ($candidate -ne $library) {
            New-Item -ItemType Directory -Force -Path "$PSScriptRoot\app\libs" | Out-Null
            # The two-argument Move refuses to overwrite a file created concurrently.
            [System.IO.File]::Move($candidate, $library)
        }
        $library
    })

    $assets = @()
    if (Test-Path -LiteralPath "$main\assets") { $assets = @('-A', "$main\assets") }
    Invoke-BuildTool $aapt compile --dir "$main\res" -o "$work\resources.zip"
    Invoke-BuildTool $aapt link -I $android --manifest "$main\AndroidManifest.xml" --java "$work\gen" `
        --min-sdk-version 21 --target-sdk-version 35 -o "$work\unsigned.apk" @assets "$work\resources.zip"

    $sources = @(Get-ChildItem -LiteralPath "$work\gen", "$main\java" -File -Recurse -Filter '*.java' |
        Select-Object -ExpandProperty FullName)
    $classpath = (@("$work\classes") + $libs) -join ';'
    Invoke-BuildTool "$Jdk\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 `
        -bootclasspath "$android;$BuildTools\core-lambda-stubs.jar" -classpath $classpath `
        -d "$work\classes" @sources
    Invoke-BuildTool $jar cf "$work\app.jar" -C "$work\classes" .
    Invoke-BuildTool $java -cp "$BuildTools\lib\d8.jar" com.android.tools.r8.D8 `
        --release --min-api 21 --lib $android --output "$work\dex" "$work\app.jar" @libs
    Invoke-BuildTool $jar uf "$work\unsigned.apk" -C "$work\dex" .
    Invoke-BuildTool "$BuildTools\zipalign.exe" -f 4 "$work\unsigned.apk" "$work\aligned.apk"

    # Keep the signing identity stable between builds. The password is protected
    # by Windows DPAPI for this user and never passed on the command line.
    $key = "$local\partydeck.jks"
    $passFile = "$local\partydeck.pass"
    $oldPass = $env:PARTYDECK_SIGN_PASS
    try {
        if (Test-Path -LiteralPath $key) {
            $secure = Get-Content -LiteralPath $passFile -Raw | ConvertTo-SecureString
            $env:PARTYDECK_SIGN_PASS = [Net.NetworkCredential]::new('', $secure).Password
        } else {
            $bytes = New-Object byte[] 32
            $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
            try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
            $env:PARTYDECK_SIGN_PASS = [Convert]::ToBase64String($bytes)
            ConvertTo-SecureString $env:PARTYDECK_SIGN_PASS -AsPlainText -Force |
                ConvertFrom-SecureString | Set-Content -NoNewline -Encoding Ascii -LiteralPath $passFile
            Invoke-BuildTool "$Jdk\bin\keytool.exe" -genkeypair -keystore $key -alias partydeck `
                -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=PartyDeck' `
                '-storepass:env' PARTYDECK_SIGN_PASS '-keypass:env' PARTYDECK_SIGN_PASS
        }
        Invoke-BuildTool $java -jar $signer sign --ks $key --ks-key-alias partydeck `
            --ks-pass env:PARTYDECK_SIGN_PASS --v4-signing-enabled false `
            --out "$work\PartyDeck.apk" "$work\aligned.apk"
    } finally {
        $env:PARTYDECK_SIGN_PASS = $oldPass
    }
    Invoke-BuildTool $java -jar $signer verify --verbose "$work\PartyDeck.apk"
    Invoke-BuildTool "$BuildTools\zipalign.exe" -c 4 "$work\PartyDeck.apk"
    Copy-Item -LiteralPath "$work\PartyDeck.apk" -Destination "$output\PartyDeck.apk" -Force
    Write-Output "Built $output\PartyDeck.apk"
} finally {
    # Only clean up this invocation's temporary files.
    $tempPath = (Resolve-Path -LiteralPath $work).Path
    if ((Split-Path -Parent $tempPath) -eq $local -and (Split-Path -Leaf $tempPath) -match '^build-[0-9a-f]{32}$') {
        Remove-Item -LiteralPath $tempPath -Recurse -Force
    }
}
