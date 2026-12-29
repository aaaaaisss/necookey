package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

/**
 * Hark案D「送信前の全文チェック」（2026-12-29、既定オフ）。
 *
 * 文を分けて確定した結果（分割変換）と、確定済みの読み全体を一度に変換し直した
 * 結果（全文変換）を比べ、食い違う区間のうち確信度（区間マージン）が閾値以上の
 * ものだけ「ここそうかも」と提示する。勝手に直さない（提示のみ、壊しゼロ前提）。
 * 1タップで置換できるが、それは利用者の明示操作。
 *
 * 根拠は影評価 tools/eval_hark/fulltext_check_shadow.py（big4000、分割文2320、
 * 非lenient食い違い区間・区間マージン閾値）:
 *   th500 : 提示0.517件/文 precision有用0.786 harmful0.025 誤り文recall0.647 高い文recall0.695
 *   th1000: 提示0.510件/文 precision有用0.791 harmful0.022 誤り文recall0.642 高い文recall0.693
 * 実機のマージンはラティス厳密値ではなく候補プールからの近似で、真値より
 * 大きめに出る（プール内の最小コストは真の最小コスト以上）ため、閾値は
 * 安全側の [MIN_MARGIN] = 1000 を採る。th500との差は上のとおり小さい。
 *
 * 読みの取得は表記→読みの逆引きではなく、確定のたびに（読み, 表記）を
 * セッション内メモリに積む [Tracker]。入力欄の末尾と照合して合わなければ
 * 古い塊から捨てるので、追跡できない確定（記号・貼り付け等）が混ざっても
 * 誤った区間を提示しない。文は保存しない（メモリ内だけ、欄を離れたら捨てる）。
 */
object FullTextCheck {
    const val PREF_KEY = "necookey_full_text_check"

    /** これより短い読みは分割変換の対象にならない（影評価は15字以下を分割なしとした）。 */
    const val MIN_READING = 16

    /** これより長い文は対象外（計算量と、古い文を蒸し返さないため）。 */
    const val MAX_READING = 64

    /** 区間マージン（コスト差）の下限。根拠はクラス冒頭のコメント。 */
    const val MIN_MARGIN = 1000.0

    /** 1回に出す提示の上限（提示負担を抑える。影評価でも大半は1件/文）。 */
    const val MAX_SUGGESTIONS = 3

    /** 確定後にこの時間止まったらチェックする（打鍵経路では計算しない）。 */
    const val PAUSE_MS = 800L

    /** 全文変換で引く候補プールの件数（マージン近似の材料。停止時のみ）。 */
    const val POOL_SIZE = 100

    /** 確定した1塊（読みと、そのとき確定した表記）。 */
    data class Chunk(val reading: String, val surface: String)

    /**
     * 提示1件。[start]..[end] は読み全体の位置、[surfaceStart]..[surfaceEnd] は
     * 追跡中の確定表記全体の中の位置（置換に使う）。区間は塊の境界にそろう
     * （共通の切れ目で切るため）ので、置換しても塊の対応は壊れない。
     */
    data class Suggestion(
        val start: Int,
        val end: Int,
        val surfaceStart: Int,
        val surfaceEnd: Int,
        val currentSurface: String,
        val proposedSurface: String,
        val margin: Double,
    )

    /** 全文変換プールの1経路（語分割とラティスコスト。小さいほど良い）。 */
    data class PoolPath(val words: List<ChipWord>, val score: Int)

    private val SENTENCE_END = setOf('。', '！', '？', '!', '?', '\n')

    /**
     * 読みとして受け付けるか。ひらがな・カタカナ・長音・句読点だけ。
     * 英数字や記号が混じる確定は文の追跡を切る（読みに戻せないため）。
     */
    fun acceptsReading(reading: String): Boolean =
        reading.isNotEmpty() && reading.all { c ->
            c in 'ぁ'..'ん' || c in 'ァ'..'ヶ' || c == 'ー' || c == '・' ||
                c in '0'..'9' || c in '０'..'９' ||
                c in "、。！？!?…"
        }

    /**
     * 確定済みの塊の追跡（セッション内メモリのみ）。
     * 文末記号で終わった文はチェックが済むまで残し、次の確定で捨てる。
     */
    class Tracker {
        private val chunks = ArrayList<Chunk>()

        /** 直前の塊で文が終わった（次の確定で新しい文として積み直す）。 */
        private var sentenceEnded = false

