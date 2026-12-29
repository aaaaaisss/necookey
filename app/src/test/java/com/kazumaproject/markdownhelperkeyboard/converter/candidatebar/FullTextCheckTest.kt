package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hark案D「送信前の全文チェック」: 食い違い区間・lenient除外・マージン閾値・追跡（2026-12-29）。 */
class FullTextCheckTest {

    private fun words(wordReadings: String, outputs: String): List<ChipWord> {
        val rs = wordReadings.split('|')
        val os = outputs.split('|')
        require(rs.size == os.size)
        var p = 0
        return rs.zip(os).map { (r, o) -> ChipWord(p, p + r.length, o).also { p += r.length } }
    }

    // 読み16字: きかいをつかってしごとをすすめる
    // 分割確定: 「機会を使って」(きかいをつかって) + 「仕事を進める」(しごとをすすめる)
    // 全文変換1位: 機械|を|使って|仕事|を|進める
    private val chunks = listOf(
        FullTextCheck.Chunk("きかいをつかって", "機会を使って"),
        FullTextCheck.Chunk("しごとをすすめる", "仕事を進める"),
    )
    private val top = FullTextCheck.PoolPath(
        words("きかい|を|つかって|しごと|を|すすめる", "機械|を|使って|仕事|を|進める"),
        score = 10000,
    )
    // 現在の表記（機会）を持つ候補。コスト差が区間マージンになる。
    private fun currentPath(score: Int) = FullTextCheck.PoolPath(
        words("きかい|を|つかって|しごと|を|すすめる", "機会|を|使って|仕事|を|進める"),
        score = score,
    )

    @Test
    fun suggestsSpanWhenMarginPasses() {
        val s = FullTextCheck.compute(chunks, listOf(top, currentPath(11500)))
        assertEquals(1, s.size)
        // 区間は塊の境界にそろう（最初の塊全体が1区間）。
        assertEquals(0, s[0].start)
        assertEquals(8, s[0].end)
        assertEquals("機会を使って", s[0].currentSurface)
        assertEquals("機械を使って", s[0].proposedSurface)
        assertEquals(1500.0, s[0].margin, 0.0)
        assertEquals(0, s[0].surfaceStart)
        assertEquals(6, s[0].surfaceEnd)
    }

    @Test
    fun noSuggestionBelowMargin() {
        assertTrue(FullTextCheck.compute(chunks, listOf(top, currentPath(10999))).isEmpty())
        assertEquals(1, FullTextCheck.compute(chunks, listOf(top, currentPath(11000))).size)
    }

    @Test
    fun noSuggestionWhenCurrentSurfaceNotInPool() {
        // マージン不明は出さない（安全側）。
        assertTrue(FullTextCheck.compute(chunks, listOf(top)).isEmpty())
    }

    @Test
    fun variantOnlyDifferenceIsNotSuggested() {
        // 分かる/わかる は表記の揺れ（lenient相当）なので出さない。
        val variantChunks = listOf(
            FullTextCheck.Chunk("ことがわかるまえに", "事がわかる前に"),
            FullTextCheck.Chunk("でんわをしてほしい", "電話をしてほしい"),
        )
        val variantTop = FullTextCheck.PoolPath(
            words("こと|が|わかる|まえに|でんわ|を|して|ほしい", "事|が|分かる|前に|電話|を|して|ほしい"),
            score = 10000,
        )
        val variantCurrent = FullTextCheck.PoolPath(
            words("こと|が|わかる|まえに|でんわ|を|して|ほしい", "事|が|わかる|前に|電話|を|して|ほしい"),
            score = 20000,
        )
        assertTrue(
            FullTextCheck.compute(variantChunks, listOf(variantTop, variantCurrent)).isEmpty()
        )
    }

    @Test
    fun protectedChunkIsNotSuggested() {
        val s = FullTextCheck.compute(
            chunks, listOf(top, currentPath(20000)),
            protectedRanges = setOf(0 to 8),
        )
        assertTrue(s.isEmpty())
    }

    @Test
    fun shortOrSingleChunkIsNotChecked() {
        // 1塊だけ = 既に全文変換。短い読みも対象外。
        assertTrue(
            FullTextCheck.compute(
                listOf(FullTextCheck.Chunk("きかいをつかってしごとをすすめる", "機会を使って仕事を進める")),
                listOf(top, currentPath(20000)),
            ).isEmpty()
        )
        assertTrue(
            FullTextCheck.compute(
                listOf(
                    FullTextCheck.Chunk("きかいを", "機会を"),
                    FullTextCheck.Chunk("つかう", "使う"),
                ),
                listOf(top, currentPath(20000)),
            ).isEmpty()
        )
    }

    @Test
    fun trackerAccumulatesAndResetsAfterSentenceEnd() {
        val tracker = FullTextCheck.Tracker()
        tracker.noteCommit("きかいをつかって", "機会を使って")
        tracker.noteCommit("しごとをすすめる。", "仕事を進める。")
        assertEquals("きかいをつかってしごとをすすめる。", tracker.reading)
        assertEquals(2, tracker.chunkCount)
        // 次の文は積み直し。
        tracker.noteCommit("あしたは", "明日は")
        assertEquals("あしたは", tracker.reading)
        assertEquals(1, tracker.chunkCount)
    }

    @Test
    fun trackerRejectsNonKanaReading() {
        val tracker = FullTextCheck.Tracker()
        tracker.noteCommit("きかいをつかって", "機会を使って")
        tracker.noteCommit("abc", "abc")
        assertTrue(tracker.isEmpty)
    }

    @Test
    fun trackerReconcileDropsUntrackedPrefix() {
        val tracker = FullTextCheck.Tracker()
        tracker.noteCommit("きかいをつかって", "機会を使って")
        tracker.noteCommit("しごとをすすめる", "仕事を進める")
        // 間に追跡できない確定（記号等）が挟まった入力欄。
        tracker.reconcile("機会を使って、仕事を進める")
        assertEquals(1, tracker.chunkCount)
        assertEquals("仕事を進める", tracker.surface)
        // 全部合わなければ空。
        tracker.reconcile("別の文")
        assertTrue(tracker.isEmpty)
    }

    @Test
    fun trackerApplySuggestionKeepsChunks() {
        val tracker = FullTextCheck.Tracker()
        tracker.noteCommit("きかいをつかって", "機会を使って")
        tracker.noteCommit("しごとをすすめる", "仕事を進める")
        val s = FullTextCheck.compute(tracker.snapshot(), listOf(top, currentPath(11500)))
        tracker.applySuggestion(s[0])
        assertEquals("機械を使って仕事を進める", tracker.surface)
        assertEquals("きかいをつかってしごとをすすめる", tracker.reading)
        // 置換した区間は塊として残るので、残りの区間も再チェックできる。
        assertEquals(2, tracker.chunkCount)
    }
}
