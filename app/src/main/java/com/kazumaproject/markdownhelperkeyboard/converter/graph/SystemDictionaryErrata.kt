package com.kazumaproject.markdownhelperkeyboard.converter.graph

/**
 * システム辞書（app/dictionary-src/system の LOUDS 表記トライ）の表記誤りを読み込み時に直す。
 * 表記トライは LOUDS（ノード番号 = 幅優先順）で、1 語の表記だけを書き換えると先頭字を共有する他の語のノード番号がずれ、
 * トークン配列の参照をすべて作り直すことになるため、辞書は再生成せずここで置き換える（APK 増分はこのクラスだけ）。
 * 辞書を作り直すときは元データ側を直してここから消す。
 */
internal object SystemDictionaryErrata {
    @Volatile
    @JvmStatic
    var enabled: Boolean = true

    /** 誤った表記 → 正しい表記。 */
    private val FIXES: Map<String, String> = mapOf(
        // すもももももももものうち: 李（すもも）を 季 と誤記
        "季も桃も桃のうち" to "李も桃も桃のうち",
    )
    private val FIRST_CHARS: Set<Char> = FIXES.keys.mapTo(HashSet()) { it[0] }
    private val LENGTHS: Set<Int> = FIXES.keys.mapTo(HashSet()) { it.length }

    /**
     * 読みと表記が合っていない誤った語（読み → 表記）。ラティスに入れない（[isDropped]）。
     * - そうし → 冊子: 冊子の読みは さっし（ユーザー依頼で削除）。
     * - ついた → 一: 一（ついたち）の読みが欠けた語。文末の「着いた・付いた」を「一」にしていた（2026-11-05 端末「もうついた？ → もう一？」）。
     */
    private val DROPS: Map<String, Set<String>> = mapOf(
        "ついた" to setOf("一"),
        // そうし → 冊子: 冊子 は さっし。そうし は誤った読み（2026-12-06 ユーザー依頼で削除）
        "そうし" to setOf("冊子"),
    )

    /**
     * 固有名詞（人名・地域）の読みで、同じ表記が一般語として別の読みを持つもの（毛＝まお、未来＝みくる 等）。
     * 一般の変換では上に出さない（[oddPenalty] を足す）。画面に出た名前は画面文脈の加点で上がる。
     * 表は assets の odd_reading.tsv（読み\t表記、辞書から機械的に作成）。
     */
    @Volatile
    @JvmStatic
    var oddPenalty: Int = 0
    /** 変な読みの名前の代わりに置くかな書きの追加コスト（0 で置かない）。 */
    @Volatile
    @JvmStatic
    var oddKana: Int = 0
    @Volatile
    private var oddPairs: Set<String> = emptySet()
    /** 一般語の変な読み（同じ品詞にもっと安い別の読みがあり、普通の解析でもその読みにならない。打ち＝ぶち 等）の追加コスト。 */
    @Volatile
    @JvmStatic
    var oddPenaltyB: Int = 0
    @Volatile
    private var oddPairsB: Set<String> = emptySet()
    private fun readSet(input: java.io.InputStream): Set<String> {
        val set = HashSet<String>()
        input.bufferedReader(Charsets.UTF_8).forEachLine { line -> if (line.isNotEmpty()) set.add(line) }
        return set
    }
    fun loadOdd(input: java.io.InputStream) { oddPairs = readSet(input) }
    fun loadOddB(input: java.io.InputStream) { oddPairsB = readSet(input) }
    fun oddCost(yomi: String, tango: String): Int {
        if (tango.length > 6 || (oddPenalty == 0 && oddPenaltyB == 0)) return 0
        val key = yomi + "\t" + tango
        if (oddPenalty != 0 && oddPairs.contains(key)) return oddPenalty
        if (oddPenaltyB != 0 && oddPairsB.contains(key)) return oddPenaltyB
        return 0
    }

    /**
     * 項目単位で外す語（読み\t表記\t左ID\tコスト）。Sumire の追加語のうち、一般語を人名（1922）・コスト 4000 で登録したもの
     * （同じ読み・表記の別品詞の項目が残るものだけ）、読み違い（さいこん→再建、きそう→寄贈）、異体字が正規の語より安いもの
     * （扣除<控除、儲蓄<貯蓄、党与<投与）。Mozc 原本の項目は品詞かコストが違うので残る。表は assets の reading_fix/entry_drop.tsv
     * （2026-12-09 監査 §4）。
     */
    @Volatile
    private var entryDrops: Set<String> = emptySet()
    fun loadEntryDrops(input: java.io.InputStream) {
        val set = HashSet<String>()
        input.bufferedReader(Charsets.UTF_8).forEachLine { line -> if (line.isNotEmpty() && !line.startsWith("#")) set.add(line.trimEnd()) }
        entryDrops = set
    }
    fun clearEntryDrops() { entryDrops = emptySet() }

    /** 読み込んだ表と罰点の状態（グラフのキャッシュの鍵用、h1213 N3）。表を読み直す・罰点を変えると変わる。 */
    fun stateStamp(): Int {
        var h = if (enabled) 1 else 0
        h = 31 * h + System.identityHashCode(oddPairs)
        h = 31 * h + System.identityHashCode(oddPairsB)
        h = 31 * h + System.identityHashCode(entryDrops)
        h = 31 * h + oddPenalty
        h = 31 * h + oddKana
        h = 31 * h + oddPenaltyB
        return h
    }

    /** 読み [yomi]・表記 [tango]・左 ID [leftId]・辞書コスト [wordCost] の項目を外すか。 */
    fun isDroppedEntry(yomi: String, tango: String, leftId: Short, wordCost: Int): Boolean {
        val d = entryDrops
        if (!enabled || d.isEmpty()) return false
        return d.contains("$yomi\t$tango\t$leftId\t$wordCost")
    }

    /** 読み [yomi] の表記 [tango] が誤った語として外すものか。 */
    fun isDropped(yomi: String, tango: String): Boolean = enabled && DROPS[yomi]?.contains(tango) == true

    fun fix(tango: String): String {
        if (!enabled || tango.isEmpty() || tango[0] !in FIRST_CHARS || tango.length !in LENGTHS) return tango
        return FIXES[tango] ?: tango
    }
}