        val isEmpty: Boolean get() = chunks.isEmpty()
        val chunkCount: Int get() = chunks.size
        val reading: String get() = chunks.joinToString("") { it.reading }
        val surface: String get() = chunks.joinToString("") { it.surface }
        fun snapshot(): List<Chunk> = chunks.toList()

        fun clear() {
            chunks.clear()
            sentenceEnded = false
        }

        /**
         * 確定1塊を積む。読みに戻せない塊・長すぎる塊は追跡を切る。
         * 文末記号で終わった文は、チェックが済むまで残し、次の確定で捨てる。
         */
        fun noteCommit(reading: String, surface: String) {
            if (sentenceEnded) clear()
            if (reading.isEmpty() || surface.isEmpty() || !acceptsReading(reading)) {
                chunks.clear()
                return
            }
            chunks += Chunk(reading, surface)
            // 長すぎる文は古い塊から落とす（末尾の部分文としてチェックは続く）。
            while (chunks.size > 1 && this.reading.length > MAX_READING) chunks.removeAt(0)
            if (this.reading.length > MAX_READING) chunks.clear()
            sentenceEnded = surface.last() in SENTENCE_END || reading.last() in SENTENCE_END
        }

        /**
         * 入力欄のカーソル直前の文字列と照合し、末尾が合うまで古い塊を捨てる。
         * 追跡できない確定が間に挟まっても、合う末尾だけ残る。全部合わなければ空。
         */
        fun reconcile(editorBeforeCursor: String) {
            while (chunks.isNotEmpty() && !editorBeforeCursor.endsWith(surface)) {
                chunks.removeAt(0)
            }
        }

        /** 提示を受け入れた後の塊の更新（区間は塊の境界にそろう前提）。 */
        fun applySuggestion(s: Suggestion) {
            var pos = 0
            val next = ArrayList<Chunk>()
            var replaced = false
            for (chunk in chunks) {
                val end = pos + chunk.reading.length
                when {
                    end <= s.start || pos >= s.end -> next += chunk
                    !replaced -> {
                        next += Chunk(
                            reading.substring(s.start, s.end),
                            s.proposedSurface,
                        )
                        replaced = true
                    }
                }
                pos = end
            }
            if (!replaced) return
            chunks.clear()
            chunks += next
        }
    }

    /**
     * 食い違い区間の抽出。現在の表記は塊の並び、全文変換は [pool] の1位経路。
     * - 区間 = 塊境界と1位経路の語境界の共通の切れ目で区切った範囲。
     * - 表記の揺れだけの違い（[isLenientVariant]、影評価のlenient相当）は出さない。
     * - [protectedRanges]（学習・ユーザー辞書で決まった塊の読み範囲）と重なる区間は出さない。
     * - 区間マージン = その区間が現在の表記になるプール候補の最小コスト − 1位コスト。
     *   プールに現在の表記を持つ候補が無ければマージン不明として出さない（安全側）。
     * - マージン [minMargin] 未満は出さない。マージンの大きい順に最大 [MAX_SUGGESTIONS] 件。
     */
    fun compute(
        chunks: List<Chunk>,
        pool: List<PoolPath>,
        protectedRanges: Set<Pair<Int, Int>> = emptySet(),
        minMargin: Double = MIN_MARGIN,
    ): List<Suggestion> {
        if (chunks.size < 2 || pool.isEmpty()) return emptyList()
        val readingLength = chunks.sumOf { it.reading.length }
        if (readingLength !in MIN_READING..MAX_READING) return emptyList()
        val top = pool.first()
        if (!covers(top.words, readingLength)) return emptyList()

        // 現在の塊を読み位置つきの語として並べる。
        val current = ArrayList<ChipWord>()
        var rp = 0
        for (chunk in chunks) {
            current += ChipWord(rp, rp + chunk.reading.length, chunk.surface)
            rp += chunk.reading.length
        }
        // 表記位置（置換用）も塊ごとに持つ。
        val surfaceStarts = IntArray(chunks.size)
        var sp = 0
        for ((i, chunk) in chunks.withIndex()) {
            surfaceStarts[i] = sp
            sp += chunk.surface.length
        }

        val currentCuts = current.mapTo(HashSet()) { it.end }
        val common = listOf(0) + top.words.map { it.end }.filter { it in currentCuts }
        val out = ArrayList<Suggestion>()
        for ((a, b) in common.zipWithNext()) {
            val mineIdx = current.indices.filter { current[it].start >= a && current[it].end <= b }
            val mine = mineIdx.map { current[it] }
            val theirs = top.words.filter { it.start >= a && it.end <= b }
            if (mine.isEmpty() || theirs.isEmpty()) continue
            if (mine.first().start != a || mine.last().end != b) continue
            if (theirs.first().start != a || theirs.last().end != b) continue
            val currentSurface = mine.joinToString("") { it.output }
            val proposedSurface = theirs.joinToString("") { it.output }
            if (currentSurface == proposedSurface || proposedSurface.isEmpty()) continue
            if (isLenientVariant(currentSurface, proposedSurface)) continue
            if (protectedRanges.any { (s, e) -> s < b && a < e }) continue
            val margin = spanMargin(pool, a, b, currentSurface, top.score) ?: continue
            if (margin < minMargin) continue
            out += Suggestion(
                start = a,
                end = b,
                surfaceStart = surfaceStarts[mineIdx.first()],
                surfaceEnd = surfaceStarts[mineIdx.last()] + chunks[mineIdx.last()].surface.length,
                currentSurface = currentSurface,
                proposedSurface = proposedSurface,
                margin = margin,
            )
        }
        return out.sortedByDescending { it.margin }.take(MAX_SUGGESTIONS)
    }

