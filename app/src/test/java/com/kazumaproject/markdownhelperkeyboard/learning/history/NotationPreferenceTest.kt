package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.NotationLayer
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Cand
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 表記好み学習の修正（2026-12-28）: 明示修正2回以上・読み3字以上なら
 * 文脈が変わっても半減期30日で効き、競合は回数比で見る。既定オフ。
 * 型だけ使う（個人情報ログ原文は使わない）。
 */
class NotationPreferenceTest {
    private val t0 = 1_700_000_000_000L
    private val day = 86_400_000L

    private fun segs(readings: String, surfaces: String): List<Seg> {
        val rs = readings.split('|')
        val os = surfaces.split('|')
        var p = 0
        return rs.zip(os).map { (r, o) -> Seg(p, p + r.length, o).also { p += r.length } }
    }

    /** 読み4字の表記好みを単独で2回直して覚える。 */
    private fun learnedTwice(): UserHistory {
        val h = UserHistory()
        repeat(2) { i ->
            h.learn(
                "わらわら",
                segs("わらわら", "わらわら"),
                segs("わらわら", "笑笑"),
                t0 + i * 1000,
            )
        }
        return h
    }

    private fun rewriteInSentence(h: UserHistory, now: Long): String? {
        val reading = "それわらわらだね"
        val top = Cand("それわらわらだね", segs("それ|わらわら|だね", "それ|わらわら|だね"))
        return h.rewrite(reading, listOf(top), now)?.surface
    }

    @Test
    fun offByDefaultDoesNotApplyAfter30Minutes() {
        UserHistory.notationPreferenceEnabled = false
        val h = learnedTwice()
        assertNull(rewriteInSentence(h, t0 + day))
    }

    @Test
    fun onAppliesInSentenceAfterOneDayAndDecays() {
        UserHistory.notationPreferenceEnabled = true
        try {
            val h = learnedTwice()
            assertEquals("それ笑笑だね", rewriteInSentence(h, t0 + day))
            assertEquals("それ笑笑だね", rewriteInSentence(h, t0 + 30 * day))
            // 明示対と傾向の供給
            assertTrue(h.explicitNotationPairs().any { it.first == "わらわら" && it.second == "笑笑" && it.third >= 2 })
            assertTrue(h.ownTendency("わらわら", "笑笑") > 0.5)
            assertTrue(
                NotationLayer.sameMeaningNotation(
                    "わらわら", "わらわら", "笑笑",
                    h.explicitNotationPairs().map { it.first to it.second }.toSet(),
                )
            )
        } finally {
            UserHistory.notationPreferenceEnabled = false
        }
    }

    @Test
    fun conflictByRatioNotPermanent() {
        UserHistory.notationPreferenceEnabled = true
        try {
            val h = learnedTwice()
            // 既定表記のまま1回確定（競合1 < 明示2）では止まらない
            h.learn(
                "それわらわらだね",
                segs("それ|わらわら|だね", "それ|わらわら|だね"),
                segs("それ|わらわら|だね", "それ|わらわら|だね"),
                t0 + 2000,
            )
            // 同じ文脈での既定確定は文脈証拠として勝つが、別の文脈では止まらない
            val other = Cand("あれわらわらだよ", segs("あれ|わらわら|だよ", "あれ|わらわら|だよ"))
            assertEquals("あれ笑笑だよ", h.rewrite("あれわらわらだよ", listOf(other), t0 + day)?.surface)
            // 競合が明示回数以上になったら止まる
            h.learn(
                "それわらわらだね",
                segs("それ|わらわら|だね", "それ|わらわら|だね"),
                segs("それ|わらわら|だね", "それ|わらわら|だね"),
                t0 + 3000,
            )
            val other2 = Cand("あれわらわらだよ", segs("あれ|わらわら|だよ", "あれ|わらわら|だよ"))
            assertNull(h.rewrite("あれわらわらだよ", listOf(other2), t0 + day))
        } finally {
            UserHistory.notationPreferenceEnabled = false
        }
    }

    @Test
    fun serializeRoundTripKeepsAcceptedCounts() {
        val h = learnedTwice()
        val h2 = UserHistory()
        h2.loadFrom(h.serialize())
        assertEquals(h.explicitNotationPairs(), h2.explicitNotationPairs())
        assertEquals(h.ownTendency("わらわら", "笑笑"), h2.ownTendency("わらわら", "笑笑"), 1e-9)
    }
}
