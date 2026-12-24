param([string]$Project = "$PSScriptRoot/../..", [string]$Sdk = $env:ANDROID_SDK_ROOT, [string]$Keystore = "$Project/build/local-install.p12")
$ErrorActionPreference = 'Stop'
$tool=(Resolve-Path (Join-Path $Sdk 'build-tools/36.0.0')).Path
$plat=(Resolve-Path (Join-Path $Sdk 'platforms/android-36/android.jar')).Path
$src=$PSScriptRoot
$prod=Get-ChildItem (Join-Path $Project 'build') -Directory -Filter "run-*" | Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName "classes.jar") } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if(!$prod){throw "Build the main app first"}
$debugKey=(Resolve-Path -LiteralPath $Keystore).Path
$env:PHONE_LITE_KEY_PASS=Get-Content -LiteralPath ($debugKey+'.local-pass') -Raw
New-Item -ItemType Directory -Force "$src/classes","$src/dex" | Out-Null
& "$tool/aapt2.exe" link -I $plat --manifest "$src/AndroidManifest.xml" -o "$src/qa.unsigned.apk"
if($LASTEXITCODE){throw 'QA manifest'}
javac --release 17 -encoding UTF-8 -classpath "$plat;$($prod.FullName)/classes" -d "$src/classes" "$src/SeedData.java" "$src/FixtureActivity.java" "$src/EmulatorSmoke.java"
if($LASTEXITCODE){throw 'QA javac'}
jar --create --file "$src/classes.jar" -C "$src/classes" .
java -cp "$tool/lib/d8.jar" com.android.tools.r8.D8 --min-api 34 --lib $plat --classpath "$($prod.FullName)/classes.jar" --output "$src/dex" "$src/classes.jar"
if($LASTEXITCODE){throw 'QA D8'}
jar --update --file "$src/qa.unsigned.apk" -C "$src/dex" classes.dex
& "$tool/zipalign.exe" -f -p 4 "$src/qa.unsigned.apk" "$src/qa.aligned.apk"
java -jar "$tool/lib/apksigner.jar" sign --ks $debugKey --ks-key-alias phone-lite --ks-pass env:PHONE_LITE_KEY_PASS --out "$src/qa.apk" "$src/qa.aligned.apk"
if($LASTEXITCODE){throw 'QA signature'}
