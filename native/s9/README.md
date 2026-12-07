# necookey × S9 (JNI) — 2026-12-07 local experiment (not committed)

APK: /workspace/work/out/necookey-exp-s9-1207.apk (fullStandard release, .exp, CI key, apksigner v2 OK, 133,209,794 bytes)

## Native
- s9_jni.cpp: JNI (com.kazumaproject.markdownhelperkeyboard.s9.S9Native nativeOpen/nativeConvert/nativeClose) + C entry s9_open/s9_convert/s9_close.
  mmap both model files, kkc_open, kkc_set_threads, kkc_set_suggest(1), kkc_convert mode 2 (staged, same as HarmonyOS napi), kkc_last_segments for the top path.
- build-android.sh: Debian clang 19 + lld, NDK r27c sysroot only (/workspace/tools/ndk-part, extracted from /workspace/tools/ndk.zip),
  --target=aarch64-linux-android24, libc++_static + libc++abi + libunwind static, -Wl,--exclude-libs,ALL, 16KB page alignment, llvm-strip.
  Output android/libs9.so (962,584 B; NEEDED liblog/libm/libdl/libc only) -> copied to app/src/main/jniLibs/arm64-v8a/libs9.so.
  Engine sources: /workspace/work/s9repo/entry/src/main/cpp (engine.cpp already has the NEON/SDOT patch applied; glide*.cpp linked too).
- Linux checks: linux/selftest (C entry), linux/libs9.so + jtest/ (real JNI via JDK17, same Java class name/signatures).

## App changes (necookey-learn, branch ctx-clean, uncommitted)
- new app/src/main/java/.../s9/S9Engine.kt (S9Native + S9Engine)
- new app/src/main/assets/s9/kkc_lex.bin, kkc_model.bin (sha256 match s9assets/sums.txt)
- new app/src/main/jniLibs/arm64-v8a/libs9.so
- app/proguard-rules.pro: -keep S9Native
- IMEService.kt: see s9-imeservice.patch (S9-only diff). onCreate warmUp; two-row bar: S9 started in parallel, awaited <=300ms, top passed as primaryOverride (legacy top stays next to it); SUMIRE-LM rerank skipped when S9 answered. Henkan path (setCandidatesWithoutPrediction): S9 top inserted first unless legacy top is learned/user-dict.
- Pref key necookey_s9_enabled (default true, no UI).
