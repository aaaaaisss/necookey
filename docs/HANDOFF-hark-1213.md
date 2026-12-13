# Hark 作業の引き継ぎ（2026-12-13）

Hark 側の作業（並べ替え・小表・h57 表・画面文脈）をこの枝 `lean-1211` に全部載せた。以後は他の AI がここから続ける。
私的データ（利用者の変換・訂正ログ、画面の生ログ）は repo に入れていない。数値の一部はそれで測ったもの（中身は書かない）。

## 入れたもの（ae4740c の上）
| コミット | 内容 |
|---|---|
| h57 表採用 | `app/build.gradle` の SUMIRE-LM 表を h56 → h57（lm-data `f45cfb2` の `sumire_lm_h57.zip`、sha256 `5b7a966f…6deb3`）。大検証 4,000 文: exact 2123→2355、誤漢字 694→594、区切り/ありえない 170→134（直し 214／壊し 114）。ゲート in 145→150、reg 96→102、dev 82→84、conv 40→47。 |
| 小表 NKT1 mmap | dep_cue / topic_vec / disc_rerank をヒープに展開せず mmap（約 18.8MB 減）。`SortedKeyTable`、`RerankTableFormatTest`。出力は旧版とダンプ完全一致。 |
| sumire_lm 直 mmap | 50.4MB の表を files/ にコピーせず APK のアセット（無圧縮 Stored）から直接 mmap。`TableSource` / `AssetTableSource`、`TableSourceTest`。 |
| 画面 段1 | `ScreenNodeFilter`: アクセシビリティの本文ノードだけ読む（ボタン・短い UI ラベルを捨ててから文字数上限）。評価セットは変化 0（効くのは端末上）。 |
| 画面 段2 | `ContextLexicon.hiraganaWordsOf`: 画面のひらがなだけの語（3〜8 字）を拾い、同じひらがな表記のノードに画面の語と同じ加点（画面に「ねむい」→ねむい）。既定オン。画面ひらがなセット rel exact 4→5（直し 1／壊し 0）、adv 7→7、他の全セット変化 0、訂正ログ（画面つき 39 行）7→7。`ContextLexiconHiraganaTest`。 |
| 本文書・tools | `tools/eval_hark/`（評価の駆動）、`tools/sumire_lm_h57/`（h57 表の作成道具）。 |

## 表（SUMIRE-LM リランカー）の取得・取り込み
- 置き場: 枝 `lm-data` の `f45cfb2`（push 済み）。build.gradle が `raw.githubusercontent.com/aaaaaisss/necookey/f45cfb2…/sumire_lm_h57.zip` を取って sha256 照合し、アセット `sumire_lm/` に展開する。
- `-PsumireLmTable=false` で取らない（表なし＝リランカーなし。単体テスト・評価はこれで回す）。repo が非公開で CI から取れない時は `-PsumireLmTableFile=PATH`。
- 方針（利用者決定 12-13）: 表は APK と別配布へ移る。設定「変換の表（リランカー）を読み込む」で zip を取り込み → `files/sumire_lm/` に展開して mmap（`SumireLmTableStore`）。読み込み順は 外部 files/sumire_lm → 内部 files/sumire_lm → アセット。h57 を取り込めば h56 は上書きされるので自動削除はしない。

## 評価のやり方
- 駆動: `tools/eval_hark/port-eval2.sh NAME`（Robolectric の `SumireNbestDumpTest` と `CorrectionRankEvalTest` を回し、セットごとに候補をダンプ → `port-cmp.py PREV NAME` で前回比）。`ev.sh` はそれを h57 表・画面セット付きで呼ぶ版。重い処理は `heavy.sh` で 1 本ずつ、gradle は `--max-workers=1`。
  - 例: `env NK_SCREEN_NODES=1 PREV=s1 bash ev.sh s2 --tests '*ContextLexiconHiraganaTest*'`
  - 追加セットの比較: `python3 setx_eval.py BASE NEW SETNAME SETFILE [--private]`。大検証: `up_cmp.py OLD NEW big big.tsv`。
  - スクリプト内のパスは Hark のサンドボックス（/workspace/work/…）のまま。環境変数 `WT`（worktree）、`RERANK`（展開済みの表ディレクトリ）、`EXTRA_SETS`、`EXTRA_TESTS` で差し替える。