    /**
     * 区間 [a, b) が [currentSurface] になるプール候補の最小コスト − [topScore]。
     * 区間の端に語境界が合わない候補は数えない。該当候補が無ければ null。
     */
    internal fun spanMargin(
        pool: List<PoolPath>,
        a: Int,
        b: Int,
        currentSurface: String,
        topScore: Int,
    ): Double? {
        var best: Int? = null
        for (path in pool) {
            val inside = path.words.filter { it.start >= a && it.end <= b }
            if (inside.isEmpty() || inside.first().start != a || inside.last().end != b) continue
            if (inside.zipWithNext().any { (x, y) -> x.end != y.start }) continue
            if (inside.joinToString("") { it.output } != currentSurface) continue
            if (best == null || path.score < best) best = path.score
        }
        return best?.let { (it - topScore).toDouble() }
    }

    /**
     * 影評価の lenient_eq 相当（tools/eval_border/ev2.py）+ [AiMarks.isVariant]。
     * 差分chunkごとに、ひらがな化で一致するか、どちらかが全部かななら揺れ。
     * 例: わかる/分かる は揺れ、機会/機械 は揺れでない。
     */
    internal fun isLenientVariant(a0: String, b0: String): Boolean {
        if (AiMarks.isVariant(a0, b0)) return true
        val a = a0.filterNot { it.isWhitespace() }
        val b = b0.filterNot { it.isWhitespace() }
        if (a == b) return true
        // LCS の DP で差分chunkを取り出す（表記は短いので素朴でよい）。
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in a.length - 1 downTo 0) {
            for (j in b.length - 1 downTo 0) {
                dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1
                else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        var i = 0
        var j = 0
        while (i < a.length || j < b.length) {
            if (i < a.length && j < b.length && a[i] == b[j]) {
                i++; j++
                continue
            }
            val aStart = i
            val bStart = j
            while (i < a.length || j < b.length) {
                if (i < a.length && j < b.length && a[i] == b[j]) break
                when {
                    j >= b.length -> i++
                    i >= a.length -> j++
                    dp[i + 1][j] >= dp[i][j + 1] -> i++
                    else -> j++
                }
            }
            val x = a.substring(aStart, i)
            val y = b.substring(bStart, j)
            if (hira(x) == hira(y)) continue
            if ((x.isNotEmpty() && x.all(::isKana)) || (y.isNotEmpty() && y.all(::isKana))) continue
            return false
        }
        return true
    }

    private fun isKana(c: Char): Boolean =
        c in 'ぁ'..'ゖ' || c in 'ァ'..'ヺ' || c == 'ー' || c == '・'

    private fun hira(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in 'ァ'..'ヶ') (c - 0x60) else c)
    }

    private fun covers(words: List<ChipWord>, length: Int): Boolean =
        words.isNotEmpty() && words.first().start == 0 && words.last().end == length &&
            words.zipWithNext().all { (x, y) -> x.end == y.start } && words.all { it.start < it.end }
}
