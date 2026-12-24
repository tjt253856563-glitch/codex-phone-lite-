param(
    [string]$Sdk = $env:ANDROID_SDK_ROOT,
    [string]$BuildDir = '',
    [string]$Keystore = '',
    [string]$Alias = 'phone-lite',
    [string]$CoreDir = '',
    [string]$Output = ''
)
$ErrorActionPreference = 'Stop'
$Project = $PSScriptRoot
if (!$Sdk) { $Sdk = $env:ANDROID_HOME }
if (!$Sdk) { throw 'Set ANDROID_SDK_ROOT or pass -Sdk. Install platform 36 and build-tools 36.0.0.' }
if (!$BuildDir) { $BuildDir = Join-Path $Project 'build' }
$BuildDir = [IO.Path]::GetFullPath($BuildDir)
if (!$Output) { $Output = Join-Path $BuildDir 'Codex-Phone-Lite.apk' }
$Output = [IO.Path]::GetFullPath($Output)
if (!$Keystore) { $Keystore = Join-Path $BuildDir 'local-install.p12' }
$Keystore = [IO.Path]::GetFullPath($Keystore)
$Tools = Join-Path $Sdk 'build-tools/36.0.0'
$Android = Join-Path $Sdk 'platforms/android-36/android.jar'
$Aapt = Join-Path $Tools 'aapt2.exe'
$Align = Join-Path $Tools 'zipalign.exe'
$D8 = Join-Path $Tools 'lib/d8.jar'
$Signer = Join-Path $Tools 'lib/apksigner.jar'
foreach ($path in @($Android,$Aapt,$Align,$D8,$Signer)) {
    if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing SDK tool: $path" }
}
New-Item -Force -ItemType Directory $BuildDir,(Split-Path -Parent $Output) | Out-Null
$Run = Join-Path $BuildDir ('run-' + [Guid]::NewGuid().ToString('N'))
$Gen = Join-Path $Run 'gen'
$Classes = Join-Path $Run 'classes'
$Dex = Join-Path $Run 'dex'
$Assets = Join-Path $Run 'assets'
New-Item -ItemType Directory -Force $Gen,$Classes,$Dex,$Assets | Out-Null
foreach ($filename in @('bootstrap.sh','bridge.py','Codex-LICENSE.txt','Codex-NOTICE.txt','jsoup-LICENSE.txt','MicroPython-LICENSE.txt')) {
    Copy-Item -LiteralPath (Join-Path $Project "assets/$filename") -Destination $Assets
}
if ($CoreDir) {
    $hashes = @{
        aarch64='39a5b8cd5305c994339e0bcab45e5abba0135c06c04a062c2a74fef41e099be0'
        x86_64='1f70e9620f311f9c40ff2463ae3f5b44227459464104af5af047ed1bc68af121'
    }
    foreach ($arch in $hashes.Keys) {
        $payload=Join-Path $CoreDir "codex-$arch-unknown-linux-musl.zst"
        if (!(Test-Path -LiteralPath $payload)) { continue }
        if ((Get-FileHash -LiteralPath $payload).Hash -ne $hashes[$arch]) {throw "Invalid official binary for $arch"}
        Copy-Item -LiteralPath $payload -Destination $Assets
        $alpine = Join-Path $CoreDir "alpine-minirootfs-3.24.2-$arch.tar.gz"
        $expected = if ($arch -eq 'aarch64') { '9bf70a7f18ea44094cbb5f70c58f9af129c8214745743db0e68e5502cc2ce773' } else { 'c5ca053cfe1d85c5b96dff8b9bc57045f7f184a30ffb6b65776409ca90388677' }
        if ((Get-FileHash -LiteralPath $alpine).Hash -ne $expected) {throw "Alpine checksum failed for $arch"}
        Copy-Item -LiteralPath $alpine -Destination $Assets
    }
}
function Invoke-Tool([string]$Command, [string[]]$Arguments) {
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Command exited with code $LASTEXITCODE" }
}

