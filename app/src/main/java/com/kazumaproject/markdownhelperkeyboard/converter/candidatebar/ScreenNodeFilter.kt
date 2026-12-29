package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * 画面のノードから本文らしいものだけを選ぶ（2026-12-13）。ユーザー補助の読み取り（ScreenContextAccessibilityService）は
 * 木の順に全ノードの文字列を集めていたので、画面の下にあるボタン（コピー・共有・送信・ファイルを添付 …）や短い UI の
 * ラベルが文字数の上限と変換ミスの記録（scr= 列、末尾 100 字）の大半を占め、本文の手がかりが押し出されていた。
 *
 * 種類（[kindOf]）:
 *  - [Kind.UI] 捨てる: 定番の UI 語（[isUiWord]）・ボタン類の部品・クリックできる短いラベルのうち説明文（アイコン）か
 *    漢字を含まないもの・日本語の字を含まないもの（時刻・数・英字の ID）。
 *  - [Kind.BODY] 本文: 見出し・長め（[BODY_MIN_CHARS] 字以上）・句読点を含む・ひらがなを含む [BODY_MIN_KANA_CHARS] 字以上。
 *  - [Kind.LABEL] それ以外の短いもの（人名・題名など。クリックできる短いラベルでも漢字を含めば残す: 会話の相手の名前）。
 *
 * [select] は UI を除き、同じ文字列の繰り返しを 1 つにしてから、文字数の上限 [maxChars] に収める（本文を優先し、
 * 収まらないときは新しい＝下にあるものを残す）。順番は画面の順のまま。
 */
object ScreenNodeFilter {
    enum class Kind { BODY, LABEL, UI }

    /**
     * ノード 1 つ分（[text] は text か contentDescription）。
     * 位置は画面座標。[containerLeft] 等は最も近いクリック可能な祖先（吹き出し本体）の位置で、
     * 文字ノード自体が全幅でも吹き出しの寄りが分かる場合に使う（2026-12-28）。
     * [viewId] は resource-id（相手/自分の手がかりになるアプリがある。本文は含まない）。
     */
    class Node(
        val text: String,
        val clickable: Boolean = false,
        val heading: Boolean = false,
        val className: String = "",
        val fromDescription: Boolean = false,
        val editable: Boolean = false,
        val focused: Boolean = false,
        val left: Int = -1,
        val top: Int = -1,
        val right: Int = -1,
        val bottom: Int = -1,
        val viewId: String = "",
        val depth: Int = -1,
        val longClickable: Boolean = false,
        val containerLeft: Int = -1,
        val containerTop: Int = -1,
        val containerRight: Int = -1,
        val containerBottom: Int = -1,
        val containerViewId: String = "",
    )

    const val BODY_MIN_CHARS = 12
    const val BODY_MIN_KANA_CHARS = 6
    /** クリックできる・ボタンの部品でこれ以下の長さは「短いラベル」。 */
    const val SHORT_LABEL_CHARS = 12
    /** クリックできる短いラベルでも、ひらがながこの字数以上なら残す（チャットの吹き出し）。 */
    const val CLICKABLE_HIRAGANA_MIN = 4

    @Volatile
    @JvmStatic
    var keepClickableHiragana: Boolean = true

