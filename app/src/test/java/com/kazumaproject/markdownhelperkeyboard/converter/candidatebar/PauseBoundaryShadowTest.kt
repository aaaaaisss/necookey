package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hark案B（打鍵ポーズ×区切り境界）の影集計を合成データで確認する。
 * 実機ログ原文は使わない。読みは合成かなだけ。
 */
class PauseBoundaryShadowTest {

    /** [reading] を1文字ずつ、[gaps]（位置1..len-1 の間隔ms）で打つ。終了時刻を返す。 */
    private fun type(
        shadow: PauseBoundaryShadow,
        reading: String,
        gaps: List<Long>,
        startMs: Long,
    ): Long {
        var now = startMs
        shadow.noteReading(reading.substring(0, 1), now)
        for (i in 1 until reading.length) {
            now += gaps[i - 1]
            shadow.noteReading(reading.substring(0, i + 1), now)
        }
        return now
    }

    /** 間隔100ms×8で基準（p75=100）を作る。最初の文は採点されず基準作りだけ。 */
    private fun seeded(): Pair<PauseBoundaryShadow, Long> {
        val shadow = PauseBoundaryShadow(minBaseline = 8)
        val end = type(shadow, "あいうえおかきくけ", List(8) { 100L }, startMs = 0L)
        shadow.finish(9, setOf(4), route = "chip_commit")
        val s = shadow.summaryLines().joinToString("\n")
        assertTrue(s, s.contains("skipped_baseline=1"))
        assertTrue(s, s.contains("baseline_n=8"))
        assertTrue(s, s.contains("baseline_p75_ms=100"))
        assertTrue(s, s.contains("sentences=0"))
        return shadow to end + 10_000L
    }

    @Test
    fun longGapAtBoundaryBeatsChance() {
        val (shadow, start) = seeded()
        // 境界は位置4だけ。長い間（300ms）は位置2（非境界）と位置4（境界）。
        val gaps = listOf(100L, 300L, 100L, 300L, 100L, 100L, 100L, 100L)
        type(shadow, "さしすせそたちつて", gaps, start)
        shadow.finish(9, setOf(4), route = "chip_commit")
        val s = shadow.summaryLines().joinToString("\n")
        // match=1/2=0.500、chance=境界密度1/8=0.125、lift=4.000
        assertTrue(s, s.contains("sentences=1"))
        assertTrue(s, s.contains("known_gaps=8 boundary_gaps=1"))
        assertTrue(s, s.contains("long_gaps=2 long_at_boundary=1"))
        assertTrue(s, s.contains("match_rate=0.500 chance_rate=0.125 lift=4.000"))
        assertTrue(s, s.contains("lift_ge_1p5=true"))
        assertTrue(s, s.contains("boundary_long_rate=1.000"))
        assertTrue(s, s.contains("nonboundary_long_rate=0.143"))
        assertTrue(s, s.contains("pause_boundary_route[chip_commit]:"))
        // 読みそのものは集計に出ない。
        assertFalse(s, s.contains("さしすせそ"))
    }

    @Test
    fun longGapsOffBoundaryGiveLiftBelowOne() {
        val (shadow, start) = seeded()
        // 長い間は非境界の位置2・6だけ。境界は位置4。
        val gaps = listOf(100L, 300L, 100L, 100L, 100L, 300L, 100L, 100L)
        type(shadow, "さしすせそたちつて", gaps, start)
        shadow.finish(9, setOf(4), route = "enter/chip")
        val s = shadow.summaryLines().joinToString("\n")
        assertTrue(s, s.contains("match_rate=0.000 chance_rate=0.125 lift=0.000"))
        assertTrue(s, s.contains("lift_ge_1p5=false"))
        assertTrue(s, s.contains("pause_boundary_route[enter/chip]:"))
    }

    @Test
    fun baselineExcludesCurrentSentence() {
        val (shadow, start) = seeded()
        // 全ての間が基準p75=100を超える。当該文を基準に入れるとp75が上がってしまう。
        type(shadow, "さしすせそたちつて", List(8) { 1_000L }, start)
        shadow.finish(9, setOf(4), route = "chip_commit")
        val s = shadow.summaryLines().joinToString("\n")
        assertTrue(s, s.contains("long_gaps=8 long_at_boundary=1"))
        // 採点後に基準へ足される（8+8）。
        assertTrue(s, s.contains("baseline_n=16"))
    }

    @Test
    fun multiAppendAndEditedGapsAreUnknownNotCounted() {
        val (shadow, start) = seeded()
        // 1文字→3文字へ一度に増える（collectの飛ばし・複数かな入力）。
        shadow.noteReading("さ", start)
        shadow.noteReading("さしす", start + 500L)
        shadow.noteReading("さしすせ", start + 600L) // 位置3の間=100
        // 後退して打ち直し。打ち直しの長い間は修正時間として unknown。
        shadow.noteReading("さしす", start + 700L)
        shadow.noteReading("さしすせ", start + 5_000L)
        shadow.noteReading("さしすせそ", start + 5_100L) // 位置4の間=100
        shadow.finish(5, setOf(4), route = "chip_commit")
        val s = shadow.summaryLines().joinToString("\n")
        // 既知の間は位置4だけ（位置1・2は複数追加、位置3は打ち直し）。
        assertTrue(s, s.contains("known_gaps=1 boundary_gaps=1"))
        assertTrue(s, s.contains("long_gaps=0"))
        assertTrue(s, s.contains("multi_append_gaps=2"))
        assertTrue(s, s.contains("edited_gaps=1"))
    }

