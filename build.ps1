param(
    [string] $Jdk = $env:JAVA_HOME,
    [string] $Kotlin = $env:KOTLIN_HOME,
    [string] $Tools = "$env:ANDROID_HOME\build-tools\36.0.0",
    [string] $Platform = "$env:ANDROID_HOME\platforms\android-36\android.jar",
    [switch] $Live,
    [switch] $Sign,
    [switch] $NewKey
)
$ErrorActionPreference = 'Stop'
function Invoke-BuildTool([string] $Executable) {
    & $Executable @args
    if ($LASTEXITCODE -ne 0) { throw "$Executable failed ($LASTEXITCODE)" }
}

Push-Location $PSScriptRoot
try {
    $out = '.build\out'
    $java = "$Jdk\bin\java.exe"
    $lib = "$Kotlin\lib"
    $compiler = @('-cp', "$lib\*", 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler',
        '-kotlin-home', $Kotlin, '-jvm-target', '1.8', '-no-reflect')
    New-Item -ItemType Directory -Force -Path "$out\gen","$out\classes","$out\dex" | Out-Null
    Invoke-BuildTool "$Tools\aapt2.exe" compile --dir res -o "$out\res.zip"
    Invoke-BuildTool "$Tools\aapt2.exe" link -I $Platform --manifest AndroidManifest.xml --java "$out\gen" --proguard "$out\keep.pro" -o "$out\base.apk" "$out\res.zip"
    Invoke-BuildTool "$Jdk\bin\javac.exe" --release 8 -d "$out\classes" "$out\gen\com\comestones\mastercardview\R.java"
    Invoke-BuildTool "$Jdk\bin\jar.exe" cf "$out\r.jar" -C "$out\classes" .
    Invoke-BuildTool $java @compiler -no-jdk -cp "$Platform;$out\r.jar" -d "$out\app.jar" src

    # Run tests on the JVM. The test jar is never passed to the Android shrinker.
    Invoke-BuildTool $java @compiler -cp "$out\app.jar" -d "$out\tests.jar" test
    $options = @()
    if ($Live) { $options += '--live' }
    Invoke-BuildTool $java -cp "$out\tests.jar;$out\app.jar;$lib\kotlin-stdlib.jar" com.comestones.mastercardview.RatesTestKt @options
    Invoke-BuildTool $java -cp "$Tools\lib\d8.jar" com.android.tools.r8.R8 --release --min-api 31 --lib $Platform --lib "$lib\annotations-13.0.jar" --pg-conf "$out\keep.pro" --output "$out\dex" "$out\app.jar" "$out\r.jar" "$lib\kotlin-stdlib.jar"
    Invoke-BuildTool "$Jdk\bin\jar.exe" u0f "$out\base.apk" -C "$out\dex" classes.dex
    Invoke-BuildTool "$Tools\zipalign.exe" -f 4 "$out\base.apk" "$out\unsigned.apk"
    if (!$Sign) {
        Write-Output "Unsigned build: $out\unsigned.apk"
        return
    }

    # Windows DPAPI protects the password for this account. Keep signing data out of Git.
    Add-Type -AssemblyName System.Security
    $dir = Join-Path $env:LOCALAPPDATA 'MastercardView\signing'
    $key = Join-Path $dir 'release.p12'
    $wrap = Join-Path $dir 'password.dpapi'
    if (!(Test-Path -LiteralPath $key) -and !$NewKey) { throw 'No signing key. Use -NewKey for the first release only.' }
    if (!(Test-Path -LiteralPath $wrap)) {
        if (Test-Path -LiteralPath $key) { throw 'Missing signing key password' }
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        $bytes = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        $rng.GetBytes($bytes)
        $rng.Dispose()
        [IO.File]::WriteAllBytes($wrap, [Security.Cryptography.ProtectedData]::Protect($bytes, $null, 'CurrentUser'))
    }
    $env:MC_VIEW_SIGNING_PASS = [Convert]::ToBase64String([Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($wrap), $null, 'CurrentUser'))
    if (!(Test-Path -LiteralPath $key)) {
        Invoke-BuildTool "$Jdk\bin\keytool.exe" -genkeypair -alias view -keyalg RSA -keysize 3072 -validity 10950 -dname 'CN=Mastercard View' -storetype PKCS12 -keystore $key '-storepass:env' MC_VIEW_SIGNING_PASS '-keypass:env' MC_VIEW_SIGNING_PASS
    }
    $signer = "$Tools\lib\apksigner.jar"
    Invoke-BuildTool $java -jar $signer sign --ks $key --ks-type PKCS12 --ks-key-alias view --ks-pass env:MC_VIEW_SIGNING_PASS --v4-signing-enabled false --out "$out\signed.apk" "$out\unsigned.apk"
    Invoke-BuildTool $java -jar $signer verify --verbose "$out\signed.apk"
    Invoke-BuildTool "$Tools\zipalign.exe" -c 4 "$out\signed.apk"
    Copy-Item -LiteralPath "$out\signed.apk" -Destination 'MastercardView.apk'
    Get-FileHash -Algorithm SHA256 -LiteralPath 'MastercardView.apk' | Format-List
} finally {
    $env:MC_VIEW_SIGNING_PASS = $null
    Pop-Location
}
