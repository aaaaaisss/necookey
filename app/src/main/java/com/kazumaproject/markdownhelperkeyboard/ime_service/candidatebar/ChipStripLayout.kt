package com.kazumaproject.markdownhelperkeyboard.ime_service.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipStripData
import kotlin.math.abs

/**
 * 文節チップ列の並べ方と当たり判定（Android なし。文字幅は [measure] で注入）。
 *
 * - 普段: チップ = 左右に [chipPadding] を付けた表記。チップの間は [gap]。チップの上のタップ = 選択、
 *   2 つのチップの間（[joinAt]: 隙間＋両側のチップ端の細い帯）のタップ = くっつける（2026-11-04 復活）。
 * - 長押し（docs/CHIP_BAR.md「2026-11-05 長押しの区切りポップアップ」）: チップ列の上に読みのかなを大きく出し、押した所に一番近い
 *   文字の境目（[holdStartGap]）にカーソル。指を置いたまま横に動かすとカーソルが相対的に動き（[HoldCursor]）、離すとそこの区切りを
 *   入れる／消す（[toggleBoundary]）。長い読みは窓（[holdWindowFirst]）で見せる。
 */
class ChipStripLayout(
    val chipPadding: Float,
    val gap: Float,
) {
    data class Box(val left: Float, val right: Float) {
        val width: Float get() = right - left
        val center: Float get() = (left + right) / 2f
        operator fun contains(x: Float): Boolean = x >= left && x < right
    }

    /** 表記の 1 区切りと、その真上に出す読み仮名（reading が空ならルビなし）。rubySegments の結果。 */
    data class RubySegment(val label: String, val reading: String)

    /**
     * チップ内の 1 セグメントの置き場所。left はチップ左端からの相対位置（chipPadding 込み）、
     * width は表記セグメント幅と読みセグメント幅（READING_TEXT_SCALE 倍）の大きい方。
     * 表記も読みもこのセグメントの中央に描くので、読みが対応する漢字等の真上に来る。
     */
    data class SegmentBox(
        val label: String,
        val reading: String,
        val left: Float,
        val width: Float,
    ) {
        val right: Float get() = left + width
        val center: Float get() = left + width / 2f
    }

    data class Laid(
        val chips: List<Box>,
        val width: Float,
        /** チップごとのセグメント（[chips] と同じ並び・同じ数）。 */
        val segments: List<List<SegmentBox>> = emptyList(),
    ) {
        companion object {
            val EMPTY = Laid(emptyList(), 0f)
        }
    }

    fun layout(data: ChipStripData, measure: (String) -> Float): Laid {
        if (data.items.isEmpty()) return Laid.EMPTY
        val chips = ArrayList<Box>(data.items.size)
        val allSegments = ArrayList<List<SegmentBox>>(data.items.size)
        var x = gap
        for (item in data.items) {
            // セグメントごとに、表記とその上の読み仮名の広い方で幅を確保する
            // （読み全体でなく対応する区切りごとに確保するので、送り仮名の上に読みが被らない）。
            val segBoxes = ArrayList<SegmentBox>()
            var segX = chipPadding
            for (seg in rubySegments(item.label, item.reading)) {
                val readingWidth = if (seg.reading.isNotEmpty()) {
                    measure(seg.reading) * READING_TEXT_SCALE
                } else {
                    0f
                }
                val w = maxOf(measure(seg.label), readingWidth)
                segBoxes += SegmentBox(seg.label, seg.reading, segX, w)
                segX += w
            }
            val left = x
            x += segX + chipPadding
            chips += Box(left, x)
            allSegments += segBoxes
            x += gap
        }
        return Laid(chips, x, allSegments)
    }

    /** 指の [x]（チップ列の座標 = スクロール込み）の下のチップ。チップの外（隙間・余白）は -1。 */
    fun chipAt(laid: Laid, x: Float): Int = laid.chips.indexOfFirst { x in it }

    /**
     * くっつける当たり判定: [x] がチップ i と i+1 の間なら i、それ以外は null。帯 = 隙間全体＋両側のチップの端
     * （それぞれ min([edgeSlop], チップ幅 × [EDGE_FRACTION])。チップの中央側の大部分は選択のまま残る）。
     * 普段のタップはこれを先に見て、外れたら [chipAt]。
     */
    fun joinAt(laid: Laid, x: Float, edgeSlop: Float): Int? {
        val c = laid.chips
        for (i in 0 until c.size - 1) {
            val a = c[i]
            val b = c[i + 1]
            val left = a.right - minOf(edgeSlop, a.width * EDGE_FRACTION)
            val right = b.left + minOf(edgeSlop, b.width * EDGE_FRACTION)
            if (x >= left && x < right) return i
        }
        return null
    }

    /**
     * はみ出したときの横スクロール量（0..[maxScroll]）。
     * - [reveal] = true で選択中のチップがあれば、[current] から最小限動かしてそのチップを見せる。
     * - 見せるチップが無いとき: [followEnd] = true なら右端（打っている所）、false なら [current] のまま（手でスクロールした位置を保つ）。
     */
    fun scrollFor(
        laid: Laid,
        data: ChipStripData,
        viewWidth: Float,
        current: Float,
        reveal: Boolean = true,
        followEnd: Boolean = true,
    ): Float {
        val overflow = maxScroll(laid, viewWidth)
        if (overflow <= 0f) return 0f
        val focus = data.selectedIndex
        if (focus >= 0 && focus < laid.chips.size) {
            return if (reveal) revealScroll(laid, focus, viewWidth, current) else current.coerceIn(0f, overflow)
        }
        return if (followEnd) overflow else current.coerceIn(0f, overflow)
    }

    /** スクロールできる最大量（はみ出していなければ 0）。 */
    fun maxScroll(laid: Laid, viewWidth: Float): Float = (laid.width - viewWidth).coerceAtLeast(0f)

    /** チップ [index] が（両側の隙間ごと）見えるように [current] から最小限動かしたスクロール量。 */
    fun revealScroll(laid: Laid, index: Int, viewWidth: Float, current: Float): Float {
        val overflow = maxScroll(laid, viewWidth)
        if (overflow <= 0f) return 0f
        val box = laid.chips.getOrNull(index) ?: return current.coerceIn(0f, overflow)
        var scroll = current.coerceIn(0f, overflow)
        // チップが表示幅より広いときは左端を優先（読み始めが見える）
        if (box.right + gap > scroll + viewWidth) scroll = box.right + gap - viewWidth
        if (box.left - gap < scroll) scroll = box.left - gap
        return scroll.coerceIn(0f, overflow)
    }

    /** 選択チップの端のハンドル: [left] = 左端（左隣との区切り）、そうでなければ右端。[x] = 区切りの位置（隙間の真ん中）。 */
    data class Handle(val left: Boolean, val x: Float)

    /** 選択チップ [selected] のハンドル（左隣があれば左端、右隣があれば右端）。 */
    fun handles(laid: Laid, selected: Int): List<Handle> {
        val c = laid.chips
        if (selected !in c.indices) return emptyList()
        val out = ArrayList<Handle>(2)
        if (selected > 0) out += Handle(true, (c[selected - 1].right + c[selected].left) / 2f)
        if (selected < c.lastIndex) out += Handle(false, (c[selected].right + c[selected + 1].left) / 2f)
        return out
    }

    /**
     * ハンドルの当たり判定: [x]（チップ列の座標）から区切りまで [halfWidth] 以内の一番近いハンドル。無ければ null。
     * ここで押しただけ（横に動かさない）なら普段のタップ（くっつける / 選択）のまま。横に動かしたときだけハンドルを動かす。
     */
    fun handleAt(laid: Laid, selected: Int, x: Float, halfWidth: Float): Handle? =
        handles(laid, selected).filter { abs(x - it.x) <= halfWidth }.minByOrNull { abs(x - it.x) }

    companion object {
        /**
         * 端のハンドルを動かす準備: チップ列 [data] の選択チップの左端（[left]）か右端の区切りを、両隣のチップの中で動かす。
         * 選択なし・その側に隣が無いときは null。
         */
        fun handleDrag(data: ChipStripData, left: Boolean): HandleDrag? {
            val sel = data.selectedIndex
            if (sel < 0) return null
            val l = if (left) sel - 1 else sel // 動かす区切りの左のチップ
            if (l < 0 || l + 1 > data.items.lastIndex) return null
            val (reading, bounds) = segSource(data)
            val letters = codePoints(reading)
            val counts = data.items.map { codePoints(it.reading).size }
            val lo = counts.take(l).sum()
            val gap = lo + counts[l]
            val hi = gap + counts[l + 1]
            val offsets = segOffsets(letters)
            return HandleDrag(reading, letters, offsets, bounds, sel, left, offsets[gap], gap, lo, hi)
        }

        /** くっつける帯がチップに食い込む最大の割合（チップ幅の 1/5。小さいチップでも 3/5 は選択に残る）。 */
        const val EDGE_FRACTION = 0.2f

        /** チップ上段の読み仮名の文字サイズ比（表記に対する）。 */
        const val READING_TEXT_SCALE = 0.55f

        /**
         * 読み仮名（上）と表記（下）の2行のベースライン。
         *
         * 高さが足りないと読みと表記が重なっていたため、フォントの
         * ascent/descent から実際の行高を測り、収まらなければ両方を
         * 同じ倍率で縮めて、ブロック全体を上下中央に置く。
         * ascent は負、descent は正（Paint の fontMetrics と同じ符号）。
         */
        data class TwoLineBaselines(
            val scale: Float,
            val readingBaseline: Float,
            val labelBaseline: Float,
        )

        fun twoLineBaselines(
            height: Float,
            vPad: Float,
            labelAscent: Float,
            labelDescent: Float,
            readingAscent: Float,
            readingDescent: Float,
            gap: Float,
        ): TwoLineBaselines {
            val labelHeight = labelDescent - labelAscent
            val readingHeight = readingDescent - readingAscent
            val available = (height - vPad * 2f).coerceAtLeast(1f)
            val needed = readingHeight + gap + labelHeight
            val scale = if (needed > 0f) minOf(1f, available / needed) else 1f
            val blockHeight = needed * scale
            val top = (height - blockHeight) / 2f
            val readingBaseline = top - readingAscent * scale
            val labelBaseline = readingBaseline + readingDescent * scale +
                gap * scale - labelAscent * scale
            return TwoLineBaselines(scale, readingBaseline, labelBaseline)
        }

        /** 読みを 1 文字（コードポイント）ずつ（presenter の letters と同じ分け方）。 */
        fun codePoints(reading: String): List<String> {
            val out = ArrayList<String>()
            var i = 0
            while (i < reading.length) {
                val next = reading.offsetByCodePoints(i, 1)
                out += reading.substring(i, next)
                i = next
            }
            return out
        }

        // ---- 読み仮名（ルビ）の割り当て ----

        /** [rubySegments] の結果キャッシュ（上限付き、古いものから捨てる）。relayout のたびに割り当て直さない。 */
        private val rubyCache = LinkedHashMap<Pair<String, String>, List<RubySegment>>(64, 0.75f, true)
        private const val RUBY_CACHE_MAX = 256

        /** 非かな 1 文字あたりの読みがこれを超えたら割り当て失敗とみなす（熟字訓・長い訓読みは 5 程度までありうる）。 */
        private const val RUBY_MAX_PER_LETTER = 6.0

        /**
         * 表記 [label] を、真上に読み仮名を出す区切りに分ける。
         *
         * 表記をかなラン（送り仮名・助詞。カタカナはひらがな化して照合）と非かなラン（漢字等）に分け、
         * かなランを読みの中のアンカーにして、間の非かなランに対応する読み部分を割り当てる。
         * 例: 食べる/たべる → 食=た・べる=なし、学校行った/がっこういった → 学校=がっこう・行=い・った=なし、
         * お金/おかね → お=なし・金=かね。
         *
         * アンカーの位置は最初の出現で決めない（昨日の夜/きのうのよる で「の」の最初の出現を取ると
         * 昨日=き・夜=うのよる になる）。割り当て全体を DP で最適化し、非かな 1 文字あたりの読み長が
         * 自然（目安 1〜3 かな）な割り当てを選ぶ。同点ならアンカーが早い方。
         *
         * 非かなランが 3 文字以上で送り仮名らしいかなランが続くときは、最後の 1 文字を語幹として分ける
         * （学校行った → 学校・行・った。明日は のような 2 文字の熟字訓や、助詞が続く 図書館は は分けない）。
         * 語幹との境界では長音を割る割り当て（学校=がっこ・行=うい）にペナルティを付ける。
         *
         * 読みが空・表記と同一（カタカナ/ひらがなの違いだけも含む）ならルビなしの 1 セグメント。
         * アンカーが見つからない・割り当てが不自然すぎる場合は、表記全体に読み全体を載せる
         * 1 セグメントにフォールバックする（描画側で中央揃え）。
         */
        fun rubySegments(label: String, reading: String): List<RubySegment> {
            if (label.isEmpty()) return emptyList()
            if (reading.isEmpty() || reading == label) return listOf(RubySegment(label, ""))
            val key = label to reading
            synchronized(rubyCache) { rubyCache[key]?.let { return it } }
            val result = computeRubySegments(label, reading)
            synchronized(rubyCache) {
                rubyCache[key] = result
                while (rubyCache.size > RUBY_CACHE_MAX) rubyCache.remove(rubyCache.keys.first())
            }
            return result
        }

        private fun computeRubySegments(label: String, reading: String): List<RubySegment> {
            val fallback = listOf(RubySegment(label, reading))
            val normReading = normalizeKana(reading)
            if (normalizeKana(label) == normReading) return listOf(RubySegment(label, ""))
            // 表記をかなラン / 非かなランに分ける
            val rawTexts = ArrayList<String>()
            val rawKana = ArrayList<Boolean>()
            var i = 0
            while (i < label.length) {
                val kana = isKana(label[i])
                var j = i + 1
                while (j < label.length && isKana(label[j]) == kana) j++
                rawTexts += label.substring(i, j)
                rawKana += kana
                i = j
            }
            // 非かなラン 3 文字以上＋送り仮名らしいかなラン: 最後の 1 文字を語幹として分ける
            // （学校行った → 学校・行・った）。助詞・接尾辞が続くときは分けない（図書館は・山田さん）。
            val runTexts = ArrayList<String>()
            val runKana = ArrayList<Boolean>()
            for (r in rawTexts.indices) {
                val text = rawTexts[r]
                val nextKana = if (r + 1 < rawTexts.size && rawKana[r + 1]) normalizeKana(rawTexts[r + 1]) else null
                val letters = codePoints(text)
                if (!rawKana[r] && letters.size >= 3 && nextKana != null && nextKana !in RUBY_NO_STEM_SPLIT) {
                    runTexts += letters.dropLast(1).joinToString("")
                    runKana += false
                    runTexts += letters.last()
                    runKana += false
                } else {
                    runTexts += text
                    runKana += rawKana[r]
                }
            }
            // 全部かなで読みと違う（上の同一チェックで弾けなかった）なら割り当てようがない
            if (runKana.all { it }) return fallback
            val normRuns = runTexts.map { normalizeKana(it) }
            val runLetters = runTexts.map { codePoints(it).size }

            // DP: (ラン番号, 読みの位置) → 残りの割り当ての最小コスト。
            // かなランは読みのその位置にアンカーとして一致しなければならず、
            // 非かなランは読みを k 文字（0 も可）受け持つ。k の選び方でアンカー位置が決まる。
            val inf = Double.POSITIVE_INFINITY
            val stride = reading.length + 1
            val memo = HashMap<Int, Double>()
            val choice = HashMap<Int, Int>() // 非かなランが受け持つ読みの文字数 k
            fun solve(run: Int, pos: Int): Double {
                if (run == runTexts.size) return if (pos == reading.length) 0.0 else inf
                val key = run * stride + pos
                memo[key]?.let { return it }
                var best = inf
                var bestK = -1
                if (runKana[run]) {
                    val anchor = normRuns[run]
                    if (normReading.startsWith(anchor, pos)) {
                        best = solve(run + 1, pos + anchor.length)
                    }
                } else {
                    for (k in 0..(reading.length - pos)) {
                        val rest = solve(run + 1, pos + k)
                        if (rest == inf) continue
                        var cost = rubyRunCost(k, runLetters[run]) + rest
                        // 直前も非かなラン（語幹との境界）なら、境界の置き方自体の自然さも見る
                        if (k > 0 && pos > 0 && run > 0 && !runKana[run - 1]) {
                            cost += rubyBoundaryCost(
                                normalizeKanaChar(reading[pos - 1]),
                                normalizeKanaChar(reading[pos]),
                            )
                        }
                        // 同点は k が小さい方（アンカーが早い方）を残す
                        if (cost < best) {
                            best = cost
                            bestK = k
                        }
                    }
                }
                memo[key] = best
                choice[key] = bestK
                return best
            }
            if (solve(0, 0) == inf) return fallback

            val out = ArrayList<RubySegment>(runTexts.size)
            var pos = 0
            for (run in runTexts.indices) {
                if (runKana[run]) {
                    out += RubySegment(runTexts[run], "")
                    pos += normRuns[run].length
                } else {
                    val k = choice[run * stride + pos] ?: return fallback
                    if (k < 0) return fallback
                    if (k > 0 && k.toDouble() / runLetters[run] > RUBY_MAX_PER_LETTER) return fallback
                    out += RubySegment(runTexts[run], reading.substring(pos, pos + k))
                    pos += k
                }
            }
            if (pos != reading.length) return fallback
            return out
        }

        /**
         * 非かなラン（[labelLetters] 文字）に読み [readingLetters] 文字を割り当てる不自然さ。
         * 1 文字あたり 1〜3 かなを自然とし（中心は 1.6 程度）、外れるほど重くする。
         * 0 文字（読みの無い記号等）も許すが、読みがあるのに 0 に逃げる割り当ては選ばれないよう重くする。
         */
        private fun rubyRunCost(readingLetters: Int, labelLetters: Int): Double {
            if (readingLetters == 0) return 8.0
            val per = readingLetters.toDouble() / labelLetters
            return when {
                per < 1.0 -> 4.0 + (1.0 - per) * 8.0
                per <= 3.0 -> abs(per - 1.6) * 0.5
                else -> 0.7 + (per - 3.0) * 2.0
            }
        }

        /**
         * 語幹分割をしないかなラン（助詞・接尾辞）。これが続く非かなランは 1 語とみなす
         * （図書館は・大学生では・山田さん・子供たち）。
         */
        private val RUBY_NO_STEM_SPLIT = setOf(
            "は", "の", "に", "を", "が", "と", "へ", "も", "で", "や", "か", "な", "ね", "よ", "さ", "わ", "ぞ", "ぜ",
            "だけ", "しか", "ほど", "くらい", "ぐらい", "など", "って", "とか", "から", "まで", "より",
            "ばかり", "こそ", "でも", "には", "では", "ので", "のに", "けど", "けれど",
            "さん", "たち", "みたい", "らしい", "っぽい", "ごと", "おき", "ながら", "つつ",
        )

        /**
         * 非かなラン同士の境界（語幹分割の境目）の不自然さ。[prev] は前のセグメントの読みの最後の字、
         * [first] はこのセグメントの読みの最初の字（どちらも正規化済み）。
         * 長音を割る（がっこ|うい、せんせ|いい）、促音で終わる、ん・っ・ーで始まる境界は重くし、
         * く・き・つ・ちで終わる（音読みの熟語の終わりらしい）境界は軽くする（だいがく|い）。
         */
        private fun rubyBoundaryCost(prev: Char, first: Char): Double = when {
            prev == 'っ' || first == 'ん' || first == 'っ' || first == 'ー' -> 2.0
            first == 'う' && prev in "おこそとのほもよろをごぞどぼぽょ" -> 1.5
            first == 'い' && prev in "えけせてねへめれゑげぜでべぺぇ" -> 1.5
            prev in "くきつち" -> -0.4
            else -> 0.0
        }

        private fun isKana(c: Char): Boolean =
            // ヵヶ は読みが か/が/け/げ と揺れてアンカーにならないので非かな扱い（霞ヶ関・一ヶ月）
            c != 'ヵ' && c != 'ヶ' && (c in 'ぁ'..'ゟ' || c in 'ァ'..'ヺ' || c in 'ー'..'ヿ')

        /** 照合用の正規化（1 文字 → 1 文字なので位置は変わらない）: カタカナ→ひらがな、ヵヶ→かけ、づぢ→ずじ。 */
        private fun normalizeKana(s: String): String {
            val sb = StringBuilder(s.length)
            for (c in s) sb.append(normalizeKanaChar(c))
            return sb.toString()
        }

        private fun normalizeKanaChar(c: Char): Char = when (c) {
            'ヵ', 'ゕ' -> 'か'
            'ヶ', 'ゖ' -> 'け'
            'ヷ' -> 'わ'
            'ヸ' -> 'ゐ'
            'ヹ' -> 'ゑ'
            'ヺ' -> 'を'
            'ヽ' -> 'ゝ'
            'ヾ' -> 'ゞ'
            'づ' -> 'ず'
            'ぢ' -> 'じ'
            in 'ァ'..'ヶ' -> (c.code - 0x60).toChar()
            else -> c
        }

        // ---- 区切り編集モード ----

        /** 区切り編集モードの元: 読み全体（チップの読みを繋げたもの）と今の区切り（読みの UTF-16 位置、0 と末尾を除く）。 */
        fun segSource(data: ChipStripData): Pair<String, Set<Int>> {
            val reading = StringBuilder()
            val bounds = LinkedHashSet<Int>()
            data.items.forEachIndexed { i, item ->
                reading.append(item.reading)
                if (i < data.items.lastIndex) bounds += reading.length
            }
            return reading.toString() to bounds.filterTo(LinkedHashSet()) { it in 1 until reading.length }
        }

        /** 文字の境目 k（0..文字数）の読みの UTF-16 位置。[letters] は [codePoints] の結果。 */
        fun segOffsets(letters: List<String>): IntArray {
            val out = IntArray(letters.size + 1)
            for (k in letters.indices) out[k + 1] = out[k] + letters[k].length
            return out
        }

        /** 区切り（読みの位置）[at] を入れる／消す。 */
        fun toggleBoundary(bounds: Set<Int>, at: Int): Set<Int> =
            if (at in bounds) bounds - at else bounds + at

        // ---- 長押しの区切りポップアップ（2026-11-05） ----

        /**
         * 長押しした所に一番近い文字の境目（1..文字数−1、文字単位）。チップの上なら、そのチップの表記の幅のうち押した割合を
         * チップの読みの文字数に当てて丸める（チップの両端 = その区切り）。チップの外（隙間・余白）なら一番近いチップの端。
         * 読みが 1 文字以下なら null。
         */
        fun holdStartGap(laid: Laid, data: ChipStripData, x: Float): Int? {
            val counts = data.items.map { codePoints(it.reading).size }
            val total = counts.sum()
            if (total < 2 || laid.chips.isEmpty()) return null
            var i = laid.chips.indexOfFirst { x in it }
            val frac: Float
            if (i < 0) {
                // 一番近いチップの近い方の端
                var best = 0
                var bestD = Float.MAX_VALUE
                laid.chips.forEachIndexed { k, box ->
                    val d = minOf(abs(x - box.left), abs(x - box.right))
                    if (d < bestD) { bestD = d; best = k }
                }
                i = best
                frac = if (abs(x - laid.chips[i].left) <= abs(x - laid.chips[i].right)) 0f else 1f
            } else {
                val box = laid.chips[i]
                frac = if (box.width > 0f) ((x - box.left) / box.width).coerceIn(0f, 1f) else 0.5f
            }
            val before = counts.take(i.coerceAtMost(counts.size)).sum()
            val inChip = Math.round(frac * counts.getOrElse(i) { 0 })
            return (before + inChip).coerceIn(1, total - 1)
        }

        /**
         * ポップアップに出す文字の範囲の先頭: 全部入れば 0。入らなければ今の [first] を保ち、カーソル [gap] が
         * 窓の端（両端の境目の 1 つ内側）を越えたときだけ 1 字ずつずらす（文字はふだん動かない）。
         */
        fun holdWindowFirst(count: Int, visible: Int, gap: Int, first: Int): Int {
            if (visible <= 0 || count <= visible) return 0
            var f = first.coerceIn(0, count - visible)
            if (gap < f + 1) f = gap - 1
            if (gap > f + visible - 1) f = gap - visible + 1
            return f.coerceIn(0, count - visible)
        }

        /** 窓の先頭の初期値: カーソル [gap] が窓の中のなるべく [preferredSlot] 番目の境目に来るように。 */
        fun holdInitialFirst(count: Int, visible: Int, gap: Int, preferredSlot: Int): Int {
            if (visible <= 0 || count <= visible) return 0
            return holdWindowFirst(count, visible, gap, gap - preferredSlot.coerceIn(1, visible - 1))
        }
    }

    /**
     * 長押し中のカーソル（相対移動）: 指の横の移動量 [step] ごとに境目を 1 つ動かす（スペースキーのカーソル移動と同じ。
     * 指の絶対位置には合わせないので、ポップアップの文字が動かず、ずれも溜まらない。磁石なし）。端（1 / 文字数−1）で止まったら
     * そこで基準を取り直すので、戻すとすぐ動く。
     */
    class HoldCursor(
        private val count: Int,
        startGap: Int,
        startX: Float,
        private val step: Float,
        /** 動ける範囲（境目の番号）。既定は両端を除く全部。端のハンドル（[HandleDrag]）は隣のチップの端まで。 */
        private val minGap: Int = 1,
        private val maxGap: Int = count - 1,
    ) {
        var gap: Int = startGap.coerceIn(minGap, maxGap.coerceAtLeast(minGap))
            private set
        private var anchorGap = gap
        private var anchorX = startX

        /** 指が [x] に来た。境目が変わったら true。 */
        fun move(x: Float): Boolean {
            if (count < 2 || step <= 0f || maxGap <= minGap) return false
            val raw = anchorGap + ((x - anchorX) / step).let { if (it >= 0f) (it + 0.5f).toInt() else -((-it + 0.5f).toInt()) }
            val g = raw.coerceIn(minGap, maxGap)
            if (g != raw) {
                anchorGap = g
                anchorX = x
            }
            if (g == gap) return false
            gap = g
            return true
        }
    }
}

