> **2026-12-29 辞書共通化**: 端末 system 辞書と接続行列は APK に同梱しなくなった。古典変換の主辞書は
> 読み込み済み S9 辞書（KKL2、filesDir/s9/kkc_lex.bin）で、辞書辺も接続コストもそこから取る
> （S9DiffLexicon）。`dictionary-src/system/` と `connectionId.dat.zip` はテスト・評価の入力として残るだけ。
> 以下は共通化前の system 辞書再生成の記録として読むこと。
>
> **2026-12-29 差分辺の罰と補助辞書の復帰**: 影評価（big4000 純 Viterbi）で exact 最大級だった
> 「S9 主辞書 + 差分辺（旧 system 辞書に無いタプル）だけ罰 500 + 補助辞書」の形に戻した
> （core+s9diff+500: exact 1671 / 直し 41 / 壊し 14 / 重み +13、S9 単独罰なし: 1660 / 50 / 34 / −18。
> 実装条件そのもの（S9 + 差分罰 500 + 補助）は exact 1668 / 直し 45 / 壊し 21 / 重み +3 / 全部かな 24 で、
> core 形との差は旧 system 辞書にだけある辺 7,064 件が無い分。ハッシュ偽陽性込みでも同数字）。
> 旧辞書への所属判定は辞書自体を戻さず、ビルド時生成のソート済み 32bit ハッシュ集合アセット
> （`system/system_tuple_hash.nksh`、約 129 万件・約 5MB、build.gradle の `generateSystemTupleHash` が
> `dictionary-src/system/` から生成）で行う。偽陽性約 0.03% では差分辺が罰を逃れるだけ。
> 補助辞書（wiki・地名・人名）も APK に戻した（実効既定オン。wiki・人名はラティス辺、地名は予測のみ）。
> system 辞書を再生成したら、ハッシュ集合はビルドで自動的に作り直される（入力ファイルの変更で再生成）。

# システム辞書 作り直し 引き継ぎ（2026-10-28、conv-dialect 190c387 時点）

11 月の辞書再生成担当向け。対象は `app/dictionary-src/system/{tango,yomi,token}.dat.zip`（LOUDS 3 点セット。ビルド時に
`generateCompactSystemDictionary` が `build/generated/compactSystemDictionary/assets/system/system.compact.kdict` に変換）。

## 1. 事例「おこってる → 怒ってる が pool50 に無い」の原因

LatticeProbeTest（`NK_PROBE=おこってる`）と辞書ダンプで確認した。

- **怒る（おこる）自体はある**：おこる/怒る 837（五段 基本形）コスト 2600（起こる 2610 とほぼ同じ）。怒ら 2767・怒り 4100・怒れ・怒ろ もある。
- **連用タ接続 おこっ/怒っ（id 841）だけが欠落**。`いかっ/怒っ` 841 はあるが `おこっ/怒っ` が無い。
  → 「おこって…」のラティスに 怒っ ノードが生えないので、どの設定でも pool に出ない（コストの問題ではない）。
- **煽る に おこ の読みが付いている**：おこる/煽る 5478、おこっ/煽っ 5491、おこら/煽ら 5354 … 活用 10 形すべて＋語幹 おこ/煽（577）4488。
  正しい あおっ/煽っ 3994 も別にある。これにより実機上段は 1 位 起こってる、2 位 **煽ってる**（13104 / 15664）。
  同様に `あふ`（煽る の歴史的仮名）も 10 形ある。
- 修正方針（再生成時）：元データに `おこっ 怒っ 841`（必要なら おこん 怒ん 等の撥音形も）を追加、`煽` の読み おこ 系を削除。
  再生成せずに直すなら SystemDictionaryErrata と同様の読み込み時パッチが要るが、追加は表記トライの再構築が要るので非推奨。

## 2. 読みズレ・欠落の簡易チェック（tools/dict_check/）

```sh
. /workspace/tools/env.sh
# 1) 全語ダンプ（読み\t表記\t左ID\t右ID\tコスト、約 129 万行・60MB、gradle 込み 5 分弱）
NK_DICT_DUMP=/tmp/dc/dict.tsv ./gradlew --no-daemon :app:testFullStandardDebugUnitTest \
  --tests '*SystemDictionaryDumpTest*' --max-workers=2 > /tmp/dc/log 2>&1
# 2) チェック（15 秒）。出力は dict.tsv と同じディレクトリ
python3 tools/dict_check/check.py /tmp/dc/dict.tsv /tmp/dc
```

ダンプは `app/src/test/.../quality/SystemDictionaryDumpTest.kt`（表記は辞書そのまま、Errata 非適用）。品詞名は `assets/id.def`。
新辞書でも同じ手順で回せるので、**再生成前後で件数が減っていること**を確認に使う。誤検出が多いので目視前提。

2026-10-28 の結果（1,291,710 語）:

| 出力 | 件数 | 中身 |
|---|---|---|
| basic_missing.tsv | 1 | `basic_words.tsv`（基本語リスト、追記して使う）の欠落/コスト>9000。**おこっ/怒っ MISSING** |
| godan_gap.tsv | 143 / 五段基本形 13,285 | 五段で基本形はあるのに連用タ接続が無い（サ行と〜ゆく は除外）。**1 位が おこる/怒る**、次が こう/買う（「買う」を こう と読む関西形）。以降は 言うまい・柿食う・頑張るぞ 等のフレーズ登録で誤検出 |
| reading_suspects.tsv | 1,957（score≥2: 1,201） | 漢字 1 字＋送り仮名の語で、その語幹読みが他の語でほぼ使われず、同じ読み＋送り仮名の別漢字語がある。score→コスト順 |