- セット（列: id split context reading expected [screen]）: `tools/eval_border/` の in / reg / dia / screen1209、`tools/eval_hark/sets/` の screen_names・screen_hira1213（作文、`_b`＝画面なし版）・hai（はい の探り）。dev（端末由来）と corr（訂正ログ由来）は私的なので入れていない。
- 合格の見方: 壊し 0 は絶対ではない。直し／壊しの数と、壊しが本当の誤りか（表記ゆれ・自然な同音か）を見て損得で決める。小さいセットだけでなく大検証 4,000 文でも見る（合わせ込み対策）。
- 大検証セット `big.tsv`: 口語コーパスの held 部分（掲示板・status ok・漢字を含む・読み 5〜32 字のひらがな、評価セットと重複除去、md5 順に 4,000 文）。作り方 `tools/eval_hark/build_held.py`。
- コーパス（repo に入れない、計 28GB）: 公開の口語コーパス（Open2ch 対話コーパス ほか、サンドボックスの casual-corpus/raw の open2ch・cpjd_text・mrmp・rpc）を正規化・重複除去（clean/・dedup/）して UniDic（fugashi + unidic-lite）で分かち書き、train/held に分割。書き言葉は CC-100 日本語（約 9.65 億語）。評価セットの 6 字以上の節と学習対の文は数えから除外（`common.py`）。
- h57 表の作り方（`tools/sumire_lm_h57/`）: prep_cas / prep_cc → vocab → count（片ごとの n-gram、ディスクで併合）→ fp（格フレーム・共起対）→ build（Witten-Bell 補間）→ export（typed1 一式）→ featdump → train57（listwise 学習）→ tune。`pipeline*.sh` / `chain.sh` が順に回す。`nk.py` は typed1 の Python 版（h56 の特徴 46 種で端末実装と一致確認済み）、`pack.py` は packed1。s（49MB）を採用、l は in の壊しが多く不採用。

## 未決事項
1. （済 12-13 午後、下の追記）設定画面の「未読み込み」表示: アセット直 mmap にしたため、files/sumire_lm が無くても表は効いている。設定の表示が「未読み込み」のままになる点を直す（APK 内蔵／取り込み済みの区別を出す）。
2. （目印は済 12-13 午後。古いコピーの無視・案内は未）古い `files/sumire_lm` コピー: 以前の APK がアセットからコピーした h56 が内部に残ると、読み込み順で h57 内蔵より先に使われる。コピー由来か取り込み由来か分かる目印（例: 版ファイル）を付け、古いコピーは無視または案内する。自動削除はしない方針。
3. （調査済み、下の追記。辞書は未変更）u008（ほらん）: 候補 8 件に「ほら」始まりが無い辞書の方言の穴。h57 で 掘らん になる壊しの原因。辞書に固有名詞は足さない方針（方言の一般語は別判断）。
4. 同音異義語をひらがな優先にする案（利用者案）: 未実装。h57 の同音ミスが多いと判断されたら検討。
5. ScreenContext のひらがな（段2）: 端末で未確認。語の切り出しは形態素解析なしの規則なので、誤って拾う例が出たら `HIRAGANA_STOP_PREFIXES` / `INNER_BREAKS` で絞る。効果は評価上 1 件のみ。

## 確認結果（2026-12-13）
- 単体テスト（ae4740c の上に載せ直した後、`-PsumireLmTable=false`）: SumireLmGate 14・SumireLmSpanMargin 3・RerankTableFormat 4・TableSource 1・DependencyCue 4・TopicCue 5・DiscRerank 6・ContextLexicon 6・ContextLexiconHiragana 3・ContextLexiconConversion 1・ScreenContext 7・ScreenNodeFilter 4・LeanShareEquiv 1・NextWordSingleQuery 1・LearnLatticeBucket 1・UserHistoryIndexedPrediction 1 = 62 件、失敗 0（スキップ 3: 表なしで動かない TableSource・RerankTableFormat の 1 件、NK_LEAN_DUMP 無しの LeanShareEquiv）。
- 載せ直しは衝突なし（IMEService.kt・build.gradle とも自動で統合）。
- release: `:app:minifyFullStandardReleaseWithR8 -PsumireLmTable=false`（release の Kotlin コンパイル＋R8 まで。APK は作らない）成功（14 分、arm64-v8a）。

