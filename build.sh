#!/usr/bin/env bash
set -euo pipefail
umask 077
project=$(cd "$(dirname "$0")" && pwd)
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
if [[ -z "$sdk" ]]; then printf 'Set ANDROID_SDK_ROOT to Android SDK with platform 36 and build-tools 36.0.0.\n' >&2; exit 1; fi
tools="$sdk/build-tools/36.0.0"
android="$sdk/platforms/android-36/android.jar"
build=${PHONE_LITE_BUILD_DIR:-$project/build}
mkdir -p "$build"
build=$(cd "$build" && pwd)
run=$(mktemp -d "$build/run.XXXXXXXX")
output=${PHONE_LITE_OUTPUT:-$build/Codex-Phone-Lite.apk}
key=${PHONE_LITE_KEYSTORE:-$build/local-install.p12}
alias_name=${PHONE_LITE_KEY_ALIAS:-phone-lite}
mkdir -p "$run"/{gen,classes,dex,assets} "$(dirname "$output")"
cp "$project/assets/bootstrap.sh" "$project/assets/bridge.py" "$project/assets/"*.txt "$run/assets/"
"$tools/aapt2" compile --dir "$project/res" -o "$run/resources.zip"
"$tools/aapt2" link -o "$run/unsigned.apk" --manifest "$project/AndroidManifest.xml" -I "$android" --java "$run/gen" -A "$run/assets" "$run/resources.zip"
mapfile -d '' sources < <(find "$project/src" "$run/gen" -name '*.java' -print0)
javac --release 17 -encoding UTF-8 -classpath "$android:$project/libs/jsoup.jar" -d "$run/classes" "${sources[@]}"
jar --create --file "$run/classes.jar" -C "$run/classes" .
java -cp "$tools/lib/d8.jar" com.android.tools.r8.D8 --min-api 34 --lib "$android" --output "$run/dex" "$run/classes.jar" "$project/libs/jsoup.jar"
mkdir -p "$run/lib/arm64-v8a"
cp "$project/libs/liblitepy.so" "$run/lib/arm64-v8a/"
jar --update --file "$run/unsigned.apk" -C "$run/dex" classes.dex -C "$run" lib
"$tools/zipalign" -f -p 4 "$run/unsigned.apk" "$run/aligned.apk"

if [[ ! -f "$key" && -z "${PHONE_LITE_KEY_PASS:-}" ]]; then
    [[ ! -e "$key.local-pass" ]] || { echo 'Orphaned local key password.' >&2; exit 1; }
    export PHONE_LITE_KEY_PASS
    PHONE_LITE_KEY_PASS=$(od -An -N24 -tx1 /dev/urandom | tr -d ' \n')
    keytool -genkeypair -storetype PKCS12 -keystore "$key" -storepass:env PHONE_LITE_KEY_PASS -alias "$alias_name" \
        -keyalg RSA -keysize 3072 -validity 8000 -dname 'CN=Codex Phone Lite Local Install'
    printf %s "$PHONE_LITE_KEY_PASS" >"$key.local-pass"
fi
if [[ -z "${PHONE_LITE_KEY_PASS:-}" && -f "$key.local-pass" ]]; then
    export PHONE_LITE_KEY_PASS
    PHONE_LITE_KEY_PASS=$(cat "$key.local-pass")
fi
: "${PHONE_LITE_KEY_PASS:?Set PHONE_LITE_KEY_PASS for the configured signing key}"
java -jar "$tools/lib/apksigner.jar" sign --ks "$key" --ks-key-alias "$alias_name" --ks-pass env:PHONE_LITE_KEY_PASS \
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
    --out "$output" "$run/aligned.apk"
java -jar "$tools/lib/apksigner.jar" verify --verbose --print-certs "$output"
"$tools/zipalign" -c -p 4 "$output"
sha256sum "$output"
