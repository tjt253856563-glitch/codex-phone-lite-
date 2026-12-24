#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
umask 077
export LC_ALL=C
base="$HOME/.codex-phone-lite"
version=0.177.4
alpine_version=3.24.2
mode="${PHONE_LITE_MODE:-init}"
[ ! -L "$base" ] || { printf 'PHONE_INIT_ERROR publish\n'; exit 2; }
mkdir -p "$base"
chmod 700 "$base"
prefix="${PREFIX:-/data/data/com.termux/files/usr}"

case "$(uname -m)" in
    aarch64)
        arch=aarch64
        codex_hash=39a5b8cd5305c994339e0bcab45e5abba0135c06c04a062c2a74fef41e099be0
        alpine_hash=9bf70a7f18ea44094cbb5f70c58f9af129c8214745743db0e68e5502cc2ce773
        codex_bytes=88661154
        alpine_bytes=4028030
        ;;
    x86_64)
        arch=x86_64
        codex_hash=1f70e9620f311f9c40ff2463ae3f5b44227459464104af5af047ed1bc68af121
        alpine_hash=c5ca053cfe1d85c5b96dff8b9bc57045f7f184a30ffb6b65776409ca90388677
        codex_bytes=88955035
        alpine_bytes=3701382
        ;;
    *) printf 'PHONE_UNSUPPORTED_ARCH\n'; exit 2;;
esac

runtime="$base/runtime-$version"
cache="$base/downloads"
alpine_file="$cache/alpine-minirootfs-$alpine_version-$arch.tar.gz"
asset="codex-$arch-unknown-linux-musl.zst"
codex_file="$cache/$version-$asset"
progress_file=""
if [[ "${PHONE_LITE_SETUP_ID:-}" =~ ^[0-9]{1,19}$ ]]; then
    progress_file="$base/setup-${PHONE_LITE_SETUP_ID}"
fi

if [ "$mode" = health ]; then
    # Check the existing worker's exclusive lease. Never start a second Codex or read user data here.
    if [ -f "$runtime/READY" ] && [ -f "$base/worker.lock" ] && [ ! -L "$base/worker.lock" ]; then
        exec 8<"$base/worker.lock"
        if flock -n -E 77 8; then :; elif [ "$?" = 77 ]; then printf 'PHONE_WORKER_ACTIVE\n'; fi
    fi
    exit 0
fi
if [ "$mode" = progress ]; then
    [ -n "$progress_file" ] && [ -f "$progress_file" ] && [ ! -L "$progress_file" ] || exit 0
    IFS= read -r progress <"$progress_file" || exit 0
    bytes=0
    total=0
    case "$progress" in
        alpine) file="$alpine_file"; total="$alpine_bytes";;
        codex) file="$codex_file"; total="$codex_bytes";;
        packages|lock|probe|publish) file="";;
        *) exit 0;;
    esac
    if [ -n "$file" ] && [ ! -L "$cache" ] && [ ! -L "$file" ] && [ -f "$file" ]; then
        bytes="$(stat -c %s -- "$file" 2>/dev/null || printf 0)"
    fi
    printf 'PHONE_SETUP %s %s %s\n' "$progress" "$bytes" "$total"
    exit
fi

check_runtime() {
    [ -x "$1/root/usr/local/bin/codex" ] && [ -x "$prefix/bin/proot" ] || return 1
    found="$(env -u LD_PRELOAD PROOT_NO_SECCOMP=1 timeout 25 "$prefix/bin/proot" --kill-on-exit -r "$1/root" -w / \
        /usr/local/bin/codex --version 2>/dev/null)" || return 1
    [ "$found" = "codex-cli $version" ]
}
if [ "$mode" = probe ]; then
    if [ -f "$runtime/READY" ] && check_runtime "$runtime"; then
        printf 'PHONE_READY %s\n' "$version"
    else
        printf 'PHONE_MISSING\n'
    fi
    exit
fi
if [ "$mode" = run ]; then
    [ -f "$runtime/READY" ] && [ -x "$prefix/bin/python" ] || { printf 'PHONE_MISSING\n'; exit 3; }
    export PHONE_LINK_SECRET="__PHONE_SECRET__"
    exec "$prefix/bin/python" -c "$(cat <<'PHONE_PYTHON'
__PHONE_PYTHON__
PHONE_PYTHON
)" "$base" "$runtime" "__PHONE_PORT__"
fi
[ "$mode" = init ] || exit 2

set_stage() {
    stage="$1"
    if [ -n "$progress_file" ] && [ ! -L "$progress_file" ]; then
        printf '%s\n' "$stage" >"$progress_file" || :
    fi
}
set_stage packages
finish() {
    status=$?
    if [ "$status" -ne 0 ]; then printf 'PHONE_INIT_ERROR %s\n' "$stage"; fi
    if [ -n "${temp:-}" ]; then rm -rf -- "$temp"; fi
    if [ -n "$progress_file" ]; then rm -f -- "$progress_file"; fi
}
trap finish EXIT