## 追記（2026-12-13 午後、並べ替え担当・小改善）
| 段 | 内容 | 変換結果 |
|---|---|---|
| 1 | 設定「変換の表」: files/sumire_lm が無くアセットに同梱の表があるとき「同梱の表を使用中」と出す（`SumireLmTableStore.status`: INSTALLED / BUNDLED / NONE、IMEService の読み込み順と同じ優先）。 | 変化なし（表示だけ） |
| 2 | 設定から zip を取り込むと `files/sumire_lm/.imported`（タブ区切り: source＝選んだファイル名、sha256＝zip 全体、bytes＝展開バイト数）を書く。`SumireLmTableStore.importMarker(filesDir)` で読める。目印が無い files/sumire_lm は「以前の APK がアセットからコピーしたもの（または adb で置いたもの）」と見分けられる。自動削除はしない（利用者決定）。読み込み順は不変、ローダーは目印を読まない。 | 変化なし |
| 3-R3 | `TopicCue.promote`: 文脈ベクトルは、漢字↔漢字の差し替え候補が初めて見つかってから作る（`TopicCue.lazyContext`、false で従来どおり）。 | 同一（`TopicCueTest.lazyContextGivesSameResult` で lazy/eager の返り値と点を突き合わせ） |
| 3-R5 | `DiscRerank.apply` / `keepLattice` に表を引数で渡せるようにし、`SumireLmGate` が 1 回の並べ替えで `weights` を 1 回だけ読む（`DiscRerank.singleWeightRead`、false で従来どおり）。メモリ不足で表が手放されても同じ並べ替えの中では同じ表を使う。 | 同一（表が変わらない限り。`DiscRerankTest.tableReadOnceGivesSameResultAndSurvivesRelease`） |

未実施（見立てのみ）:
- R2（SumireLmTyped のブロック設定・表参照の前計算、`"$t.lp"` 文字列キーをやめる、左文脈の分割 1 回化）: 結果は同じになるはずだが、同一性の確認に h57 表つきのダンプ比較（`port-eval2.sh`、全セット）が要る。今回はレート節約で見送り。やるなら `lp/bw/cnt` の `cb.getValue("$t.lp")` を読み込み時に `DoubleArray` の配列へ解決し、`tabs.getValue(t)` も表番号で引く形に。確認はダンプ完全一致。半日弱。
- R4（h56/h57 の 5 つの LM を 1 つずつ外す）: 変換結果が変わるので実施せず。表 5〜14 MB 減の見込みだが、外すたびに特徴の重みの再学習（train57）が要り、大検証 4,000 文と全セットで直し／壊しを見る必要がある。1 日以上。利用者判断。

u008「ほらんとこのラーメンうまかった」（期待: ほらんとこ はひらがな）の調査（辞書は触っていない）:
- mozc 辞書: 「ほらん」に ほらん（ひらがな、6094）・ホラン（6541）・掘らん（7144）がある。放らん は無い（放ら は ほら 7509・ほうら 6012）。「ほらんとこ」の語は無い。
- ラティスの区切りは「ほらんと|この」（ほらん|とこ|の ではない）。表なし（dv0）の候補では 1 位 掘らんとこの（40480）、ひらがな ほらんとこの は 7 位前後（41039、差 559）。h57 は 掘らん を 1 位に採る。
- つまり「辞書に無い」よりも「ひらがなの ほらん が接続コストで負け、とこ の区切りが取れない」が主因。見立て: (a) 一般語「ほらんとこ／ほらとこ（＝ほら、あそこ）」をひらがなで辞書に足す（方言の一般語、利用者判断）、(b) 何もしない（壊しは 1 文）。放らん（放る＝捨てる の方言）を足しても期待のひらがなには寄らないので不要。
- 単体テスト（12-13 午後）: SumireLmTableStore 4・TopicCue 6・DiscRerank 7・SumireLmGate 14 = 31 件、失敗 0。