    private val UI_WORDS = setOf(
        "コピー", "共有", "送信", "検索", "ホーム", "戻る", "閉じる", "メニュー", "設定", "その他", "もっと見る", "さらに表示",
        "返信", "いいね", "削除", "編集", "保存", "通知", "再生成", "低評価", "高評価", "読み上げ", "自動読み上げ", "添付",
        "スタンプ", "絵文字", "音声通話", "ビデオ通話", "通話", "チャット", "新規チャット", "トーク", "プロフィール", "既読",
        "未読", "翻訳", "転送", "引用", "報告", "通報", "ブロック", "フォロー", "フォロー中", "フォローする", "キャンセル",
        "完了", "次へ", "前へ", "更新", "再読み込み", "ダウンロード", "アップロード", "ログイン", "ログアウト", "詳細", "開く",
        "表示", "非表示", "オプション", "カメラ", "写真", "ギャラリー", "マイク", "音声入力", "思考", "リアクション",
        "最後までスクロール", "ウェブページ", "リツイート", "リポスト", "ブックマーク", "お気に入り", "固定", "ミュート",
        "サインイン", "サインアウト", "ヘルプ", "フィードバック", "OK", "はい", "いいえ", "許可", "拒否", "同意", "スキップ",
        "戻す", "元に戻す", "やり直す", "全て選択", "すべて選択", "貼り付け", "切り取り", "選択", "共有する", "送る", "追加",
        "新規作成", "作成", "投稿", "投稿する", "ポスト", "再生", "一時停止", "停止", "音量", "全画面", "字幕", "保存済み",
        "バッジ", "たった今", "今", "昨日", "プロジェクト", "絵文字キーボードを切り替える",
        "フィード", "アイデア", "目標", "ネットワーク", "オプション", "その他のオプション", "音声通話を開始", "ビデオ通話を開始",
    )

    /** UI の文に多い終わり方（「ファイルを添付」「サイドバーを開く」「プロジェクト一覧を開く」）。 */
    private val UI_SUFFIXES = listOf(
        "を開く", "を閉じる", "を追加", "を送信", "を添付", "を表示", "を非表示", "を検索", "を編集", "を削除", "を共有",
        "をコピー", "を保存", "を選択", "を再生", "を停止", "に移動", "へ移動", "ボタン", "メニュー", "タブ", "を切り替え", "を切り替える", "を開始",
        "ファイルを添付", "添付ファイルを追加",
    )

    /** 名前に付く UI の説明（「中野のプロフィール」）。前の部分（名前）だけをラベルとして残す。 */
    private val NAME_SUFFIXES = listOf("さんのプロフィール画像", "のプロフィール画像", "のプロフィール", "のアイコン", "のアバター")

    private val BUTTON_CLASSES = listOf("Button", "CheckBox", "Switch", "RadioButton", "Chip", "Tab", "SeekBar", "ProgressBar")

    /** 時刻・経過の表示（「49分」「3時間前」「22:15」）。 */
    private val TIME_LABEL = Regex("^(\\d{1,2}:\\d{2}|\\d+\\s*(秒|分|時間|日|週間|か月|ヶ月|年)(前)?)$")

    fun isUiWord(t: String): Boolean {
        // 方向の分離記号（U+2066〜2069。通知バッジの「⁨」など）は取り除いて見る。中身が無ければ UI。
        val s = t.filterNot { it in '\u2066'..'\u2069' || it == '\u200E' || it == '\u200F' }.trim()
        if (s.isEmpty()) return true
        if (s in UI_WORDS) return true
        if (TIME_LABEL.matches(s)) return true
        // 「送信する」「コピーしました」などの UI 語 + 短い送り
        if (s.length <= 8 && UI_WORDS.any { s.length > it.length && s.startsWith(it) && s.substring(it.length) in UI_TAILS }) return true
        return s.length <= 16 && UI_SUFFIXES.any { s.endsWith(it) }
    }

    private val UI_TAILS = setOf("する", "します", "しました", "済み", "中", "ボタン")

    private fun isJapaneseLetter(c: Char) =
        c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA' || c in '\u4E00'..'\u9FFF' || c == '々'

    private fun hasKanji(s: String) = s.any { it in '\u4E00'..'\u9FFF' || it == '々' }
    private val KATAKANA_WORD = Regex("[\u30A1-\u30FA][\u30A1-\u30FAー]{2,}")
    private fun hasKatakanaWord(s: String) = KATAKANA_WORD.containsMatchIn(s)
    private fun hasHiragana(s: String) = s.any { it in '\u3041'..'\u3096' }
    private fun hasSentencePunct(s: String) = s.any { it in "。、！？!?「」" }

