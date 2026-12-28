#!/bin/sh
# libnkcore.so（arm64-v8a）を作る。NDK は sysroot だけ使う（native/s9 と同じ方式）。
# 例: NDK_ROOT=~/android-ndk-r27c ./build-android.sh
set -e
: "${NDK_ROOT:?NDK_ROOT（android-ndk の場所）を指定}"
HOSTTAG=${HOSTTAG:-linux-x86_64}
NDK=$NDK_ROOT/toolchains/llvm/prebuilt/$HOSTTAG
SYS=$NDK/sysroot
RES=$(ls -d $NDK/lib/clang/*)
RT=$RES/lib/linux
CXX=${CXX:-clang++}
STRIP=${STRIP:-llvm-strip}
OUT=${OUT:-$(pwd)/out}; mkdir -p $OUT
T="--target=aarch64-linux-android24 --sysroot=$SYS"
$CXX $T -std=c++17 -O3 -ffp-contract=fast -fno-math-errno -fPIC -fvisibility=hidden \
  -ffunction-sections -fdata-sections -DNDEBUG -c nkcore_jni.cpp -o $OUT/nkcore_jni.o
$CXX $T -fuse-ld=lld -shared -o $OUT/libnkcore.so $OUT/nkcore_jni.o \
  -nostdlib++ $SYS/usr/lib/aarch64-linux-android/libc++_static.a $SYS/usr/lib/aarch64-linux-android/libc++abi.a \
  -rtlib=compiler-rt -resource-dir=$RES -unwindlib=none $RT/aarch64/libunwind.a \
  -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 -Wl,--no-undefined -Wl,-z,noexecstack -lm -ldl -lc
$STRIP --strip-unneeded $OUT/libnkcore.so
ls -la $OUT/libnkcore.so