## 追記（2026-12-13 夕、大検証セットを repo に）
- `tools/eval_hark/sets/big.tsv`（4,000 文、444KB）と出所 `big.SOURCE.md` を入れた。出所はおーぷん2ちゃんねる対話コーパス（Apache-2.0、公開）の held 部分の投稿文のみ。私的データ・規約上の再配布不可の文は無し（訂正ログ・私的セットとの 8 字一致 0）。
- 作り直し: `casual-corpus`（open2ch ほかを clean/dedup → UniDic で分かち書き → `tok/part.*.tsv` に train/held 付け）を用意し、`python3 tools/eval_hark/build_held.py 4000`（中のパス S・evf・tok はサンドボックスのまま、要差し替え）。board 層・held・status ok・漢字あり・読み 5〜32 字・英数字なし・評価セットと 6 字節で重複除去・md5 順。
- 評価: ダンプ `EXTRA_SETS=";big=$WT/tools/eval_hark/sets/big.tsv" bash tools/eval_hark/ev.sh NAME`（または `port-eval2.sh`、big のダンプは約 6 分）→ 比較 `python3 tools/eval_hark/up_cmp.py DUMP/OLD DUMP/NEW big tools/eval_hark/sets/big.tsv`（exact・誤漢字＝lenient 不可・区切り/ありえない＝odd・直し/壊し）。判定関数は `ev3.py`（necookey-overnight-1209/tools、repo 外）。
- 基準値: h57bigs（12-13 朝の h57 表 s 採用時、小表あり）exact 2355・誤漢字 594・区切り 134。hk0（a619c5a の表の比較の基準）の exact 2342・誤漢字 606 は **小表なし**の条件（`ev.sh`/`hira1213/run.sh` は NK_DEPCUE/NK_TOPIC/NK_DISC と KNOBS の dep/disc/topic を渡さない＝DependencyCue/TopicCue/DiscRerank の表が読まれない）で、コードの悪化ではない。現コード a619c5a を小表あり（`tools/eval_hark/ev-big.sh`）で測ると（ダンプ hkk）big の .pool/.rerank/.hybrid が h57bigs とバイト一致＝exact 2355・誤漢字 594・区切り 134。小表なし→ありの差（hk0→hkk）: 直し 18（再開→最下位、歩道→補導、分→糞、高自慢→鷹自慢、容疑者用語→容疑者擁護、方もある→肩もある）／壊し 6（売って→打って、恋→鯉、デザート系統→継投、推し→押し）。ラティス（.pool）は同一で、差は並べ替えの 3 表だけ。**以後 big の基準は小表ありの h57bigs/hkk（2355/594）、評価は `ev-big.sh`**。下の同音ひらがな優先の表は小表なしの hk0 基準で測った値（相対の損得の判断は変わらない見込み、未再測）。

## 追記（2026-12-13 夕、同音異義語はひらがな優先＝未決事項 4、既定オフ）
- `sumirelm/HomophoneHiragana`（`enabled=false`、`margin=0.25`）を `SumireLmGate.rerank` の最後（固有名詞の歯止めの後、debugSink の前）に足した。1 位が漢字を含み、点差 margin 未満の下位に「1 位と漢字↔漢字の差し替えだけが違う候補」（LCS 差分の各区間が両側とも漢字を含む）があれば、1 位の差を覆う語を読みに置き換えた文がプールにあるときだけそれを 1 位にする（文は作らない・ユーザー辞書/学習の 1 位は触らない）。評価は `NK_HOMOPHONE_KANA=<margin>`（SumireNbestDumpTest）。設定画面のスイッチは未追加（コード上の切り替えのみ）。`HomophoneHiraganaTest` 4 件 失敗 0。
- 模擬 `tools/eval_hark/hira_sim.py`（ダンプの .rerank 上で同じ規則）。margin 0.25 の実ダンプ（hk25）と模擬は全セットで不一致 0。
- 基準 hk0（現コード・スイッチ off）との比較（かな化＝正解が漢字の所をかなで出した文）:

