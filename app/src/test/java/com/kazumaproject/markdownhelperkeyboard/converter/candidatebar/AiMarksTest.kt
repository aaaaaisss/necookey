package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.s9.S9Engine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI（S9）の印: 読みでそろえる・自信のゲート・揺れ・守る語・チップへの写し方・1 タップで受け入れ（2026-12-15）。 */
class AiMarksTest {

    private fun words(wordReadings: String, outputs: String): List<ChipWord> {
        val rs = wordReadings.split('|')
        val os = outputs.split('|')
        require(rs.size == os.size)
        var p = 0
        return rs.zip(os).map { (r, o) -> ChipWord(p, p + r.length, o).also { p += r.length } }
    }

    private fun path(wr: String, out: String, splits: List<Int> = emptyList()): ChipPath {
        val w = words(wr, out)
        return ChipPath(w.joinToString("") { it.output }, w, splits)
    }

    // きかいをつかう: 古典 機会|を|使う、S9 機械|を|使う
    private val reading = "きかいをつかう"
    private val ours = words("きかい|を|つかう", "機会|を|使う")
    private val ai = AiTop(1200.0, words("きかい|を|つかう", "機械|を|使う"))

    @Test
    fun marksDifferingSpanWhenMarginPasses() {
        val m = AiMarks.compute(reading, ours, ai)
        assertEquals(listOf(AiMark(0, 3, "機械")), m)
    }

    @Test
    fun noMarkBelowMargin() {
        assertTrue(AiMarks.compute(reading, ours, ai.copy(margin = 499.0)).isEmpty())
        assertEquals(1, AiMarks.compute(reading, ours, ai.copy(margin = 500.0)).size)
    }

    @Test
    fun alignsOnCommonCutsWhenSegmentationDiffers() {
        // 古典 は|しる|ひと（走る人を はしる で 1 語にしない例）: S9 走る|人 → 共通の切れ目 0,3,5
        val r = "はしるひと"
        val o = words("は|しる|ひと", "葉|知る|人")
        val s = AiTop(900.0, words("はしる|ひと", "走る|人"))
        assertEquals(listOf(AiMark(0, 3, "走る")), AiMarks.compute(r, o, s))
    }

    @Test
    fun variantOnlyDifferencesAreNotMarked() {
        assertTrue(AiMarks.isVariant("分かる", "わかる"))
        assertTrue(AiMarks.isVariant("カバン", "かばん"))
        assertTrue(AiMarks.isVariant("三", "3"))
        assertTrue(AiMarks.isVariant("１", "1"))
        assertFalse(AiMarks.isVariant("機会", "機械"))
        val r = "わかる"
        assertTrue(AiMarks.compute(r, words("わかる", "分かる"), AiTop(5000.0, words("わかる", "わかる"))).isEmpty())
    }

    @Test
    fun protectedWordsAreNeverMarked() {
        val m = AiMarks.compute(reading, ours, ai) { it.output == "機会" }
        assertTrue(m.isEmpty())
    }

    @Test
    fun incompleteCoverageGivesNoMarks() {
        assertTrue(AiMarks.compute(reading, ours, AiTop(3000.0, words("きかい", "機械"))).isEmpty())
    }

    private fun state(): ChipBarState {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val whole = ChipConversion(reading, listOf(primary))
        val model = ChipBarModel(ChipConverter { r, _ -> if (r == reading) whole else ChipConversion.unconverted(r) })
        return model.initial(reading).copy(aiMarks = listOf(AiMark(0, 3, "機械")))
    }

    @Test
    fun chipGetsAiSurfaceAndMark() {
        val s = state()
        assertEquals(listOf("機会を", "使う"), s.chips.map { it.output })
        assertEquals("機械を", AiMarks.chipSurface(s, s.chips[0]))
        assertNull(AiMarks.chipSurface(s, s.chips[1]))
        val strip = ChipBarPresenter.strip(s)
        assertEquals(listOf(true, false), strip.items.map { it.marked })
        // 表記・確定は古典のまま
        assertEquals("機会を使う", s.text)
    }

