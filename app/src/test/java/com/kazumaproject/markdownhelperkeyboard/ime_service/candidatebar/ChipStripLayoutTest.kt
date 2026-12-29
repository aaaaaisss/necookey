package com.kazumaproject.markdownhelperkeyboard.ime_service.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipStripData
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipStripItem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/** チップ列の並べ方と当たり判定（1 文字 = 10px で測る）、長押しの区切りポップアップの純粋な部分。 */
class ChipStripLayoutTest {

    private val spec = ChipStripLayout(chipPadding = 10f, gap = 6f)
    private val measure: (String) -> Float = { it.length * 10f }

    @Test
    fun layoutPlacesChipsWithPaddingAndGap() {
        val laid = spec.layout(ChipStripData(listOf(ChipStripItem("では", false), ChipStripItem("着物", true))), measure)
        // [6, 46) [52, 92)、幅 98
        assertEquals(listOf(ChipStripLayout.Box(6f, 46f), ChipStripLayout.Box(52f, 92f)), laid.chips)
        assertEquals(98f, laid.width)
    }

    @Test
    fun chipAtOnlyInsideChips() {
        val laid = spec.layout(ChipStripData(listOf(ChipStripItem("では", false), ChipStripItem("着物", false))), measure)
        assertEquals(0, spec.chipAt(laid, 20f))
        assertEquals(0, spec.chipAt(laid, 45f))
        assertEquals(1, spec.chipAt(laid, 80f))
        // 隙間 [46, 52) と左右の余白はチップではない（隙間は joinAt で くっつける）
        assertEquals(-1, spec.chipAt(laid, 49f))
        assertEquals(-1, spec.chipAt(laid, 2f))
        assertEquals(-1, spec.chipAt(laid, 200f))
    }

    @Test
    fun joinAtCoversGapAndThinChipEdgesOnly() {
        // [6, 46) [52, 92) [98, 128)
        val laid = spec.layout(
            ChipStripData(listOf(ChipStripItem("では", false), ChipStripItem("着物", false), ChipStripItem("だ", false))),
            measure,
        )
        // 帯 0|1 = [46 - min(6, 8), 52 + min(6, 8)) = [40, 58)
        assertEquals(0, spec.joinAt(laid, 49f, edgeSlop = 6f))
        assertEquals(0, spec.joinAt(laid, 41f, edgeSlop = 6f))
        assertEquals(0, spec.joinAt(laid, 57f, edgeSlop = 6f))
        assertNull(spec.joinAt(laid, 39f, edgeSlop = 6f)) // チップ 0 の中 = 選択
        assertNull(spec.joinAt(laid, 70f, edgeSlop = 6f))
        // 端の幅が大きくても各チップの幅の 1/5 まで: 帯 1|2 = [92 - 8, 98 + 6) = [84, 104)
        assertEquals(1, spec.joinAt(laid, 103f, edgeSlop = 12f))
        assertNull(spec.joinAt(laid, 104f, edgeSlop = 12f))
        assertNull(spec.joinAt(laid, 83f, edgeSlop = 12f))
        assertEquals(2, spec.chipAt(laid, 104f))
        // 左右の余白・1 チップだけ は くっつけない
        assertNull(spec.joinAt(laid, 2f, edgeSlop = 6f))
        val one = spec.layout(ChipStripData(listOf(ChipStripItem("では", false))), measure)
        assertNull(spec.joinAt(one, 47f, edgeSlop = 6f))
    }

    @Test
    fun scrollKeepsFocusVisibleOrShowsRightEnd() {
        val items = (0 until 6).map { ChipStripItem("ああああ", it == 1) }
        val data = ChipStripData(items)
        val laid = spec.layout(data, measure) // 1 チップ 60、幅 6 + 6×66 = 402
        assertEquals(0f, spec.scrollFor(laid, data, 500f, 0f)) // 収まる
        assertEquals(0f, spec.scrollFor(laid, data, 200f, 0f)) // 選択チップ [72,132) は見えている
        val tail = ChipStripData(items.map { it.copy(selected = false) })
        assertEquals(202f, spec.scrollFor(laid, tail, 200f, 0f)) // 選択なし → 右端
        val last = ChipStripData(items.mapIndexed { i, it -> it.copy(selected = i == 5) })
        assertEquals(202f, spec.scrollFor(laid, last, 200f, 0f))
    }

