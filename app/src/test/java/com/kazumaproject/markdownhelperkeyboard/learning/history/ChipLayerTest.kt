package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2027-01-02 設計変更: チップ単位の学習・末尾予測・後続影計測・区切り一般化。 */
class ChipLayerTest {
    private val t0 = 1_700_000_000_000L
    private val day = 86_400_000L

    private fun segs(readings: String, surfaces: String): List<Seg> {
        val rs = readings.split('|')
        val os = surfaces.split('|')
        require(rs.size == os.size)
        var p = 0
        return rs.zip(os).map { (r, o) -> Seg(p, p + r.length, o).also { p += r.length } }
    }

    @Test
    fun chipLayerPredictsWholeChipNotFragment() {
        val h = UserHistory()
        val committed = segs("わたし|は|がっこう|に|いった", "私|は|学校|に|行った")
        h.learn("わたしはがっこうにいった", committed, committed, t0)
        // 「わた」で出すのは「私」だけ。「私は」は出さない。
        val list = h.chipPredictions("わた", now = t0 + day)
        assertEquals(listOf("私"), list.map { it.surface })
        assertTrue(list.first().fromChipLayer)
    }

    @Test
    fun tailPredictionCompletesMidSentenceChip() {
        val h = UserHistory()
        val committed = segs("こないだ|すーぱー|に|いった", "この間|スーパー|に|行った")
        h.learn("こないだすーぱーにいった", committed, committed, t0)
        // 手前に文章があっても、末尾「すー」から「スーパー」を完成させる。
        val reading = "こないだすー"
        val tail = h.tailChipPredictions(reading, prevOf = { null }, now = t0 + day)
        assertTrue(tail.any { it.second.surface == "スーパー" && it.first == 4 })
    }

    @Test
    fun halfwidthAndPunctuationChipsAreNotLearned() {
        val h = UserHistory()
        val committed = segs("すーぱー|、|ｽｰﾊﾟｰ", "スーパー|、|ｽｰﾊﾟｰ")
        h.learn("すーぱー、ｽｰﾊﾟｰ", committed, committed, t0)
        // 半角カナのチップは予測に出ない。
        assertTrue(h.chipPredictions("ｽ", now = t0 + day).none { it.surface == "ｽｰﾊﾟｰ" })
        // 保存・復元してもチップ層が残る。
        val h2 = UserHistory()
        h2.loadFrom(h.serialize())
        assertTrue(h2.chipPredictions("すー", now = t0 + day).any { it.surface == "スーパー" })
    }

    @Test
    fun successorShadowCountsParticleAndContentSeparately() {
        val h = UserHistory()
        val committed = segs("わたし|は|がっこう|に|いった", "私|は|学校|に|行った")
        repeat(3) { h.learn("わたしはがっこうにいった", committed, committed, t0 + it) }
        // 学習済みの遷移なら影計測で当たる（助詞「は」「に」と内容語「学校」「行った」）。
        val shadow = h.successorShadow(committed, "わたしはがっこうにいった", t0 + day)
        assertEquals(4, shadow.total)
        assertEquals(4, shadow.hit)
        assertEquals(2, shadow.particleTotal)
        assertEquals(2, shadow.particleHit)
        assertEquals(2, shadow.contentTotal)
        assertEquals(2, shadow.contentHit)
        // 覚えていない遷移は当たらない。
        val other = segs("わたし|が|かいしゃ|へ|いった", "私|が|会社|へ|行った")
        val miss = h.successorShadow(other, "わたしがかいしゃへいった", t0 + day)
        assertEquals(0, miss.hit)
    }

    @Test
    fun embeddedBoundaryIsAppliedInsideOneSegment() {
        val h = UserHistory()
        // s|9 を結合して確定。
        h.learn("s9", listOf(Seg(0, 1, "s"), Seg(1, 2, "9")), listOf(Seg(0, 2, "s9")), t0)
        // 別の文で「s9は」が 1 区間になっていても、s9 を切り出す。
        val refined = h.refineBoundaries("s9は", listOf(Seg(0, 3, "s9は")))
        assertEquals(listOf(Seg(0, 2, "s9"), Seg(2, 3, "は")), refined?.segs)
        assertTrue(refined!!.addCuts.containsAll(setOf(0, 2)))
        // 「はs9」が 1 区間でも同じ。
        val refined2 = h.refineBoundaries("はs9", listOf(Seg(0, 3, "はs9")))
        assertEquals(listOf(Seg(0, 1, "は"), Seg(1, 3, "s9")), refined2?.segs)
    }

    @Test
    fun boundaryLearnedEvenWhenSurfaceAlsoChanged() {
        val h = UserHistory()
        // 結合と同時に表記も変わった（s|9 → S9）場合も区切りを覚える。
        h.learn("s9", listOf(Seg(0, 1, "s"), Seg(1, 2, "9")), listOf(Seg(0, 2, "S9")), t0)
        val shown = listOf(Seg(0, 1, "s"), Seg(1, 2, "9"))
        assertEquals(listOf(Seg(0, 2, "s9")), h.refineBoundaries("s9", shown)?.segs)
    }

    @Test
    fun correctedChipLeavesChipLayer() {
        val h = UserHistory()
        val wrong = segs("かがく|の|じっけん", "科学|の|実験")
        val right = segs("かがく|の|じっけん", "化学|の|実験")
        h.learn("かがくのじっけん", wrong, wrong, t0)
        h.learn("かがくのじっけん", wrong, right, t0 + day)
        val list = h.chipPredictions("かが", now = t0 + 2 * day)
        assertTrue(list.none { it.surface == "科学" })
        assertTrue(list.any { it.surface == "化学" })
        // 取り消しでチップ層も戻る。
        h.revertLast()
        assertTrue(h.chipPredictions("かが", now = t0 + 2 * day).any { it.surface == "科学" })
    }

    @Test
    fun forgetRemovesChipAndTransitions() {
        val h = UserHistory()
        val committed = segs("わたし|は|がっこう", "私|は|学校")
        h.learn("わたしはがっこう", committed, committed, t0)
        h.forget("がっこう", "学校")
        assertTrue(h.chipPredictions("がっ", now = t0 + day).none { it.surface == "学校" })
        val shadow = h.successorShadow(committed, "わたしはがっこう", t0 + day)
        assertEquals(1, shadow.hit) // 私→は だけ当たる
        assertNull(h.refineBoundaries("x", listOf(Seg(0, 1, "x"))))
    }
}