    @Test
    fun aiSurfaceIsFirstCandidateAndTapAccepts() {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val whole = ChipConversion(reading, listOf(primary))
        val conv = ChipConverter { r, _ ->
            when (r) {
                reading -> whole
                "きかいを" -> ChipConversion(r, listOf(path("きかい|を", "機会|を"), path("きかい|を", "機械|を")))
                else -> ChipConversion.unconverted(r)
            }
        }
        val model = ChipBarModel(conv)
        val s = model.initial(reading).copy(aiMarks = listOf(AiMark(0, 3, "機械")))
        val row = model.lowerRow(s.copy(selected = 0)) as LowerRow.ChipCandidates
        assertEquals(listOf("機械を", "機会を"), row.candidates.take(2))
        assertTrue(model.hasAiMark(s, 0))
        val accepted = model.aiAccept(s, 0)
        assertNotNull(accepted)
        accepted!!
        assertEquals("機械を使う", accepted.text)
        assertEquals(0, accepted.selected)
        // 受け入れた後は印が消え、元の表記が 2 番目に残る（1 タップで戻せる）
        assertFalse(model.hasAiMark(accepted, 0))
        val row2 = model.lowerRow(accepted) as LowerRow.ChipCandidates
        assertEquals(listOf("機械を", "機会を"), row2.candidates.take(2))
        assertNull(model.aiAccept(s, 1))
    }

    @Test
    fun pickedChipLosesMark() {
        val s = state()
        val picked = s.copy(chips = s.chips.toMutableList().also { it[0] = it[0].copy(output = "きかいを", origin = Chip.Origin.PICKED) })
        assertNull(AiMarks.chipSurface(picked, picked.chips[0]))
    }

    @Test
    fun markCrossingChipBoundaryIsNotShown() {
        val s = state().copy(aiMarks = listOf(AiMark(0, 5, "機械をつ")))
        assertNull(AiMarks.chipSurface(s, s.chips[0]))
        assertNull(AiMarks.chipSurface(s, s.chips[1]))
        // 下段表記は出ないが、ドットは関係チップ全部に付く（監査S3）
        assertEquals(listOf(true, true), ChipBarPresenter.strip(s).items.map { it.marked })
    }

    @Test
    fun parsesNativeMarkString() {
        // 旧形式（区間 margin なし）: spanMargins は null のまま読める
        val top = S9Engine.parse("812.500\n3:機械\u001f4:を\u001f7:使う", 7)
        assertNotNull(top)
        assertEquals(812.5, top!!.margin, 1e-9)
        assertEquals(words("きかい|を|つかう", "機械|を|使う"), top.words)
        assertNull(top.spanMargins)
        assertNull(S9Engine.parse("1.0\n3:機械", 7))
        assertNull(S9Engine.parse("x\n7:機械を使う", 7))
    }

    @Test
    fun parsesNativeMarkStringWithSpanMargins() {
        // 新形式: 1 行目 "margin,区間margin,..."（語順）。1e9 は「違う経路なし」の番兵値
        val top = S9Engine.parse("812.500,900.250,1000000000.000,12.500\n3:機械\u001f4:を\u001f7:使う", 7)
        assertNotNull(top)
        assertEquals(812.5, top!!.margin, 1e-9)
        assertEquals(words("きかい|を|つかう", "機械|を|使う"), top.words)
        assertArrayEquals(doubleArrayOf(900.25, 1e9, 12.5), top.spanMargins!!, 1e-9)
        // 表記に ':' や ',' が入っても区間 margin の読みと衝突しない（1 行目は数字だけ）
        val colon = S9Engine.parse("600.000,700.000\n3:a:b,c", 3)
        assertNotNull(colon)
        assertEquals("a:b,c", colon!!.words[0].output)
        assertArrayEquals(doubleArrayOf(700.0), colon.spanMargins!!, 1e-9)
    }

    @Test
    fun badSpanMarginsFallBackToNullWithoutFailingWholeParse() {
        val body = "\n3:機械\u001f4:を\u001f7:使う"
        // 個数不一致（少ない・多い）・数でない・有限でない・空要素: 全体は読めて spanMargins だけ null
        for (header in listOf(
            "812.500,900.250",
            "812.500,900.250,1.0,2.0,3.0",
            "812.500,900.250,x,12.500",
            "812.500,900.250,NaN,12.500",
            "812.500,900.250,Infinity,12.500",
            "812.500,900.250,,12.500",
            "812.500,",
        )) {
            val top = S9Engine.parse(header + body, 7)
            assertNotNull(header, top)
            assertEquals(header, 812.5, top!!.margin, 1e-9)
            assertEquals(header, words("きかい|を|つかう", "機械|を|使う"), top.words)
            assertNull(header, top.spanMargins)
        }
    }

    // ---- 下段繰り上げ（印ゲート未満・判別器 p≥0.3。2026-12-29） ----