    @Test
    fun scrollKeepsManualPositionUnlessFocusOrReadingChanges() {
        val items = (0 until 6).map { ChipStripItem("ああああ", false) }
        val data = ChipStripData(items)
        val laid = spec.layout(data, measure) // 幅 402、表示 200 → 最大 202
        assertEquals(202f, spec.maxScroll(laid, 200f))
        // 選択なし: 打っている間は右端、手でスクロールした後（followEnd = false）はその位置を保つ（範囲内に丸める）
        assertEquals(202f, spec.scrollFor(laid, data, 200f, 50f))
        assertEquals(50f, spec.scrollFor(laid, data, 200f, 50f, followEnd = false))
        assertEquals(202f, spec.scrollFor(laid, data, 200f, 900f, followEnd = false))
        // 選択あり: reveal で最小限動かして見せる。reveal しない更新では手の位置のまま
        val sel0 = ChipStripData(items.mapIndexed { i, it -> it.copy(selected = i == 0) })
        assertEquals(0f, spec.scrollFor(laid, sel0, 200f, 150f))
        assertEquals(150f, spec.scrollFor(laid, sel0, 200f, 150f, reveal = false))
    }

    @Test
    fun revealScrollBringsChipIntoViewWithMinimalMove() {
        val data = ChipStripData((0 until 6).map { ChipStripItem("ああああ", false) })
        val laid = spec.layout(data, measure) // チップ [6+66k, 66+66k)
        assertEquals(10f, spec.revealScroll(laid, 1, 200f, 10f)) // [72,132) は見えている
        assertEquals(136f, spec.revealScroll(laid, 4, 200f, 0f)) // [270,330) → 右端 336 - 200
        assertEquals(198f, spec.revealScroll(laid, 3, 200f, 202f)) // [204,264) → 左端 198
        // 表示より広いチップは左端を優先
        val wide = spec.layout(ChipStripData(listOf(ChipStripItem("あ".repeat(30), false), ChipStripItem("い", false))), measure)
        assertEquals(0f, spec.revealScroll(wide, 0, 100f, 150f))
    }

    // ---- 長押しの区切りポップアップ ----

    private fun item(label: String, reading: String) = ChipStripItem(label, false, reading = reading)

    @Test
    fun segSourceJoinsReadingsAndBoundaries() {
        val data = ChipStripData(listOf(item("では", "では"), item("着物", "きもの"), item("を", "を")))
        assertEquals("ではきものを" to setOf(2, 5), ChipStripLayout.segSource(data))
        assertEquals("きもの" to emptySet<Int>(), ChipStripLayout.segSource(ChipStripData(listOf(item("着物", "きもの")))))
        assertEquals("" to emptySet<Int>(), ChipStripLayout.segSource(ChipStripData.EMPTY))
    }

    @Test
    fun segOffsetsFollowCodePoints() {
        assertArrayEquals(intArrayOf(0, 1, 2, 3), ChipStripLayout.segOffsets(ChipStripLayout.codePoints("きもの")))
        // サロゲートペア（𠮷 = 2 単位）は 1 マス
        val sp = ChipStripLayout.codePoints("𠮷やの")
        assertEquals(listOf("𠮷", "や", "の"), sp)
        assertArrayEquals(intArrayOf(0, 2, 3, 4), ChipStripLayout.segOffsets(sp))
    }

    @Test
    fun toggleBoundaryAddsAndRemoves() {
        val b = setOf(2, 5)
        assertEquals(setOf(2, 5, 3), ChipStripLayout.toggleBoundary(b, 3))
        assertEquals(setOf(5), ChipStripLayout.toggleBoundary(b, 2))
        assertEquals(b, ChipStripLayout.toggleBoundary(ChipStripLayout.toggleBoundary(b, 4), 4))
    }