need=()
for package in curl proot python zstd util-linux; do
    case "$package" in util-linux) program=flock;; *) program="$package";; esac
    if [ ! -x "$prefix/bin/$program" ]; then need+=("$package"); fi
done
if [ "${#need[@]}" -gt 0 ]; then
    pkg update -y >&2
    pkg install -y "${need[@]}" >&2
fi

set_stage lock
exec 9>"$base/install.lock"
flock -w 15 9
if [ -f "$runtime/READY" ] && check_runtime "$runtime"; then
    printf 'PHONE_READY %s\n' "$version"
    exit
fi

temp="$(mktemp -d "$base/.install.XXXXXXXX")"
mkdir -p "$temp/new/root"
fetch() {
    local url="$1" file="$2" hash="$3" bytes="$4" count=0
    [ ! -L "$file" ] || return 1
    if [ -f "$file" ]; then count="$(wc -c <"$file")"; fi
    if [ "$count" -eq "$bytes" ] && printf '%s  %s\n' "$hash" "$file" | sha256sum -c - >&2; then return; fi
    if [ -n "${PHONE_LITE_APK:-}" ]; then
        local payload="$asset"
        if [ "$file" = "$alpine_file" ]; then payload="$(basename "$alpine_file")"; fi
        if "$prefix/bin/python" -I - "$PHONE_LITE_APK" "$payload" "$temp/core.zst" "$bytes" <<'BUNDLED'
import base64, shutil, sys, zipfile
try:
    with zipfile.ZipFile(base64.b64decode(sys.argv[1]).decode()) as apk:
        info = apk.getinfo("assets/" + sys.argv[2])
        if info.file_size != int(sys.argv[4]): sys.exit(1)
        with apk.open(info) as source, open(sys.argv[3], "xb") as dest:
            shutil.copyfileobj(source, dest)
except (KeyError, OSError, ValueError, zipfile.BadZipFile):
    sys.exit(1)
BUNDLED
        then
            printf '%s  %s\n' "$hash" "$temp/core.zst" | sha256sum -c - >&2 || return 1
            mv -- "$temp/core.zst" "$file"
            return
        fi
    fi
    if [ "$count" -ge "$bytes" ]; then rm -f -- "$file"; fi
    if ! curl --proto '=https' --proto-redir '=https' --fail --silent --show-error --location \
        --connect-timeout 20 --max-time 1800 --continue-at - --output "$file" "$url" >&2; then
        return 1
    fi
    if [ "$(wc -c <"$file")" -ne "$bytes" ] || ! printf '%s  %s\n' "$hash" "$file" | sha256sum -c - >&2; then
        rm -f -- "$file"
        return 1
    fi
}

set_stage alpine
[ ! -L "$cache" ] || exit 1
mkdir -p "$cache"
fetch "https://dl-cdn.alpinelinux.org/alpine/v3.24/releases/$arch/alpine-minirootfs-$alpine_version-$arch.tar.gz" \
    "$alpine_file" "$alpine_hash" "$alpine_bytes"
tar -xzf "$alpine_file" --no-same-owner -C "$temp/new/root" >&2
mkdir -p "$temp/new/root/usr/local/bin" "$temp/new/root/lite" \
    "$temp/new/root/etc/codex" "$base/state/registry" "$base/state/home" "$base/state/workspace"
# Use the Android-side Termux CA bundle when running. The destination is a real bind target.
touch "$temp/new/root/etc/phone-ca.pem"
cat >"$temp/new/root/etc/codex/requirements.toml" <<'PHONE_REQUIREMENTS'
allowed_approval_policies = ["never"]
allowed_sandbox_modes = ["read-only"]
allowed_web_search_modes = ["disabled"]

[feature_requirements]
shell_tool = false
unified_exec = false
PHONE_REQUIREMENTS

set_stage codex
fetch "https://github.com/openai/codex/releases/download/rust-v$version/$asset" "$codex_file" "$codex_hash" "$codex_bytes"
zstd -q -d "$codex_file" -o "$temp/new/root/usr/local/bin/codex"
chmod 755 "$temp/new/root/usr/local/bin/codex"
mkdir -p "$temp/new/root/tmp"
printf '127.0.0.1 localhost\n::1 localhost\n' >"$temp/new/root/etc/hosts"
touch "$temp/new/root/etc/resolv.conf"
set_stage probe
check_runtime "$temp/new"
printf 'codex-cli %s\n' "$version" >"$temp/new/READY"
set_stage publish
if [ -d "$runtime" ]; then mv -- "$runtime" "$temp/invalid"; fi
if ! mv -- "$temp/new" "$runtime"; then
    if [ -d "$temp/invalid" ]; then mv -- "$temp/invalid" "$runtime"; fi
    exit 1
fi
printf 'PHONE_READY %s\n' "$version"
rm -f -- "$alpine_file" "$codex_file"
