#!/bin/sh
# libs9.so（arm64-v8a）を作る。NDK は sysroot だけ使う（aarch64 の Linux でも動く）。
# 例: NDK_ROOT=~/android-ndk-r27c S9_SRC=~/Japanese-IME-for-HarmonyOS-next/entry/src/main/cpp ./build-android.sh
set -e
: "${NDK_ROOT:?NDK_ROOT（android-ndk-r27c の場所）を指定}"
: "${S9_SRC:?S9_SRC（S9 リポジトリの entry/src/main/cpp、s9-neon-dot.patch を当てたもの）を指定}"
HOSTTAG=${HOSTTAG:-linux-x86_64}
NDK=$NDK_ROOT/toolchains/llvm/prebuilt/$HOSTTAG
SYS=$NDK/sysroot
RES=$(ls -d $NDK/lib/clang/*)
RT=$RES/lib/linux
SRC=$S9_SRC
CXX=${CXX:-clang++}
STRIP=${STRIP:-llvm-strip}
OUT=${OUT:-$(pwd)/out}; mkdir -p $OUT
T="--target=aarch64-linux-android24 --sysroot=$SYS"
CXXF="$T -std=c++17 -O3 -ffp-contract=fast -fno-math-errno -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections -I$SRC -DNDEBUG"
# engine.cpp は s9_judge.cpp が取り込む（判定口がラティスの中身に触るため）。engine.o はそれで作る。
[ -n "$SKIPENG" ] || { $CXX $CXXF -c s9_judge.cpp -o $OUT/engine.o & for f in glide glide_nn; do $CXX $CXXF -c $SRC/$f.cpp -o $OUT/$f.o & done; }
$CXX $CXXF -c s9_jni.cpp -o $OUT/s9_jni.o
wait
$CXX $T -fuse-ld=lld -shared -o $OUT/libs9.so $OUT/s9_jni.o $OUT/engine.o $OUT/glide.o $OUT/glide_nn.o \
  -nostdlib++ $SYS/usr/lib/aarch64-linux-android/libc++_static.a $SYS/usr/lib/aarch64-linux-android/libc++abi.a \
  -rtlib=compiler-rt -resource-dir=$RES -unwindlib=none $RT/aarch64/libunwind.a \
  -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 -Wl,--no-undefined -Wl,-z,noexecstack -llog -lm -ldl -lc
$STRIP --strip-unneeded $OUT/libs9.so
ls -la $OUT/libs9.so