    @Test
    fun holdStartGapMapsPressFractionToReadingLetters() {
        // では[6,46) 着物[52,92)、読み では|きもの（5 字、境目 1..4）
        val data = ChipStripData(listOf(item("では", "では"), item("着物", "きもの")))
        val laid = spec.layout(data, measure)
        assertEquals(1, ChipStripLayout.holdStartGap(laid, data, 26f)) // では の真ん中 → で|は
        assertEquals(1, ChipStripLayout.holdStartGap(laid, data, 7f)) // 左端は境目 0 → 1 に丸める
        assertEquals(2, ChipStripLayout.holdStartGap(laid, data, 45f)) // では の右端 = 区切り
        assertEquals(2, ChipStripLayout.holdStartGap(laid, data, 49f)) // 隙間 = 区切り
        assertEquals(3, ChipStripLayout.holdStartGap(laid, data, 65f)) // 着物 の 1/3 → き|もの
        assertEquals(4, ChipStripLayout.holdStartGap(laid, data, 91f)) // 末尾 → 4 に丸める
        assertNull(ChipStripLayout.holdStartGap(spec.layout(ChipStripData(listOf(item("木", "き"))), measure), ChipStripData(listOf(item("木", "き"))), 10f))
    }

    @Test
    fun holdCursorMovesRelativelyAndReanchorsAtEnds() {
        val c = ChipStripLayout.HoldCursor(count = 6, startGap = 2, startX = 100f, step = 20f)
        assertEquals(2, c.gap)
        assertFalse(c.move(109f)) // 半歩未満は動かない
        assertTrue(c.move(111f)); assertEquals(3, c.gap)
        assertTrue(c.move(160f)); assertEquals(5, c.gap) // 端で止まる（3 歩分 = 5）
        c.move(300f); assertEquals(5, c.gap)
        // 端で基準を取り直したので、戻すとすぐ動く
        assertTrue(c.move(280f)); assertEquals(4, c.gap)
        c.move(-500f); assertEquals(1, c.gap)
        assertTrue(c.move(-480f)); assertEquals(2, c.gap)
    }

    @Test
    fun holdWindowShiftsOnlyAtEdges() {
        assertEquals(0, ChipStripLayout.holdWindowFirst(count = 5, visible = 8, gap = 3, first = 2)) // 全部入る
        // 20 字を 8 マスで: 窓 [4,12) の境目 5..11 の間は動かない
        assertEquals(4, ChipStripLayout.holdWindowFirst(20, 8, 7, 4))
        assertEquals(4, ChipStripLayout.holdWindowFirst(20, 8, 11, 4))
        assertEquals(5, ChipStripLayout.holdWindowFirst(20, 8, 12, 4))
        assertEquals(3, ChipStripLayout.holdWindowFirst(20, 8, 4, 4))
        assertEquals(12, ChipStripLayout.holdWindowFirst(20, 8, 19, 15)) // 最後まで
        assertEquals(6, ChipStripLayout.holdInitialFirst(20, 8, gap = 9, preferredSlot = 3))
        assertEquals(0, ChipStripLayout.holdInitialFirst(20, 8, gap = 2, preferredSlot = 5))
    }

    // ---- 選択チップの端のハンドル（2026-11-07） ----

    private val three = ChipStripData(
        listOf(
            ChipStripItem("では", false, reading = "では"),
            ChipStripItem("着物", true, reading = "きもの"),
            ChipStripItem("だ", false, reading = "だ"),
        ),
    )

    @Test
    fun handlesSitOnSelectedChipBoundariesWithGenerousTargets() {
        // [6, 46) [52, 92) [98, 128)
        val laid = spec.layout(three, measure)
        assertEquals(
            listOf(ChipStripLayout.Handle(true, 49f), ChipStripLayout.Handle(false, 95f)),
            spec.handles(laid, 1),
        )
        assertEquals(true, spec.handleAt(laid, 1, 60f, 22f)?.left)
        assertEquals(false, spec.handleAt(laid, 1, 80f, 22f)?.left)
        assertNull(spec.handleAt(laid, 1, 72f, 22f)) // 両方から 23 離れている
        // 端のチップは片側だけ、選択なしは無し
        assertEquals(listOf(false), spec.handles(laid, 0).map { it.left })
        assertEquals(listOf(true), spec.handles(laid, 2).map { it.left })
        assertTrue(spec.handles(laid, -1).isEmpty())
    }