    private fun decision(
        start: Int,
        end: Int,
        surface: String,
        prob: Double,
        protected: Boolean = false,
    ) = S9Discriminator.ShadowDecision(
        start = start,
        end = end,
        classicalSurface = "機会",
        s9Surface = surface,
        prob = prob,
        protected = protected,
        decision = ProtectedSegments.decide(prob, protected),
    )

    @Test
    fun allDifferingSpansIgnoreMarginGateButNotVariants() {
        // margin 100 では印は付かないが、判別器の評価対象には入る
        val weak = ai.copy(margin = 100.0)
        assertTrue(AiMarks.compute(reading, ours, weak).isEmpty())
        assertEquals(listOf(AiMark(0, 3, "機械")), AiMarks.allDifferingSpans(reading, ours, weak))
        // 表記の揺れはゲートなしでも対象外
        val r = "わかる"
        assertTrue(
            AiMarks.allDifferingSpans(r, words("わかる", "分かる"), AiTop(0.0, words("わかる", "わかる"))).isEmpty()
        )
    }

    @Test
    fun suggestionsFromKeepsOnlyUnprotectedProbableNonMarks() {
        val marks = listOf(AiMark(0, 3, "機械"))
        val decisions = listOf(
            decision(0, 3, "機械", 0.9), // 既に印
            decision(4, 7, "使う", 0.3), // 境界値ちょうどは繰り上げる
            decision(4, 7, "使う", 0.29), // 印帯未満
            decision(4, 7, "使う", 0.9, protected = true), // 保護区間
            decision(4, 7, "使う", Double.NaN),
        )
        assertEquals(
            listOf(AiMark(4, 7, "使う", 0.3)),
            AiMarks.suggestionsFrom(decisions, marks),
        )
    }

    private fun suggestionModel(): Pair<ChipBarModel, ChipBarState> {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val whole = ChipConversion(reading, listOf(primary))
        val conv = ChipConverter { r, _ ->
            when (r) {
                reading -> whole
                // 機械を はチップ再変換の候補に無い（辞書の後ろにしか無い想定）
                "きかいを" -> ChipConversion(
                    r,
                    listOf(
                        path("きかい|を", "機会|を"),
                        path("きかい|を", "帰還|を"),
                        path("きかい|を", "器械|を"),
                    ),
                )
                else -> ChipConversion.unconverted(r)
            }
        }
        val model = ChipBarModel(conv, exactWords = { r ->
            if (r == "きかいを") listOf("帰還を", "機械を") else emptyList()
        })
        val s = model.initial(reading).copy(aiSuggestions = listOf(AiMark(0, 3, "機械", 0.4)))
        return model to s
    }

    @Test
    fun suggestionIsSecondCandidateWithoutMarkOrAccept() {
        val (model, s) = suggestionModel()
        // 点は付かず、タップ受け入れもできない。表記・確定は古典のまま
        assertEquals(listOf(false, false), ChipBarPresenter.strip(s).items.map { it.marked })
        assertFalse(model.hasAiMark(s, 0))
        assertNull(model.aiAccept(s, 0))
        assertEquals("機会を使う", s.text)
        val row = model.lowerRow(s.copy(selected = 0)) as LowerRow.ChipCandidates
        // 今の表記が1番目、S9の表記が2番目。辞書の後ろからは消える（重複しない）
        assertEquals(listOf("機会を", "機械を", "帰還を", "器械を"), row.candidates)
        assertTrue("機械を" !in row.dictionary)
        // 表示でも先頭2つはそのまま（戻すはその後ろ）
        val shown = ChipBarPresenter.lowerRow(s.copy(selected = 0), row, emptyList(), undo = true)
        assertEquals(listOf("機会を", "機械を", "戻す"), shown.take(3).map { it.string })
    }

    @Test
    fun suggestionDoesNotDropPreviouslyShownCandidates() {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val whole = ChipConversion(reading, listOf(primary))
        val many = (1..12).map { path("きかい|を", "候補${it}|を") }
        val conv = ChipConverter { r, _ ->
            when (r) {
                reading -> whole
                "きかいを" -> ChipConversion(r, listOf(path("きかい|を", "機会|を")) + many)
                else -> ChipConversion.unconverted(r)
            }
        }
        val model = ChipBarModel(conv)
        val base = model.initial(reading).copy(selected = 0)
        val before = (model.lowerRow(base) as LowerRow.ChipCandidates).candidates
        val withSuggestion = base.copy(aiSuggestions = listOf(AiMark(0, 3, "機械", 0.4)))
        val after = (model.lowerRow(withSuggestion) as LowerRow.ChipCandidates).candidates
        // 2番目に割り込むだけで、前に出ていた候補は全部残る（上限を1つ広げる）
        assertEquals(before.size + 1, after.size)
        assertEquals(before, after.filter { it != "機械を" })
        assertEquals("機械を", after[1])
    }