    @Test
    fun sameLengthReplacementKeepsPreviousGap() {
        val (shadow, start) = seeded()
        // か→が（濁点）の同長置換。位置1の間は置換前の300msのまま、
        // 位置2の間は置換時刻から測る。
        shadow.noteReading("さ", start)
        shadow.noteReading("さか", start + 300L)
        shadow.noteReading("さが", start + 400L)
        shadow.noteReading("さがき", start + 500L)
        shadow.finish(3, setOf(1), route = "chip_commit")
        val s = shadow.summaryLines().joinToString("\n")
        assertTrue(s, s.contains("known_gaps=2 boundary_gaps=1"))
        assertTrue(s, s.contains("long_gaps=1 long_at_boundary=1"))
        assertTrue(s, s.contains("replacements=1"))
    }

    @Test
    fun exclusionsAreCountedByReason() {
        val (shadow, start) = seeded()
        var now = start

        // 非接頭辞変化（カーソル移動・再変換等）は文ごと除外。
        now = type(shadow, "さしす", listOf(100L, 100L), now) + 1_000L
        shadow.noteReading("たちつ", now)
        shadow.finish(3, setOf(1), route = "chip_commit")

        // 境界不明（全体1区間フォールバック等）は no_boundaries。基準には足す。
        now = type(shadow, "さしすせ", listOf(100L, 100L, 100L), now + 1_000L) + 1_000L
        shadow.finish(4, null, route = "candidate_tap")

        // 確定経路を通らず空になった文。
        now = type(shadow, "さしす", listOf(100L, 100L), now + 1_000L) + 1_000L
        shadow.noteReading("", now)

        // 長さ不一致。
        now = type(shadow, "さしす", listOf(100L, 100L), now + 1_000L) + 1_000L
        shadow.finish(9, setOf(4), route = "chip_commit")

        // かな確定は照合せず、基準作りだけ。
        type(shadow, "さしすせ", listOf(100L, 100L, 100L), now + 1_000L)
        shadow.discard("kana", seedBaseline = true)

        val s = shadow.summaryLines().joinToString("\n")
        assertTrue(s, s.contains("sentences=0"))
        assertTrue(s, s.contains("dirty=1"))
        assertTrue(s, s.contains("no_boundaries=1"))
        assertTrue(s, s.contains("abandoned=1"))
        assertTrue(s, s.contains("length_mismatch=1"))
        assertTrue(s, s.contains("kana=1"))
        // 基準: 初期8 + no_boundaries3 + kana3（dirty/abandoned/不一致は足さない）。
        assertTrue(s, s.contains("baseline_n=14"))
    }

    @Test
    fun phase1DiagnosticsGateAndSummary() {
        Phase1Diagnostics.enabled = false
        Phase1Diagnostics.reset()
        // 既定オフ: 記録されない。
        Phase1Diagnostics.noteReadingForPauseBoundary("あ", 0L)
        Phase1Diagnostics.noteReadingForPauseBoundary("あい", 300L)
        Phase1Diagnostics.finishPauseBoundary(2, setOf(1), route = "chip_commit")
        assertTrue(
            Phase1Diagnostics.summary().contains("pause_boundary: baseline_n=0"),
        )

        Phase1Diagnostics.enabled = true
        try {
            // 基準作り: 間隔100ms×41（既定の最小基準40以上）。
            val seed = "あ".repeat(42)
            var now = 0L
            Phase1Diagnostics.noteReadingForPauseBoundary(seed.substring(0, 1), now)
            for (i in 1 until seed.length) {
                now += 100L
                Phase1Diagnostics.noteReadingForPauseBoundary(seed.substring(0, i + 1), now)
            }
            Phase1Diagnostics.finishPauseBoundary(seed.length, setOf(20), route = "chip_commit")

            // 採点: 境界位置4だけ長い間。
            val reading = "さしすせそたちつて"
            now += 10_000L
            Phase1Diagnostics.noteReadingForPauseBoundary(reading.substring(0, 1), now)
            val gaps = listOf(100L, 100L, 100L, 300L, 100L, 100L, 100L, 100L)
            for (i in 1 until reading.length) {
                now += gaps[i - 1]
                Phase1Diagnostics.noteReadingForPauseBoundary(reading.substring(0, i + 1), now)
            }
            Phase1Diagnostics.finishPauseBoundary(9, setOf(4), route = "chip_commit")

            val s = Phase1Diagnostics.summary()
            assertTrue(s, s.contains("pause_boundary: baseline_n=49"))
            assertTrue(s, s.contains("match_rate=1.000 chance_rate=0.125 lift=8.000"))
            assertTrue(s, s.contains("lift_ge_1p5=true"))
            assertFalse(s, s.contains("さしすせそ"))
        } finally {
            Phase1Diagnostics.enabled = false
            Phase1Diagnostics.reset()
        }
    }
}