    @Test
    fun handleDragMovesBoundaryAndMergesAtNeighborEnd() {
        // ではきものだ、区切り {2, 5}、選択 = きもの
        val left = ChipStripLayout.handleDrag(three, left = true)!!
        assertEquals(2, left.from)
        assertEquals(Triple(0, 2, 5), Triple(left.minGap, left.startGap, left.maxGap))
        assertEquals(setOf(5), left.otherBounds)
        assertNull(left.finish(2)) // 動いていない
        assertEquals(setOf(3, 5) to 1, left.finish(3)) // 1 字右へ（き を左隣へ渡す）
        assertEquals(setOf(1, 5) to 1, left.finish(1)) // 1 字左へ（は をもらう）
        assertEquals(setOf(5) to 0, left.finish(0)) // 左隣の頭まで → くっつく（選択はくっついたチップ）
        assertEquals(setOf(5) to 0, left.finish(5)) // 右の端まで → くっつく
        assertTrue(left.merges(0) && left.merges(5) && !left.merges(3))

        val right = ChipStripLayout.handleDrag(three, left = false)!!
        assertEquals(Triple(2, 5, 6), Triple(right.minGap, right.startGap, right.maxGap))
        assertEquals(setOf(2, 4) to 1, right.finish(4))
        assertEquals(setOf(2) to 1, right.finish(6)) // 右隣（だ）を取り込む
        assertEquals(setOf(2) to 1, right.finish(99)) // 範囲外は端に丸める

        // 選択なし・その側に隣が無い
        val first = three.copy(items = three.items.mapIndexed { i, it -> it.copy(selected = i == 0) })
        assertNull(ChipStripLayout.handleDrag(first, left = true))
        assertEquals(Triple(0, 2, 5), ChipStripLayout.handleDrag(first, left = false)!!.let { Triple(it.minGap, it.startGap, it.maxGap) })
        assertNull(ChipStripLayout.handleDrag(three.copy(items = three.items.map { it.copy(selected = false) }), left = true))
    }

    @Test
    fun holdCursorRespectsHandleRange() {
        // 境目 0..5 の範囲で、2 から 10px ごとに 1 つ
        val c = ChipStripLayout.HoldCursor(6, 2, 0f, 10f, minGap = 0, maxGap = 5)
        assertTrue(c.move(-20f))
        assertEquals(0, c.gap) // 両端まで行ける（くっつく）
        assertFalse(c.move(-60f))
        assertEquals(0, c.gap)
        assertTrue(c.move(-50f)) // 端で基準を取り直すので戻すとすぐ動く
        assertEquals(1, c.gap)
        assertTrue(c.move(100f))
        assertEquals(5, c.gap)
        // 既定の範囲は 1..count-1（長押し）
        val d = ChipStripLayout.HoldCursor(6, 2, 0f, 10f)
        d.move(-100f)
        assertEquals(1, d.gap)
    }

    @Test
    fun twoLineBaselinesNeverOverlapReadingAndLabel() {
        // 表記17px（ascent-14/descent4）、読み9.35px（ascent-7.7/descent2.2）相当
        for (height in listOf(60f, 52f, 44f, 36f, 30f)) {
            val two = ChipStripLayout.twoLineBaselines(
                height = height, vPad = 4f,
                labelAscent = -14f, labelDescent = 4f,
                readingAscent = -7.7f, readingDescent = 2.2f,
                gap = 2f,
            )
            val readingBottom = two.readingBaseline + 2.2f * two.scale
            val labelTop = two.labelBaseline - 14f * two.scale
            assertTrue("h=$height readingBottom=$readingBottom labelTop=$labelTop",
                readingBottom < labelTop)
            assertTrue(two.readingBaseline + -7.7f * two.scale >= 0f)
            assertTrue(two.labelBaseline + 4f * two.scale <= height)
        }
        // 高さが十分なら縮めない
        val roomy = ChipStripLayout.twoLineBaselines(
            height = 60f, vPad = 4f,
            labelAscent = -14f, labelDescent = 4f,
            readingAscent = -7.7f, readingDescent = 2.2f, gap = 2f,
        )
        assertEquals(1f, roomy.scale)
    }