/**
 * 端のハンドルのドラッグ（純粋な部分）。区切り [from]（読みの UTF-16 位置、文字の境目では [startGap] 番目）を、
 * 左のチップの頭 [minGap] から右のチップの終わり [maxGap] まで 1 字ずつ動かす（両端まで行くと隣とくっつく）。
 * 指の動きは [ChipStripLayout.HoldCursor]（[minGap]..[maxGap]）で数える。
 */
data class HandleDrag(
    val reading: String,
    val letters: List<String>,
    val offsets: IntArray,
    /** 今の区切り（動かす区切りを含む）。 */
    val bounds: Set<Int>,
    val selected: Int,
    val left: Boolean,
    val from: Int,
    val startGap: Int,
    val minGap: Int,
    val maxGap: Int,
) {
    /** ポップアップに出す区切り（動かしている区切りを除く。カーソルが動かしている区切り）。 */
    val otherBounds: Set<Int> get() = bounds - from

    /** 境目 [gap] まで動かすと隣とくっつくか。 */
    fun merges(gap: Int): Boolean = gap <= minGap || gap >= maxGap

    /**
     * 境目 [gap] で離したときの区切りと選択するチップ。動いていなければ null。くっついたら（左のハンドルなら左隣と 1 つになり、
     * そのチップの番号が 1 つ減る）選択はくっついたチップ。
     */
    fun finish(gap: Int): Pair<Set<Int>, Int>? {
        val g = gap.coerceIn(minGap, maxGap)
        if (g == startGap) return null
        val to = offsets[g]
        val next = (otherBounds + to).filterTo(LinkedHashSet()) { it in 1 until reading.length }
        val select = if (merges(g) && left) selected - 1 else selected
        return next to select
    }

    override fun equals(other: Any?): Boolean = other is HandleDrag && reading == other.reading && from == other.from &&
        bounds == other.bounds && selected == other.selected && left == other.left && minGap == other.minGap && maxGap == other.maxGap

    override fun hashCode(): Int = (reading.hashCode() * 31 + from) * 31 + selected
}