$Jsoup = Join-Path $Project 'libs/jsoup.jar'
$Native = Join-Path $Project 'libs/liblitepy.so'
if ((Get-FileHash -LiteralPath $Jsoup).Hash -ne 'F05496E255734759F0D4B5632DA7B24F81313147C78C69E90AD045D096191344'){throw 'Jsoup hash'}
New-Item -ItemType Directory -Path "$Run/lib/arm64-v8a" -Force | Out-Null
Copy-Item -LiteralPath $Native -Destination "$Run/lib/arm64-v8a/"
$Flat = Join-Path $Run 'resources.zip'
$Unsigned = Join-Path $Run 'unsigned.apk'
$Aligned = Join-Path $Run 'aligned.apk'
$ClassesJar = Join-Path $Run 'classes.jar'
Invoke-Tool $Aapt @('compile','--dir',(Join-Path $Project 'res'),'-o',$Flat)
Invoke-Tool $Aapt @('link','-o',$Unsigned,'--manifest',(Join-Path $Project 'AndroidManifest.xml'),
    '-I',$Android,'--java',$Gen,'-A',$Assets,'-0','zst',$Flat)
$sources = @(Get-ChildItem -LiteralPath (Join-Path $Project 'src') -Recurse -Filter '*.java' | ForEach-Object FullName)
$sources += @(Get-ChildItem -LiteralPath $Gen -Recurse -Filter '*.java' | ForEach-Object FullName)
Invoke-Tool 'javac' (@('--release','17','-encoding','UTF-8','-classpath',"$Android;$Jsoup",'-d',$Classes) + $sources)
Invoke-Tool 'jar' @('--create','--file',$ClassesJar,'-C',$Classes,'.')
Invoke-Tool 'java' @('-cp',$D8,'com.android.tools.r8.D8','--min-api','34','--lib',$Android,'--output',$Dex,$ClassesJar,$Jsoup)
Invoke-Tool 'jar' @('--update','--file',$Unsigned,'-C',$Dex,'classes.dex','-C',$Run,'lib')
Invoke-Tool $Align @('-f','-p','4',$Unsigned,$Aligned)

if (!(Test-Path -LiteralPath $Keystore) -and !$env:PHONE_LITE_KEY_PASS) {
    $secret = [Guid]::NewGuid().ToString('N')
    $env:PHONE_LITE_KEY_PASS = $secret
    if (Test-Path -LiteralPath ($Keystore + '.local-pass')) { throw 'Refusing to replace orphaned local key password.' }
    Invoke-Tool 'keytool' @('-genkeypair','-storetype','PKCS12','-keystore',$Keystore,'-storepass:env','PHONE_LITE_KEY_PASS',
        '-alias',$Alias,'-keyalg','RSA','-keysize','3072','-validity','8000','-dname','CN=Codex Phone Lite Local Install')
    Set-Content -LiteralPath ($Keystore + '.local-pass') -Value $secret -NoNewline -Encoding ascii
}
if (!$env:PHONE_LITE_KEY_PASS -and (Test-Path -LiteralPath ($Keystore + '.local-pass'))) {
    $env:PHONE_LITE_KEY_PASS = Get-Content -LiteralPath ($Keystore + '.local-pass') -Raw
}
if (!$env:PHONE_LITE_KEY_PASS) { throw 'Set PHONE_LITE_KEY_PASS for the selected PKCS#12 key.' }
Invoke-Tool 'java' @('-jar',$Signer,'sign','--ks',$Keystore,'--ks-key-alias',$Alias,'--ks-pass','env:PHONE_LITE_KEY_PASS',
    '--v1-signing-enabled','false','--v2-signing-enabled','true','--v3-signing-enabled','true','--v4-signing-enabled','false',
    '--out',$Output,$Aligned)
Invoke-Tool 'java' @('-jar',$Signer,'verify','--verbose','--print-certs',$Output)
Invoke-Tool $Align @('-c','-v','4',$Output)
Get-Item -LiteralPath $Output | Select-Object FullName,Length
Get-FileHash -LiteralPath $Output -Algorithm SHA256