    @Test
    fun layoutReservesWidthForReadingAboveChip() {
        // 表記「着物」(20px) より読み「きもの」(30px×0.55=16.5px) が狭い場合は表記幅のまま
        val a = spec.layout(
            ChipStripData(listOf(ChipStripItem("着物", false, reading = "きもの"))), measure,
        )
        assertEquals(listOf(ChipStripLayout.Box(6f, 46f)), a.chips)
        // 読みが長い場合は読みの小さい文字幅で広がる: 「今日」(20) /「きょう」(30×0.55=16.5) は表記勝ち、
        // 「駅」(10) /「えき」(20×0.55=11) は読み勝ちで 6+11+20=37
        val b = spec.layout(
            ChipStripData(listOf(ChipStripItem("駅", false, reading = "えき"))), measure,
        )
        assertEquals(37f, b.chips[0].right, 0.01f)
        // 表記と同じ読み（かなチップ）は幅に数えない
        val c = spec.layout(
            ChipStripData(listOf(ChipStripItem("では", false, reading = "では"))), measure,
        )
        assertEquals(listOf(ChipStripLayout.Box(6f, 46f)), c.chips)
    }

    // ---- 読み仮名（ルビ）の割り当て ----

    private fun ruby(label: String, reading: String) =
        ChipStripLayout.rubySegments(label, reading).map { it.label to it.reading }

    @Test
    fun rubySegmentsAlignReadingOverKanjiRuns() {
        // 送り仮名の上には読みを載せない
        assertEquals(listOf("食" to "た", "べる" to ""), ruby("食べる", "たべる"))
        assertEquals(
            listOf("学校" to "がっこう", "行" to "い", "った" to ""),
            ruby("学校行った", "がっこういった"),
        )
        // 全部漢字なら全体に読み全体
        assertEquals(listOf("治療" to "ちりょう"), ruby("治療", "ちりょう"))
        assertEquals(listOf("駅" to "えき"), ruby("駅", "えき"))
        // 先頭のかな（接頭辞）の上には載せない
        assertEquals(listOf("お" to "", "金" to "かね"), ruby("お金", "おかね"))
        // カタカナ表記はひらがな化してアンカー照合する
        assertEquals(listOf("行" to "い", "ッタ" to ""), ruby("行ッタ", "いった"))
        assertEquals(listOf("漢字" to "かんじ", "カナ" to ""), ruby("漢字カナ", "かんじかな"))
    }

    @Test
    fun rubySegmentsPickNaturalAnchorPosition() {
        // 「の」の最初の出現（きのうの中）を取ると 昨日=き・夜=うのよる になってしまう。
        // 非かな 1 文字あたりの読み長が自然な割り当てを選ぶ。
        assertEquals(
            listOf("昨日" to "きのう", "の" to "", "夜" to "よる"),
            ruby("昨日の夜", "きのうのよる"),
        )
        assertEquals(
            listOf("野" to "の", "の" to "", "花" to "はな"),
            ruby("野の花", "ののはな"),
        )
        // 非かなラン 3 文字以上＋送り仮名は最後の 1 文字を語幹に分け、長音を割らない
        // （今日=きょ・食=うた や 大学=だいが・行=くい にならない）
        assertEquals(
            listOf("今日" to "きょう", "食" to "た", "べる" to ""),
            ruby("今日食べる", "きょうたべる"),
        )
        assertEquals(
            listOf("大学" to "だいがく", "行" to "い", "く" to ""),
            ruby("大学行く", "だいがくいく"),
        )
        // 2 文字の熟字訓＋助詞は分けない
        assertEquals(listOf("明日" to "あした", "は" to ""), ruby("明日は", "あしたは"))
    }

