#!/bin/bash
set -eu
d="$1"
export PATH="$d/ziglang:$d:$PATH"
export ZIG_GLOBAL_CACHE_DIR="$d/cache" ZIG_LOCAL_CACHE_DIR="$d/local"
mkdir "$d/check"
cp native/{lite.c,test.c,mpconfigport.h} "$d/check/"
cd "$d/check"
cp ../mp/Makefile ../mp/jni_md.h .
make -j4 CC="zig cc -target x86_64-linux-musl -isystem $d/ziglang/lib/include -isystem $d/ziglang/lib/libc/include/x86_64-linux-musl -isystem $d/ziglang/lib/libc/include/generic-musl" >/dev/null
e=micropython_embed
zig cc -target x86_64-linux-musl -DNDEBUG -O2 -I. -I.. -I$e -I../micropython-1.29.0 test.c $e/py/*.c $e/port/embed_util.c $e/shared/runtime/gchelper_generic.c -o job
./job 'print(sum(int(x) for x in data.split(",")))' '8,13,21' 0
./job 'print(1/0)' '' 1
./job 'import os' '' 1
./job 'print(open("dummy"))' '' 1
./job 'import math;print(math.sqrt(144),sorted(set([3,3,1])))' '' 0
./job 'print("A"*66000)' '' 2
./job 'print("测试",len("中文"))' '' 0
