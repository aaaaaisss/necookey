# S9（JNI）— necookey 組み込み（試験、2026-12-07）

S9 = https://github.com/shuntilettuce/Japanese-IME-for-HarmonyOS-next （確認したコミット 0f58258）のかな漢字エンジンを JNI で呼ぶ。
リポジトリには .so とモデルを入れていない。無ければ S9 は読み込みに失敗して何もしない（従来の変換のまま、待ち時間もなし）。

## .so を作る
1. S9 リポジトリを取得し、`entry/` の上で `git apply <このフォルダ>/s9-neon-dot.patch`（ARM NEON/SDOT 化。engine.cpp・engine_neon.h）。
2. NDK r27c と clang・lld（clang 19 で確認）を用意して:
   `NDK_ROOT=... S9_SRC=<S9>/entry/src/main/cpp ./build-android.sh`
   NDK は sysroot だけ使うので、NDK 付属の clang が動かない aarch64 Linux でも作れる（その時は HOSTTAG=linux-x86_64 のまま、手元の clang を CXX に）。
   Android 24 向け、libc++ 静的、16KB ページ対応。依存は liblog/libm/libdl/libc のみ（約 960KB）。
3. `out/libs9.so` を `app/src/main/jniLibs/arm64-v8a/libs9.so` に置く。

## モデル
S9 のモデル `kkc_lex.bin`・`kkc_model.bin`（計 約 100MB）を `app/src/main/assets/s9/` に置く。初回に filesDir/s9/ へコピーして mmap する（端末の容量を約 105MB 追加で使う）。

## 中身
- `s9_jni.cpp`: JNI（`com.kazumaproject.markdownhelperkeyboard.s9.S9Native` の nativeOpen / nativeConvert / nativeClose）と C の入口 s9_open / s9_convert / s9_close。kkc_convert は mode 2（HarmonyOS 版と同じ段階式）、kkc_last_segments で 1 位の区切りを返す。
- `selftest.cpp`: Linux 上で C の入口を呼ぶ小試験。
- アプリ側: `S9Engine.kt`。打鍵中・ライブ変換では S9 を並行で走らせ最大 300ms 待ち、1 位が従来と違えば先頭に置く（従来 1 位は隣）。スペース変換も S9 の 1 位を先頭に。学習・ユーザー辞書の語が 1 位なら上書きしない。S9 が答えた時は SUMIRE-LM の並べ替えを省く。設定キー `necookey_s9_enabled`（既定オン、画面のスイッチは無し）。`proguard-rules.pro` で S9Native を keep。

## 未確認
実機での速さ・読み込み・候補の並び。S9 の語の区切りを文節に渡すので、スペース変換で区切りが細かくなる可能性。試験 PC（aarch64 Linux、2 スレッド）では 1 回 3〜30ms、読み込み直後の 1 回目 約 210ms。