    @Test
    fun rubySegmentsFallBackToWholeLabel() {
        // アンカー（べる）が読みに無い → 表記全体に読み全体（中央揃えで描く）
        assertEquals(listOf("食べる" to "のむ"), ruby("食べる", "のむ"))
        // 全部かなで読みと違う
        assertEquals(listOf("では" to "きもの"), ruby("では", "きもの"))
    }

    @Test
    fun rubySegmentsNoneForKanaChipOrEmptyReading() {
        assertEquals(listOf("では" to ""), ruby("では", "では"))
        // カタカナ表記 / ひらがな読みで同じ読みならルビなし
        assertEquals(listOf("カタカナ" to ""), ruby("カタカナ", "かたかな"))
        assertEquals(listOf("着物" to ""), ruby("着物", ""))
    }

    @Test
    fun layoutPlacesRubySegmentsOverTheirLabelRuns() {
        // 学校行った/がっこういった: 学校 max(20, 40×0.55=22)=22、行 max(10, 5.5)=10、った 20
        // 内容 52、チップ [6, 78)。セグメント left はチップ左端から（padding 10 込み）
        val laid = spec.layout(ChipStripData(listOf(item("学校行った", "がっこういった"))), measure)
        assertEquals(6f, laid.chips[0].left, 0.01f)
        assertEquals(78f, laid.chips[0].right, 0.01f)
        val segs = laid.segments[0]
        assertEquals(listOf("学校", "行", "った"), segs.map { it.label })
        assertEquals(listOf("がっこう", "い", ""), segs.map { it.reading })
        assertEquals(10f, segs[0].left, 0.01f); assertEquals(22f, segs[0].width, 0.01f)
        assertEquals(21f, segs[0].center, 0.01f) // がっこう の中央 = 学校 の中央
        assertEquals(32f, segs[1].left, 0.01f); assertEquals(10f, segs[1].width, 0.01f)
        assertEquals(37f, segs[1].center, 0.01f)
        assertEquals(42f, segs[2].left, 0.01f); assertEquals(20f, segs[2].width, 0.01f)
    }

    @Test
    fun layoutRubyWidensOnlyItsOwnSegment() {
        // お金/おかね: お 10、金 max(10, 20×0.55=11)=11 → チップ [6, 47)
        val a = spec.layout(ChipStripData(listOf(item("お金", "おかね"))), measure)
        assertEquals(47f, a.chips[0].right, 0.01f)
        assertEquals(10f, a.segments[0][0].left, 0.01f)
        assertEquals(10f, a.segments[0][0].width, 0.01f)
        assertEquals(20f, a.segments[0][1].left, 0.01f)
        assertEquals(11f, a.segments[0][1].width, 0.01f)
        // 食べる/たべる: 食 max(10, 5.5)=10、べる 20 → 表記幅のままチップ [6, 56)
        val b = spec.layout(ChipStripData(listOf(item("食べる", "たべる"))), measure)
        assertEquals(56f, b.chips[0].right, 0.01f)
        assertEquals(listOf("た", ""), b.segments[0].map { it.reading })
        // 駅/えき: セグメント幅は読み勝ちで 11
        val c = spec.layout(ChipStripData(listOf(item("駅", "えき"))), measure)
        assertEquals(11f, c.segments[0][0].width, 0.01f)
        // かなチップ: ルビなし 1 セグメント、表記幅のまま
        val d = spec.layout(ChipStripData(listOf(item("では", "では"))), measure)
        assertEquals(listOf(ChipStripLayout.Box(6f, 46f)), d.chips)
        assertEquals(1, d.segments[0].size)
        assertEquals("", d.segments[0][0].reading)
        assertEquals(20f, d.segments[0][0].width, 0.01f)
        // フォールバック: 全体 1 セグメント、幅は表記と読み全体の大きい方
        val e = spec.layout(ChipStripData(listOf(item("食べる", "のむ"))), measure)
        assertEquals(1, e.segments[0].size)
        assertEquals("のむ", e.segments[0][0].reading)
        assertEquals(30f, e.segments[0][0].width, 0.01f)
        assertEquals(56f, e.chips[0].right, 0.01f)
    }

}
