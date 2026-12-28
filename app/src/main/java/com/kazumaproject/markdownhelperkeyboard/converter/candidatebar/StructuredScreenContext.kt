package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon

/**
 * 画面文脈の構造化（最終案 §4.1、2026-12-27）。
 *
 * 画面文字列を丸ごと使うのをやめ、アクセシビリティ木のノード単位で
 * 役割・相手/自分・位置・新しさを持たせる。UI文言は [ScreenNodeFilter] で落とし、
 * 本文・見出し・ラベルだけを残す。保存はせず、メモリ内のみ（期限は呼び出し側）。
 */
enum class ScreenRole { EDITOR, MESSAGE, HEADING, LABEL, UI, UNKNOWN }
enum class ScreenSide { PARTNER, SELF, UNKNOWN }
enum class ExpressionSource { EDITOR, PARTNER, SELF, COMMIT, SCREEN_UNKNOWN }

data class ScreenNodeSnapshot(
    val text: String,
    val role: ScreenRole,
    val side: ScreenSide,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val capturedAt: Long,
    val order: Int,
) {
    val centerX: Int get() = if (left >= 0 && right > left) (left + right) / 2 else -1
    val width: Int get() = if (right > left) right - left else -1
}

object StructuredScreenContext {
    const val MAX_CHARS = 6000

    /**
     * ノード列を構造化する。[screenWidth] が分かる場合は、メッセージらしいノードの
     * 中心位置から相手（左寄り）/自分（右寄り）を推定する。中央・全幅・位置不明は UNKNOWN。
     * 入力欄（editable）は本文を文脈に混ぜず EDITOR として分ける（呼び出し側で本文を渡さない運用も可）。
     */
    fun fromNodes(
        nodes: List<ScreenNodeFilter.Node>,
        screenWidth: Int = -1,
        now: Long = System.currentTimeMillis(),
        maxChars: Int = MAX_CHARS,
    ): List<ScreenNodeSnapshot> {
        val out = ArrayList<ScreenNodeSnapshot>()
        val seen = HashSet<String>()
        var chars = 0
        for ((index, n) in nodes.withIndex()) {
            val name = ScreenNodeFilter.nameOfDescription(n.text)
            val text = (name ?: n.text).trim()
            if (text.isEmpty()) continue
            val kind = if (name != null) ScreenNodeFilter.Kind.LABEL else ScreenNodeFilter.kindOf(n)
            if (kind == ScreenNodeFilter.Kind.UI && !n.editable) continue
            val role = when {
                n.editable -> ScreenRole.EDITOR
                n.heading || kind == ScreenNodeFilter.Kind.BODY && n.className.contains("TextView") && text.length <= 40 && n.top in 0..200 -> ScreenRole.HEADING
                kind == ScreenNodeFilter.Kind.BODY -> ScreenRole.MESSAGE
                kind == ScreenNodeFilter.Kind.LABEL -> ScreenRole.LABEL
                else -> ScreenRole.UNKNOWN
            }
            // 同じ文言の繰り返し（UIの残り・重複ノード）は1つにする。入力欄は除く。
            if (role != ScreenRole.EDITOR && !seen.add(text)) continue
            if (chars + text.length > maxChars && role != ScreenRole.EDITOR) continue
            chars += text.length
            out += ScreenNodeSnapshot(
                text = text,
                role = role,
                side = inferSide(n, role, screenWidth),
                clickable = n.clickable,
                editable = n.editable,
                focused = n.focused,
                left = n.left, top = n.top, right = n.right, bottom = n.bottom,
                capturedAt = now,
                order = index,
            )
        }
        return out
    }

    fun inferSide(n: ScreenNodeFilter.Node, role: ScreenRole, screenWidth: Int): ScreenSide {
        if (role != ScreenRole.MESSAGE && role != ScreenRole.LABEL) return ScreenSide.UNKNOWN
        if (screenWidth <= 0 || n.left < 0 || n.right <= n.left) return ScreenSide.UNKNOWN
        val width = n.right - n.left
        if (width >= screenWidth * 0.92) return ScreenSide.UNKNOWN // 全幅の本文は左右で決められない
        val center = (n.left + n.right) / 2.0 / screenWidth
        return when {
            center < 0.42 -> ScreenSide.PARTNER
            center > 0.58 -> ScreenSide.SELF
            else -> ScreenSide.UNKNOWN
        }
    }

    /**
     * 画面品質（敵対的画面の切り分け、2026-12-27）。
     * 相手/自分が推定できた割合、UIノイズ率、文らしい本文の割合を出す。
     * 判別器・表現バンクの重み付けと、実画面での監視に使う。保存はしない。
     */
    data class ScreenQuality(
        val partnerNodes: Int,
        val selfNodes: Int,
        val unknownSideNodes: Int,
        val labelNodes: Int,
        /** 入力ノードのうちUI文言として落とした割合（0..1）。 */
        val uiNoiseRatio: Double,
        /** 本文ノードのうち文らしい（かな比率が高い）割合（0..1）。 */
        val sentenceLikeRatio: Double,
    ) {
        /** 相手の発話が取れているか（表記同調・文脈委任の前提）。 */
        val hasPartner: Boolean get() = partnerNodes > 0
    }