    @Test
    fun markWinsOverSuggestionInSameChip() {
        val (model, s0) = suggestionModel()
        val s = s0.copy(aiMarks = listOf(AiMark(0, 3, "機械")))
        val row = model.lowerRow(s.copy(selected = 0)) as LowerRow.ChipCandidates
        // 印の表記が1番目・今の表記が2番目（従来どおり）。繰り上げ分は重ねない
        assertEquals(listOf("機械を", "機会を"), row.candidates.take(2))
    }

    @Test
    fun classicalSurfaceStaysReachableAfterSuggestion() {
        val primary = path("きかい|を|つかう", "機会|を|使う", listOf(4))
        val classical = path("きかい|を|つかう", "帰還|を|使う")
        val whole = ChipConversion(reading, listOf(primary), classical = classical)
        val conv = ChipConverter { r, _ -> if (r == reading) whole else ChipConversion.unconverted(r) }
        val model = ChipBarModel(conv)
        val s = model.initial(reading).copy(
            selected = 0,
            aiSuggestions = listOf(AiMark(0, 3, "機械", 0.4)),
        )
        val row = model.lowerRow(s) as LowerRow.ChipCandidates
        // 今の表記 → S9 → 替える前の表記（戻し先は候補に残る）
        assertEquals(listOf("機会を", "機械を", "帰還を"), row.candidates.take(3))
    }

    @Test
    fun pickedChipLosesSuggestion() {
        val (_, s) = suggestionModel()
        val picked = s.copy(
            chips = s.chips.toMutableList().also {
                it[0] = it[0].copy(output = "きかいを", origin = Chip.Origin.PICKED)
            },
        )
        assertNull(AiMarks.suggestionSurface(picked, picked.chips[0]))
    }

    @Test
    fun resizedChipKeepsSuggestionButNoMark() {
        val (_, s) = suggestionModel()
        // 区切りを直して食い違い範囲（0..3）そのものになったチップ。
        // 再変換結果が古典側でも、S9表記は下段2番目に出る。印（点・受け入れ）は付かない。
        val resized = s.copy(
            chips = listOf(
                Chip(0, 3, "機会", Chip.Origin.RESIZED),
                Chip(3, 4, "を"),
                Chip(4, 7, "使う"),
            ),
        )
        assertEquals("機械", AiMarks.suggestionSurface(resized, resized.chips[0]))
        assertNull(AiMarks.chipSurface(resized, resized.chips[0]))
        // 範囲が合わない区切り直しでは作らない（表記の切り貼りをしない）。
        val shifted = s.copy(
            chips = listOf(
                Chip(0, 4, "機会を", Chip.Origin.RESIZED),
                Chip(4, 7, "使う"),
            ),
        )
        // 1位経路の同じ範囲の表記のままなら、食い違いを差し替えた形で出る。
        assertEquals("機械を", AiMarks.suggestionSurface(shifted, shifted.chips[0]))
        val changed = shifted.copy(
            chips = listOf(Chip(0, 4, "きかいを", Chip.Origin.RESIZED), Chip(4, 7, "使う")),
        )
        assertNull(AiMarks.suggestionSurface(changed, changed.chips[0]))
    }

    @Test
    fun spanMarginsDoNotLoosenWholeMarginGate() {
        // 安全側設計: 区間 margin があっても文全体ゲートは外れない（AiMarks.compute のコメント参照）。
        // 文全体 300 < 500 なら、食い違う区間の margin が大きくても印は増えない
        val rescued = ai.copy(margin = 300.0, spanMargins = doubleArrayOf(5000.0, 5000.0, 5000.0))
        assertTrue(AiMarks.compute(reading, ours, rescued).isEmpty())
        // 文全体が通っても、食い違う区間の margin が小さければ印なし（両ゲート併用）
        val weakSpan = ai.copy(margin = 1200.0, spanMargins = doubleArrayOf(100.0, 5000.0, 5000.0))
        assertTrue(AiMarks.compute(reading, ours, weakSpan).isEmpty())
        // 両方通れば従来通り印が付く
        val strong = ai.copy(margin = 1200.0, spanMargins = doubleArrayOf(900.0, 5000.0, 5000.0))
        assertEquals(listOf(AiMark(0, 3, "機械")), AiMarks.compute(reading, ours, strong))
    }
}