    /** 名前の説明（[NAME_SUFFIXES]）なら名前の部分、違えば null。 */
    fun nameOfDescription(t: String): String? {
        val s = t.trim()
        for (suf in NAME_SUFFIXES) if (s.length > suf.length && s.endsWith(suf)) return s.dropLast(suf.length).trim().takeIf { it.isNotEmpty() }
        return null
    }

    fun kindOf(n: Node): Kind {
        val t = n.text.trim()
        if (t.isEmpty() || t.none(::isJapaneseLetter)) return Kind.UI
        if (isUiWord(t)) return Kind.UI
        val len = t.length
        val buttonLike = BUTTON_CLASSES.any { n.className.endsWith(it) }
        if ((n.clickable || buttonLike) && len <= SHORT_LABEL_CHARS && !hasSentencePunct(t)) {
            // アイコンの説明・ボタンの部品・漢字もカタカナ 3 字の並びも無い短いラベルは UI。漢字を含む短いラベル（相手の名前など）・
            // カタカナの語（カタカナの名前・題名。定番の UI 語は上で除いた）は残す
            // チャットの吹き出しはクリックできる短いひらがなの文が多い（どこがきもい・わかった）。ひらがな [CLICKABLE_HIRAGANA_MIN] 字以上は
            // 残す（2026-12-13 ユーザーログ: チャットで画面の文が記録に無い。[keepClickableHiragana] = false で従来どおり UI）
            val hiraText = keepClickableHiragana && t.count { it in '\u3041'..'\u3096' } >= CLICKABLE_HIRAGANA_MIN
            // 説明文由来でも、文らしいもの（ひらがな多め）は吹き出し本文の可能性があるので落とさない
            // （2026-12-28: Flutter/RN 系チャットは本文が contentDescription に出る）。
            if (buttonLike || (!hasKanji(t) && !hasKatakanaWord(t) && !hiraText)) return Kind.UI
            if (n.fromDescription && !hiraText && !hasSentencePunct(t)) return Kind.UI
            return Kind.LABEL
        }
        if (n.heading) return Kind.BODY
        if (len >= BODY_MIN_CHARS || hasSentencePunct(t) || (len >= BODY_MIN_KANA_CHARS && hasHiragana(t))) return Kind.BODY
        return Kind.LABEL
    }

    /** 本文らしいノードの文字列（画面の順）。UI は除き、繰り返しは 1 つ、合計 [maxChars] 字まで（本文・新しいものを優先）。 */
    fun select(nodes: List<Node>, maxChars: Int): List<String> {
        val texts = ArrayList<String>()
        val kinds = ArrayList<Kind>()
        val seen = HashSet<String>()
        for (n in nodes) {
            val name = nameOfDescription(n.text)
            val (t, k) = if (name != null) name to Kind.LABEL else n.text.trim() to kindOf(n)
            if (k == Kind.UI || !seen.add(t)) continue
            texts.add(t)
            kinds.add(k)
        }
        if (texts.sumOf { it.length } <= maxChars) return texts
        val keep = BooleanArray(texts.size)
        var budget = maxChars
        for (want in listOf(Kind.BODY, Kind.LABEL)) {
            for (i in texts.indices.reversed()) {
                if (kinds[i] != want || keep[i]) continue
                if (texts[i].length > budget) continue
                keep[i] = true
                budget -= texts[i].length
            }
        }
        return texts.filterIndexed { i, _ -> keep[i] }
    }

    /**
     * 変換ミスの記録の scr= 列（ノードの文字列を空白でつないだもの）をノードに戻す近似（評価用）。クリックの可否などは分からないので
     * 文字列の手がかり（UI 語・長さ・字の種類）だけで分ける。
     */
    fun nodesOfJoined(s: String): List<Node> = s.split(' ').filter { it.isNotBlank() }.map { Node(it) }
}