    fun quality(
        snapshots: List<ScreenNodeSnapshot>,
        droppedUiNodes: Int = 0,
    ): ScreenQuality {
        val messages = snapshots.filter { it.role == ScreenRole.MESSAGE }
        val sentenceLike = messages.count { snap ->
            val kana = snap.text.count { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' }
            snap.text.isNotEmpty() && kana.toDouble() / snap.text.length >= 0.3
        }
        val total = snapshots.size + droppedUiNodes
        return ScreenQuality(
            partnerNodes = snapshots.count { it.side == ScreenSide.PARTNER },
            selfNodes = snapshots.count { it.side == ScreenSide.SELF },
            unknownSideNodes = snapshots.count { it.side == ScreenSide.UNKNOWN },
            labelNodes = snapshots.count { it.role == ScreenRole.LABEL },
            uiNoiseRatio = if (total > 0) droppedUiNodes.toDouble() / total else 0.0,
            sentenceLikeRatio = if (messages.isNotEmpty()) {
                sentenceLike.toDouble() / messages.size
            } else {
                0.0
            },
        )
    }

    fun sourceOf(s: ScreenNodeSnapshot): ExpressionSource = when {
        s.role == ScreenRole.EDITOR -> ExpressionSource.EDITOR
        s.side == ScreenSide.PARTNER -> ExpressionSource.PARTNER
        s.side == ScreenSide.SELF -> ExpressionSource.SELF
        else -> ExpressionSource.SCREEN_UNKNOWN
    }
}

/**
 * 表現バンク（最終案 §4.2）。画面・相手・確定の表現そのものを、出典・時刻・距離つきで持つ。
 * 候補化はまだせず、素性（一致の段階化・キャップ付き）としてだけ使う影評価用。
 * 漢字直後のひらがな並び（学校いった の いった）も表現として拾い、1字漢字も対象にする。
 */
class ExpressionBank(
    val capturedAt: Long,
    private val entries: Map<String, Entry>,
) {
    data class Entry(
        val surface: String,
        val source: ExpressionSource,
        val side: ScreenSide,
        val capturedAt: Long,
        val order: Int,
        val baseWeight: Double,
    )

    val size: Int get() = entries.size
    fun surfaces(): Set<String> = entries.keys

    /** 相手（または入力欄）由来の表現だけ。表記同調の材料は相手側に限る。 */
    fun partnerSurfaces(now: Long): Set<String> =
        if (now - capturedAt > TTL_MS) {
            emptySet()
        } else {
            entries.values
                .filter { it.source == ExpressionSource.PARTNER || it.source == ExpressionSource.EDITOR }
                .mapTo(HashSet()) { it.surface }
        }
    fun entry(surface: String): Entry? = entries[surface]

    /** 表現 [surface] の一致素性（0..1、期限で減衰）。完全一致のみ。 */
    fun feature(surface: String, now: Long): Double {
        val e = entries[surface] ?: return 0.0
        val age = (now - e.capturedAt).coerceAtLeast(0)
        if (age > TTL_MS) return 0.0
        val decay = 1.0 - age.toDouble() / TTL_MS * 0.5
        return (e.baseWeight * decay).coerceIn(0.0, 1.0)
    }

    /**
     * 候補の語列への加点素性。隣接トークンの連結（最大3つ）でも一致を見る
     * （学校/いっ/た に対して表現 いった が当たる。トークン分割に左右されないため）。
     * 重なる一致は二重に数えず、合計にキャップを付ける（二重計上防止）。
     */
    fun candidateFeature(tokens: List<String>, now: Long, cap: Double = CAP): Double {
        data class Hit(val start: Int, val end: Int, val value: Double)
        val hits = ArrayList<Hit>()
        for (i in tokens.indices) {
            val sb = StringBuilder()
            for (j in i until minOf(tokens.size, i + 3)) {
                sb.append(tokens[j])
                val v = feature(sb.toString(), now)
                if (v > 0.0) hits += Hit(i, j + 1, v)
            }
        }
        val used = BooleanArray(tokens.size)
        var sum = 0.0
        // 同じ値なら短い区間を先に取る（学校いった 全体で飽和させず、学校＋いった と数える）
        for (h in hits.sortedWith(compareByDescending<Hit> { it.value }.thenBy { it.end - it.start })) {
            if ((h.start until h.end).any { used[it] }) continue
            for (k in h.start until h.end) used[k] = true
            sum += h.value
            if (sum >= cap) return cap
        }
        return sum.coerceAtMost(cap)
    }

    companion object {
        const val TTL_MS = 3 * 60 * 1000L
        const val CAP = 1.0
        const val MAX_ENTRIES = 8000
        private const val MAX_SURFACE = 12

        fun fromSnapshots(snapshots: List<ScreenNodeSnapshot>, now: Long): ExpressionBank {
            val map = LinkedHashMap<String, Entry>()
            for (s in snapshots) {
                if (s.role == ScreenRole.UI) continue
                val source = StructuredScreenContext.sourceOf(s)
                addText(map, s.text, source, s.side, s.capturedAt, s.order)
            }
            return ExpressionBank(now, map)
        }

        fun fromTexts(
            texts: List<String>,
            source: ExpressionSource = ExpressionSource.SCREEN_UNKNOWN,
            now: Long = System.currentTimeMillis(),
        ): ExpressionBank {
            val map = LinkedHashMap<String, Entry>()
            texts.forEachIndexed { i, t -> addText(map, t, source, ScreenSide.UNKNOWN, now, i) }
            return ExpressionBank(now, map)
        }

        private fun baseWeight(source: ExpressionSource): Double = when (source) {
            ExpressionSource.EDITOR -> 1.0
            ExpressionSource.COMMIT -> 0.95
            ExpressionSource.PARTNER -> 0.9
            ExpressionSource.SELF -> 0.7
            ExpressionSource.SCREEN_UNKNOWN -> 0.5
        }

        private fun addText(
            map: MutableMap<String, Entry>,
            text: String,
            source: ExpressionSource,
            side: ScreenSide,
            at: Long,
            order: Int,
        ) {
            for (surface in extractExpressions(text)) {
                if (map.size >= MAX_ENTRIES && surface !in map) continue
                val w = baseWeight(source)
                val old = map[surface]
                if (old == null || w > old.baseWeight) {
                    map[surface] = Entry(surface, source, side, at, order, w)
                }
            }
        }

        /**
         * 表現の抽出。句読点・空白で切り、漢字/かな/カタカナ/英数字の並びから
         * 全体と部分表現（漢字+ひらがな、漢字直後のひらがな、1字漢字、カタカナ語）を拾う。
         */
        fun extractExpressions(text: String): Set<String> {
            val out = LinkedHashSet<String>()
            // ひらがなの語は ContextLexicon と同じ切り分けで拾う（学校いった の いった、
            // かわいいね の かわいい。見ている の ている のような送り仮名断片は拾わない）。
            out += ContextLexicon.hiraganaWordsOf(text, includeAfterKanjiCompound = true)
            var i = 0
            while (i < text.length) {
                if (!isExpressionChar(text[i])) { i++; continue }
                var j = i + 1
                while (j < text.length && isExpressionChar(text[j])) j++
                val run = text.substring(i, j)
                addRun(out, run)
                i = j
            }
            return out
        }

        private fun addRun(out: MutableSet<String>, run: String) {
            if (run.length in 2..MAX_SURFACE) out += run
            var i = 0
            while (i < run.length) {
                val c = run[i]
                when {
                    isKanji(c) -> {
                        out += c.toString() // 1字漢字
                        var j = i + 1
                        while (j < run.length && isKanji(run[j])) j++
                        if (j - i in 2..MAX_SURFACE) out += run.substring(i, j)
                        // 漢字+ひらがな（学校いった、溜める）。直後のひらがなだけ（いった）は
                        // 漢字2字以上の直後で送り仮名型でないときだけ（見ている の ている、
                        // 美味しかった の しかった、橋を渡った の った を表現にしない）。
                        var k = j
                        while (k < run.length && isHiragana(run[k])) k++
                        if (k > j) {
                            if (k - i in 2..MAX_SURFACE) out += run.substring(i, k)
                            val tail = run.substring(j, k)
                            if (j - i >= 2 && tail.length in 3..MAX_SURFACE &&
                                !ContextLexicon.isOkuriganaLikeKana(tail)
                            ) {
                                out += tail
                            }
                        }
                        i = j
                    }
                    isKatakana(c) || c == 'ー' -> {
                        var j = i + 1
                        while (j < run.length && (isKatakana(run[j]) || run[j] == 'ー')) j++
                        if (j - i in 2..MAX_SURFACE) out += run.substring(i, j)
                        i = j
                    }
                    isHiragana(c) -> {
                        // ひらがなの並び全体は表現にしない（あめがふってきた 型の断片汚染）。
                        // 語として切り分けたものは extractExpressions 冒頭で入っている。
                        var j = i + 1
                        while (j < run.length && isHiragana(run[j])) j++
                        i = j
                    }
                    else -> { // 英数字
                        var j = i + 1
                        while (j < run.length && run[j].isLetterOrDigit() && !isJapanese(run[j])) j++
                        if (j - i in 2..MAX_SURFACE) out += run.substring(i, j)
                        i = j
                    }
                }
            }
        }

        private fun isKanji(c: Char) = c in '一'..'鿿' || c == '々'
        private fun isHiragana(c: Char) = c in 'ぁ'..'ゖ'
        private fun isKatakana(c: Char) = c in 'ァ'..'ヺ'
        private fun isJapanese(c: Char) = isKanji(c) || isHiragana(c) || isKatakana(c)
        private fun isExpressionChar(c: Char) = isJapanese(c) || c == 'ー' || c.isLetterOrDigit()
    }
}
