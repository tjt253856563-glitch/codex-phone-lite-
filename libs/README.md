# Build-time dependencies (not distributed in this source snapshot)

This checkout intentionally omits both `jsoup.jar` and `liblitepy.so`. The original project source, embedded native glue, tests, layouts, and build scripts are present. There is no project APK, downloaded Codex/Alpine runtime, account state or signing key in this repository. Third-party licence notices are retained under `assets/`. The following instructions follow the recovered build scripts and historically used versions; a fresh end-to-end build has **not** been run for this source-only publication.

## 1. jsoup 1.21.2 (MIT)

Obtain `org.jsoup:jsoup:1.21.2` from official Maven Central:

- JAR: https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.21.2/jsoup-1.21.2.jar
- SHA-256: https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.21.2/jsoup-1.21.2.jar.sha256
- Expected SHA-256: `f05496e255734759f0d4b5632da7b24f81313147c78c69e90ad045d096191344`

The checksum was verified against the original project's dependency and Maven Central. Save the validated JAR at `libs/jsoup.jar`.

From the repository root on PowerShell:
```powershell
$uri = 'https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.21.2/jsoup-1.21.2.jar'
Invoke-WebRequest -Uri $uri -OutFile 'libs/jsoup.jar'
if ((Get-FileHash 'libs/jsoup.jar' -Algorithm SHA256).Hash -ne 'F05496E255734759F0D4B5632DA7B24F81313147C78C69E90AD045D096191344') { throw 'Unexpected jsoup SHA-256' }
```
On Linux:
```bash
curl -fsSL 'https://repo.maven.apache.org/maven2/org/jsoup/jsoup/1.21.2/jsoup-1.21.2.jar' -o libs/jsoup.jar
echo 'f05496e255734759f0d4b5632da7b24f81313147c78c69e90ad045d096191344  libs/jsoup.jar' | sha256sum -c -
```

## 2. Rebuild ARM64 liblitepy.so

The recovered `native/build.sh` compiles MicroPython's embedded port with this project's JNI glue (`native/lite.c` and `native/mpconfigport.h`). Historically used inputs:

- MicroPython 1.29.0, MIT. Official complete source release: https://github.com/micropython/micropython/releases/download/v1.29.0/micropython-1.29.0.tar.xz . GitHub release metadata SHA-256: `d925a7c664e79a2bdf3dfcb285ba5e2237041cc35a0bd4ee573b6c5711efeca0`.
- Zig 0.14.1, with bundled headers, from https://pypi.org/project/ziglang/0.14.1/ . The historically verified Linux x86-64 wheel was named `ziglang-0.14.1-py3-none-manylinux_2_12_x86_64.manylinux2010_x86_64.musllinux_1_1_x86_64.whl`, SHA-256 `6eb9d4d759b292c83810dbee2e9e8e3fbfbf01d864e6e9811bae711fd74e1c2f`.
- GNU Make 4.4.1, Python 3, readelf/binutils and a JDK with `include/jni.h`. The original native build used a Linux environment; use Linux or WSL with the corresponding toolchain.

From the repository root on Linux x86-64, prepare a fresh **absolute, whitespace-free** dependency directory. Install the listed system tools first; these commands do not install them:
```bash
d="$(mktemp -d /tmp/lite-native.XXXXXXXX)"
curl -fsSL 'https://github.com/micropython/micropython/releases/download/v1.29.0/micropython-1.29.0.tar.xz' -o "$d/micropython-1.29.0.tar.xz"
echo "d925a7c664e79a2bdf3dfcb285ba5e2237041cc35a0bd4ee573b6c5711efeca0  $d/micropython-1.29.0.tar.xz" | sha256sum -c -
tar -xJf "$d/micropython-1.29.0.tar.xz" -C "$d"
python3 -m pip download --only-binary=:all: --no-deps --dest "$d" 'ziglang==0.14.1'
wheel="$d/ziglang-0.14.1-py3-none-manylinux_2_12_x86_64.manylinux2010_x86_64.musllinux_1_1_x86_64.whl"
echo "6eb9d4d759b292c83810dbee2e9e8e3fbfbf01d864e6e9811bae711fd74e1c2f  $wheel" | sha256sum -c -
python3 -m zipfile -e "$wheel" "$d"
cp "$JAVA_HOME/include/jni.h" "$d/jni.h"
chmod +x "$d/ziglang/zig"
test -f "$d/micropython-1.29.0/ports/embed/embed.mk"
test -f "$d/jni.h"
bash native/build.sh "$d"
bash native/check.sh "$d"
```

The build script expects the directory layout `$d/micropython-1.29.0/`, `$d/ziglang/`, and `$d/jni.h`. It uses its generated `jni_md.h` and a Zig ARM64 Linux-musl target configured for Android libc/libm, writes `libs/liblitepy.so`, and copies MicroPython's license into `assets/MicroPython-LICENSE.txt`. The original local ARM64 library SHA-256 was `9f8b47d0c57f67293cd0dc5ed11500675cce7d8f9c794ea396f4f6336df6754f`. Rebuilds may differ by toolchain/inputs; this historical hash is not a reproducible-build guarantee. The recovered `native/check.sh` exercises host computation and rejected operations after the ARM64 build. These preparation commands are not a new clean-build test.

## 3. Build the Android app

After both dependency files exist in `libs/`, use JDK 17+ and Android SDK platform 36, Build Tools 36.0.0. Set `ANDROID_SDK_ROOT` (or `ANDROID_HOME`). On Windows, run `pwsh -File .\build.ps1`; on Linux, run `bash build.sh`. Both use AAPT2/D8/zipalign/apksigner; both create a new local installation signing key by default, outside Git tracking. The Windows script can optionally embed pinned Codex and Alpine core artifacts using `-CoreDir` (see [构建内置版.md](../docs/构建内置版.md)); those large binaries are not checked in. Do not attempt to sign with an original user's key or import their account data. See [public test summary](../docs/测试报告.md) for historical results and unverified scope.

Licenses: [jsoup MIT](../assets/jsoup-LICENSE.txt), [MicroPython MIT](../assets/MicroPython-LICENSE.txt), [Codex license](../assets/Codex-LICENSE.txt) and [NOTICE](../assets/Codex-NOTICE.txt). The project's own licensing decision is not established by third-party notices.
