#!/bin/sh
set -e
NDK=/workspace/tools/ndk-part/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64
SYS=$NDK/sysroot
RES=$(ls -d $NDK/lib/clang/*)
RT=$RES/lib/linux
SRC=/workspace/work/s9repo/entry/src/main/cpp
OUT=/workspace/work/s9jni/android; mkdir -p $OUT
T="--target=aarch64-linux-android24 --sysroot=$SYS"
CXXF="$T -std=c++17 -O3 -ffp-contract=fast -fno-math-errno -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections -I$SRC -DNDEBUG"
[ -n "$SKIPENG" ] || { for f in engine glide glide_nn; do clang++ $CXXF -c $SRC/$f.cpp -o $OUT/$f.o & done; }
clang++ $CXXF -c s9_jni.cpp -o $OUT/s9_jni.o
wait
clang++ $T -fuse-ld=lld -shared -o $OUT/libs9.so $OUT/s9_jni.o $OUT/engine.o $OUT/glide.o $OUT/glide_nn.o \
  -nostdlib++ $SYS/usr/lib/aarch64-linux-android/libc++_static.a $SYS/usr/lib/aarch64-linux-android/libc++abi.a \
  -rtlib=compiler-rt -resource-dir=$RES -unwindlib=none $RT/aarch64/libunwind.a \
  -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 -Wl,--no-undefined -Wl,-z,noexecstack -llog -lm -ldl -lc
llvm-strip --strip-unneeded $OUT/libs9.so
ls -la $OUT/libs9.so
