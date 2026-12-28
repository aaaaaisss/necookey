package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class S9DiscriminatorTest {
    @After fun tearDown() {
        S9Discriminator.shadowEnabled = false
        S9Discriminator.shadowSink = null
    }

    @Test fun probIsInRangeAndMarginHelps() {
        val low = S9Discriminator.prob(
            S9Discriminator.features("半身", "阪神", 0.0, null, null, inScreen = false, hasContext = false, posRatio = 0.0, readingLength = 8)
        )
        val high = S9Discriminator.prob(
            S9Discriminator.features("半身", "阪神", 5000.0, null, null, inScreen = true, hasContext = true, posRatio = 0.0, readingLength = 8)
        )
        assertTrue(low in 0.0..1.0 && high in 0.0..1.0)
        assertTrue("文脈＋高マージンで確率が上がる: $low -> $high", high > low)
    }

    @Test fun shadowOffByDefaultAndProtectedKeepsClassical() {
        val words = listOf(ChipWord(0, 4, "半身"), ChipWord(4, 6, "勝った"))
        val ai = AiTop(5000.0, listOf(ChipWord(0, 4, "阪神"), ChipWord(4, 6, "勝った")))
        val marks = listOf(AiMark(0, 4, "阪神"))
        // 既定オフ: 計算しない
        assertTrue(
            S9Discriminator.shadowEvaluate("はんしんかった", words, marks, ai, emptySet()).isEmpty()
        )
        S9Discriminator.shadowEnabled = true
        val unprotected = S9Discriminator.shadowEvaluate(
            "はんしんかった", words, marks, ai, emptySet(), hasContext = true,
        )
        assertEquals(1, unprotected.size)
        // 保護範囲（学習・辞書・確定由来）では自動採用に倒れない
        val protected = S9Discriminator.shadowEvaluate(
            "はんしんかった", words, marks, ai, setOf(0 to 4), hasContext = true,
        )
        assertEquals(ProtectedSegments.Decision.KEEP_CLASSICAL, protected.single().decision)
        assertTrue(protected.single().protected)
    }

    @Test fun segmentRecordsFeedFeaturesWithSurfaceFallback() {
        S9Discriminator.shadowEnabled = true
        val words = listOf(ChipWord(0, 4, "半身"), ChipWord(4, 6, "勝った"))
        val ai = AiTop(5000.0, listOf(ChipWord(0, 4, "阪神"), ChipWord(4, 6, "勝った")))
        val marks = listOf(AiMark(0, 4, "阪神"))
        // 古典側は読み範囲×表記の完全一致、S9側は範囲がずれた表記一致のみ
        // （オフライン学習の表記キー照合と同じ分布にするためのフォールバック）
        val records = listOf(
            SegmentCandidateRecord(0, 4, "はんしん", "半身", setOf("lattice"), 3, 1.0, 0, 1, 0.0, 0.5),
            SegmentCandidateRecord(0, 2, "はん", "阪神", setOf("lattice"), 10, 2.0, 0, 1, 0.0, -0.5),
        )
        val withRecords = S9Discriminator.shadowEvaluate(
            "はんしんかった", words, marks, ai, emptySet(),
            segmentRecords = records, hasContext = true,
        ).single()
        assertTrue(withRecords.classicalRecordKnown)
        assertTrue(withRecords.s9RecordKnown)
        val without = S9Discriminator.shadowEvaluate(
            "はんしんかった", words, marks, ai, emptySet(), hasContext = true,
        ).single()
        assertTrue(!without.classicalRecordKnown && !without.s9RecordKnown)
        // 実データ素性（score差・rank・マージン）が確率に効いている
        assertTrue(withRecords.prob != without.prob)
        // 読みが違う記録は渡さない（古い記録で素性を汚さない）
        assertTrue(SumireLmGate.segmentRecordsFor("ぜんぜんちがうよみ").isEmpty())
    }

    @Test fun candidateTypeSourcesProtect() {
        val record = SegmentCandidateRecord(
            inputStart = 0, inputEnd = 4, reading = "はんしん", surface = "半身",
            sources = setOf("lattice", "user_dictionary"), bestPoolRank = 0,
            bestScore = 0.0, latticeCost = 0, candidateType = 2,
            expressionFeature = 0.0, marginVsRival = 1.0,
        )
        assertTrue(ProtectedSegments.isProtected(record))
    }
}
