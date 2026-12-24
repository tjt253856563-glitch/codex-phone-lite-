#!/bin/bash
set -eu
project="$(pwd)"
d="$1"
export ZIG_GLOBAL_CACHE_DIR="$d/cache" ZIG_LOCAL_CACHE_DIR="$d/local"
export PATH="$d/ziglang:$d:$PATH"
mkdir -p "$d/mp"
cp native/{mpconfigport.h,lite.c} "$d/mp/"
cd "$d/mp"
cat >jni_md.h <<'HEADER'
#define JNIEXPORT __attribute__((visibility("default")))
#define JNIIMPORT
#define JNICALL
typedef int jint;
typedef long long jlong;
typedef signed char jbyte;
HEADER
cat >Makefile <<'MAKE'
MICROPYTHON_TOP = ../micropython-1.29.0
include $(MICROPYTHON_TOP)/ports/embed/embed.mk
MAKE
export CC="zig cc -target aarch64-linux-musl -isystem $d/ziglang/lib/include -isystem $d/ziglang/lib/libc/include/aarch64-linux-musl -isystem $d/ziglang/lib/libc/include/generic-musl -fPIC -ffixed-x18 -O2 -DNDEBUG"
make -j3 CC="$CC" CPP="$CC -E" 
e=micropython_embed
# Import Android's public libc and libm at load time. No host system code is linked.
echo 'void anchor(void){}' >stub.c
for lib in libc libm;do
  $CC -nostdlib -shared -Wl,-soname,$lib.so -o $lib.so stub.c
done
$CC -nostdlib -shared -Wl,-z,max-page-size=16384 -Wl,-soname,liblitepy.so -Wl,--no-as-needed ./libc.so ./libm.so -fvisibility=hidden -I. -I.. -I$e -I../micropython-1.29.0 -fno-stack-protector -fno-sanitize=all -ffunction-sections -fdata-sections -Wl,--gc-sections -s lite.c $e/py/*.c $e/port/embed_util.c $e/shared/runtime/gchelper_generic.c -o liblitepy.so
readelf -d liblitepy.so|grep NEEDED
readelf -Ws liblitepy.so | awk '$7=="UND" || /Java_app/ {print $8}'
cp liblitepy.so "$project/libs/"
cp ../micropython-1.29.0/LICENSE "$project/assets/MicroPython-LICENSE.txt"
