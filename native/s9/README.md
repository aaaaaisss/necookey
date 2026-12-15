# S9（JNI）— necookey「AI の印」（2026-12-07 試験組み込み → 12-10 削除 → 12-15 印として再導入）

S9 = https://github.com/shuntilettuce/Japanese-IME-for-HarmonyOS-next （コミット 0f58258）のかな漢字エンジン（shuntelligence）を JNI で呼ぶ。
変換結果（入力欄・確定）は古典（Sumire＋ラティス＋リランカー）の 1 位のまま。S9 は「印」を付けるだけ:
打つ手が 150ms 止まったら裏の低優先スレッドで S9 の 1 位（常にモデル、上位 64 経路、`s9_mark` / `nativeMark`）を出し、
古典の 1 位と読みでそろえて違う範囲（同じ読み）のうち、S9 の 1 位・2 位の差 ≥ 500 のものだけ、そのチップに小さな点を付ける。
チップの候補の 1 番目が S9 の表記、点のチップのタップで S9 の表記を受け入れる（2 番目に元の表記）。学習・ユーザー辞書・確定履歴で
決まった語には付けない。設定「AI の印を出す」で切れる。キーボードを閉じたらモデルを手放す。
設計と数値: nk-dia/h1215/mark/MARK_RESULTS.md（オフライン）、アプリ側 converter/candidatebar/AiMarks.kt・s9/S9Engine.kt。

## .so
CI（.github/workflows/necookey-debug-apk.yml「Build libs9.so」）が S9 のソースを 0f58258 から取り、`s9-neon-dot.patch` を当てて
`build-android.sh`（NDK の clang、Android 24、libc++ 静的、16KB ページ）で作り、`app/src/main/jniLibs/arm64-v8a/libs9.so` に置く（約 1MB）。
手元: `NDK_ROOT=... S9_SRC=<S9>/entry/src/main/cpp CXX=<ndk>/bin/clang++ STRIP=<ndk>/bin/llvm-strip ./build-android.sh`。
.so が無ければ S9 は読み込みに失敗して何もしない（印が出ないだけ）。

## モデル
APK には入れない（約 105MB）。端末の設定「AI のモデルを読み込む」で shuntelligence-v9 リリースの
`kkc_lex_v6.bin`（96.4MB）と `kkc_model_s9v5.bin`（8.3MB）を選ぶ（1 つずつでも可。中身の先頭 KKL2/KKM1 で見分ける）→ filesDir/s9/ に写して mmap。
https://github.com/shuntilettuce/Japanese-IME-for-HarmonyOS-next/releases/tag/shuntelligence-v9 。モデルは CC BY 4.0（shuntelligence (shuntilettuce)）、
辞書は CC BY-SA 4.0。`app/src/main/assets/s9/kkc_lex.bin`・`kkc_model.bin` を置いてビルドすれば同梱（初回に filesDir へ写す）。

## 中身
- `s9_jni.cpp`: JNI（`com.kazumaproject.markdownhelperkeyboard.s9.S9Native` の nativeOpen / nativeConvert / nativeMark / nativeClose）と C の入口
  s9_open / s9_convert / s9_mark / s9_close。打ち間違いの直しは切る。
- `selftest.cpp`: Linux 上で C の入口を呼ぶ小試験。
- サーバ（Neoverse 級、1 スレッド、NEON/SDOT）で s9_mark: big 300 文 中央 9.5ms・p95 21ms・読み込み直後の 1 回目 約 230ms、
  オフライン測定（h1215/s9/out_big.txt）と 1 位・差とも 300/300 一致。