| セット | margin | exact | 誤漢字 | かな化 | 区切り | 直し/壊し(exact) |
|---|---|---|---|---|---|---|
| big 4,000 | off | 2342 | 606 | 602 | 134 | – |
| | 0.25 | 2322 | 541 | 696 | 135 | 2/22 |
| | 0.5 | 2308 | 523 | 734 | 131 | 5/39 |
| | 1.0 | 2257 | 475 | 846 | 127 | 10/95 |
| in 179 | 0.25 / 0.5 / 1.0 | 150→150 / 146 / 142 | 10→7 / 7 / 5 | 5→8 / 13 / 20 | 3→2 / 1 / 1 | 1/1・2/6・3/11 |
| reg 109 | 同 | 102→100 / 98 / 94 | 2→2 / 2 / 1 | 1→3 / 5 / 10 | 0 | 0/2・0/4・0/8 |
| dev 138 | 同 | 84→85 / 84 / 81 | 17→17 / 16 / 13 | 24→24 / 26 / 33 | 5→4 / 3 / 3 | 1/0・1/1・1/4 |
| conv 103 | 同 | 47→47 / 45 / 41 | 30→28 / 25 / 20 | 6→9 / 14 / 22 | 7 / 7 / 8 | 1/1・1/3・1/7 |
| 訂正ログ 58 | 同 | 10→10 / 9 / 9 | 33→32 / 32 / 28 | 5→6 / 8 / 12 | 3 | 0/0・0/1・0/1 |
| dia 20 | 同 | 16→15 / 15 / 15 | 0 | 2→3 | 1 | 0/1 |
| 画面ひらがな 46 | 同 | 29→29 | 2→2 / 0 / 0 | 0→0 / 2 / 2 | 0 | 0/0 |

- big の中身（0.25）: 誤漢字→かな（許容に）66 文（洋梨→ようなし＝用無し、感染→かんせん＝観戦、端から→はなから、半身→はんしん＝阪神、聖戦士上→せいせんしじょう＝生鮮市場）、正しい漢字→かな 22 文（女将→おかみ、腹心→ふくしん、昨日→きのう、臭い→におい、肩→かた、円→えん）、他 29（表記ゆれ・どちらも誤り）。in: 遊星くん→ゆうせいくん（直し）、地震→じしん（壊し）。reg: 走ってる→はしってる、昨日→きのう（壊し）。dia: 帰るわ→かえるわ（壊し）。直った誤漢字の多くは人名・固有名詞のかな化。
- 判定（利用者方針「メリットとデメリットのバランス」、事前の基準「誤漢字が減ってもかな化が同程度以上増えるなら既定オフ」）: どの margin でも かな化の増加（+94/+132/+244）が 誤漢字の減少（−65/−83/−131）以上、exact も下がる（−20/−34/−85）→ **既定オフのまま**。オンにするなら 0.25 が唯一の候補（誤漢字 66 文をかなに逃がす代わりに 正しい漢字 22 文がかなになる、in/dev/訂正ログは壊し 0〜1）だが、提案に留める。

## 歯止めの学習版 GuardLearn（2026-12-13 夜、提案 A の小さい版）
- 歯止めが点の 1 位を替えた文で、10 特徴のロジスティックで「点の 1 位に戻すか」を決める（`sumirelm/GuardLearn.kt`、閾値 0.7、既定オン）。
- 学習: `disc-train/pairs/tr12` の 1/3（6,000 文、h57 表・DiscRerank の学習に未使用）を端末と同じ道でダンプ（dump gd12）。カタカナを持ち込む壊しは 4 倍の罰。道具は `tools/eval_hark/guard_learn/`。
- 実測（ev-big.sh、小表あり）:
  - 既定（固有名詞の歯止めの前）gl1: big exact 2355→2368、誤漢字 594→594。in/reg/dia/dev/訂正ログ 変化 0。
  - `GuardLearn.overProperNoun=true`（評価は env `NK_GUARD_OVER_PN=1`、既定オフ）gl2: big exact 2416、誤漢字 565、区切り 134→130。ただし in で 2 文壊す（とりま→鳥羽、ほたえなや→保田エナや）。
- 判断待ち: overProperNoun をオンにするか（big +48 と、ありえない固有名詞 2 文の交換）。固有名詞の歯止めに「語の頻度・文頭」などの条件を足せば両取りできる見込み。
- ev-big.sh の引数の不具合（名前が gradle のタスクに渡っていた）を修正。