reading_suspects の例：煽/おこ（270 位、別漢字語 怒る）・煽/あふ、続/つず（つずく 続く 1198、づ→ず の誤読み入力救済の可能性あり）、
寂/さみ・付/ず・逝/ゆ・損/そこ などは正当な読みも混ざる（来/こ・言/ゆ・得/う は誤検出）。漢字の音訓表を入れれば精度は上がる（未実装）。

## 3. ベースアプリ（upstream）の辞書更新を取り込む場合の手順案

1. upstream の該当コミットから `app/dictionary-src/system/*.dat.zip`（＋変わっていれば `connectionId.dat.zip`・`assets/pos_table.dat`・`id.def`）だけを持ってくる。
   左右 ID 体系（id.def）が変わると、ID 直書きのコード（VerbInflectionCost・PosPairPenalty・方言ノード等）を全部見直すこと。
2. `./gradlew --no-daemon :app:testFullStandardDebugUnitTest --tests '*CompactSystemDictionaryMmapTest*'` 等で読み込みを確認。
3. 2 章のダンプ＋check.py を新旧で回し、件数・おこっ/怒っ・煽/おこ を確認。
4. 4 章の前後比較。悪化文は LatticeProbeTest でノード有無を確認。
5. 独自に直した誤り（1 章・Errata）を upstream 側にも報告しておくと次回から楽。

## 4. 179 文 / reg 109 / dia 20 で前後比較

- 入力：`tools/eval_border/in.tsv`（179）・`reg.tsv`（109）・`dia.tsv`（20）。評価は `ev3.py`、定義と基準値は `tools/eval_border/RESULTS.md`（既定構成 exact 117 / lenient 158 / 致命 4 / ツギハギ 1、reg 96、dia 18）。
- ラティス表 `lc_np1m.slc` は**コミット対象外**：`git show origin/lm-data:lc_np1m.slc > ../eval/lc_np1m.slc`（lm-data 63732f8）。`eval/` もリポジトリに入れない。

```sh
. /workspace/tools/env.sh
export NK_LATTICE_COST=$PWD/../eval/lc_np1m.slc
for s in in reg dia; do tools/eval_border/run.sh /tmp/new_$s tools/eval_border/$s.tsv; done   # 1 本ずつ（gradle 同時起動しない）
python3 tools/eval_border/ev3.py tools/eval_border/in.tsv /tmp/old_in/cands.tsv /tmp/new_in/cands.tsv
```

- 旧辞書側（/tmp/old_*）は辞書差し替え前に同じコマンドで取っておく。
- 1 回の JVM で複数設定を出すなら `NK_CONFIGS="base:;noerr:err=0"`（キーは SumireNbestDumpTest の KDoc：dinf dcost kdia kpen ha hat err）。出力は `cands.tsv.名前`。
- 回帰ガード `DeviceConfigRegressionGuardTest`（買って／県庁／困難／広島県／三年）も流す（表が無いとスキップ）。

## 5. SystemDictionaryErrata は再生成後に削除

`app/src/main/java/.../converter/graph/SystemDictionaryErrata.kt` は `季も桃も桃のうち → 李も桃も桃のうち`（b005）を読み込み時に置換しているだけ。
元データで直して再生成したら、クラス・GraphBuilder の `SystemDictionaryErrata.fix(...)` 呼び出し・`SystemDictionaryErrataTest`・
SumireNbestDumpTest の `err` キーをまとめて削除する。

## 6. 残課題（辞書以外）

- 県庁ガード NG：けんちょうにいった → 1 位 堅調に行った（正解 3 位、ガードは top5 で許容中）。同音異義。
- 境界 b001（ここではきものを… → では着物）・b014（きのうはいたくつがない → 機能は痛く注がない、正解 8 位）。
- 同音異義 16 件はリランカー待ち（表は APK 非同梱・ローカルにも無い）。

## 本家スミレ辞書との比較（2026-10-28 確認）

- 本家：KazumaProject/JapaneseKeyboard（dev 58b6bd9b, 2026-10-27）。辞書の生成元は KazumaProject/kotlin-kana-kanji-converter（手修正は `src/main/kotlin/Constants.kt`）。
- necookey の `dictionary-src/system` は本家 c306c054（2026-09-17）と同一。connectionId・pos_table・id.def・ngram も本家最新と同一。
- 本家最新 system 辞書との差分は追加 4 語のみ（えーあい/AI、したせん/下線、ひとくふう/一工夫、ふたくふう/二工夫）、削除 0。おこっ/怒っ の欠落・煽 の おこ 読みは本家でも未修正（怒る は Constants.kt で基本形だけ手追加されているのが原因）。
- 比較方法：`NK_DICT_SRC=<本家の system ディレクトリ> NK_DICT_DUMP=... ./gradlew ... --tests '*SystemDictionaryDumpTest*'` で両方ダンプして sort/comm。
- 本家の大きな変更は 143 カテゴリの「分類辞書」（categories/、約 14MB、既定 OFF、wiki/neologd/人名/地名を再分類）、standalone unigram（system_ngram_standalone_unigram.dat＋FindPath 変更）、LOUDSWithTermId の境界ループ修正（9162aadc）。necookey は旧形式の wiki/places/person_name を使っており、分類辞書の取り込みはローダー・設定 UI の移植が必要で APK も増える。
