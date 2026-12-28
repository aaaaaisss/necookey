package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredScreenContextTest {
    @Test
    fun uiDroppedAndSideInferredFromPosition() {
        val nodes = listOf(
            ScreenNodeFilter.Node("コピー", clickable = true, left = 0, top = 0, right = 200, bottom = 60),
            ScreenNodeFilter.Node("川の向こうへ行きたい。", left = 20, top = 100, right = 420, bottom = 180),
            ScreenNodeFilter.Node("わかった、明日行くね。", left = 580, top = 220, right = 980, bottom = 300),
            ScreenNodeFilter.Node("全幅の本文です。これは左右では決められません。", left = 0, top = 340, right = 1000, bottom = 420),
        )
        val snaps = StructuredScreenContext.fromNodes(nodes, screenWidth = 1000, now = 1000L)
        assertEquals(3, snaps.size)
        assertEquals(ScreenSide.PARTNER, snaps[0].side)
        assertEquals(ScreenSide.SELF, snaps[1].side)
        assertEquals(ScreenSide.UNKNOWN, snaps[2].side)
        assertEquals(ScreenRole.MESSAGE, snaps[0].role)
    }

    @Test
    fun expressionBankKeepsPartnerNotationAndSingleKanji() {
        val bank = ExpressionBank.fromTexts(listOf("学校いった？", "橋を渡った"), ExpressionSource.PARTNER, now = 0L)
        assertTrue(bank.feature("いった", 0L) > 0.0)
        assertTrue(bank.feature("学校いった", 0L) > 0.0)
        assertTrue(bank.feature("橋", 0L) > 0.0)
        assertEquals(0.0, bank.feature("箸", 0L), 1e-9)
        // 期限切れは効かない
        assertEquals(0.0, bank.feature("橋", ExpressionBank.TTL_MS + 1), 1e-9)
    }

    @Test
    fun expressionBankDropsOkuriganaFragments() {
        val bank = ExpressionBank.fromTexts(
            listOf("見ている", "料理美味しかった", "学校いったから", "それかわいいね"),
            ExpressionSource.PARTNER, now = 0L,
        )
        assertTrue(bank.feature("いった", 0L) > 0.0)
        assertTrue(bank.feature("かわいい", 0L) > 0.0)
        // 送り仮名・助動詞の断片は表現にしない
        assertEquals(0.0, bank.feature("ている", 0L), 1e-9)
        assertEquals(0.0, bank.feature("しかった", 0L), 1e-9)
        assertEquals(0.0, bank.feature("かわいいね", 0L), 1e-9)
    }

    @Test
    fun candidateFeatureMatchesAcrossTokenSplit() {
        val bank = ExpressionBank.fromTexts(listOf("学校いった？"), ExpressionSource.PARTNER, now = 0L)
        // 候補の分割が 学校/いっ/た でも表現 いった に当たる
        val f = bank.candidateFeature(listOf("学校", "いっ", "た"), now = 0L)
        assertTrue(f > bank.candidateFeature(listOf("学校", "行っ", "た"), now = 0L))
    }

    @Test
    fun qualityCountsPartnerAndUiNoise() {
        val nodes = listOf(
            ScreenNodeFilter.Node("コピー", clickable = true, left = 0, top = 0, right = 200, bottom = 60),
            ScreenNodeFilter.Node("川の向こうへ行きたい。", left = 20, top = 100, right = 420, bottom = 180),
            ScreenNodeFilter.Node("わかった、明日行くね。", left = 580, top = 220, right = 980, bottom = 300),
        )
        val snaps = StructuredScreenContext.fromNodes(nodes, screenWidth = 1000, now = 1000L)
        val q = StructuredScreenContext.quality(snaps, droppedUiNodes = 1)
        assertEquals(1, q.partnerNodes)
        assertEquals(1, q.selfNodes)
        assertTrue(q.hasPartner)
        assertTrue(q.uiNoiseRatio > 0.0)
        assertTrue(q.sentenceLikeRatio > 0.0)
    }

    @Test
    fun candidateFeatureIsCapped() {
        val bank = ExpressionBank.fromTexts(listOf("県庁所在地"), ExpressionSource.PARTNER, now = 0L)
        val f = bank.candidateFeature(listOf("県庁", "所在地", "県庁所在地"), now = 0L)
        assertTrue(f <= ExpressionBank.CAP)
    }
}

class NotationLayerTest {
    @Test
    fun partnerNotationWinsOverGeneral() {
        val variants = listOf(
            NotationLayer.Variant("学校行った", "go-school", generalPriority = 1.0),
            NotationLayer.Variant("学校いった", "go-school", generalPriority = 0.0),
        )
        assertEquals("学校いった", NotationLayer.choose("go-school", variants, partnerSurface = "学校いった")!!.surface)
        assertEquals("学校行った", NotationLayer.choose("go-school", variants)!!.surface)
    }

    @Test
    fun userDictionaryWinsOverPartner() {
        val variants = listOf(
            NotationLayer.Variant("学校行った", "go-school", userDictionary = true),
            NotationLayer.Variant("学校いった", "go-school"),
        )
        assertEquals("学校行った", NotationLayer.choose("go-school", variants, partnerSurface = "学校いった")!!.surface)
    }
}

class SegmentCandidatesTest {
    @Test
    fun aggregatesSpansAndMargins() {
        val segs = listOf(
            listOf(
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(0, 2, "橋"),
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(2, 4, "渡る"),
            ),
            listOf(
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(0, 2, "箸"),
                com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment(2, 4, "渡る"),
            ),
        )
        val bank = ExpressionBank.fromTexts(listOf("橋を渡った"), ExpressionSource.PARTNER, now = 0L)
        val records = SegmentCandidates.aggregate(
            input = "はしわたる",
            pool = listOf("橋渡る", "箸渡る"),
            segments = segs,
            scores = doubleArrayOf(2.0, 1.0),
            latticeCosts = listOf(1000, 1200),
            candidateTypes = listOf(1, 1),
            expressionBank = bank,
            now = 0L,
        )
        val bridge = records.first { it.surface == "橋" }
        assertEquals(1.0, bridge.marginVsRival!!, 1e-9)
        assertTrue("expression_bank" in bridge.sources)
        assertTrue(bridge.expressionFeature > 0.0)
    }
}

class NotationBundleTest {
    @Test
    fun bundlesNotationButNotHomophones() {
        assertTrue(NotationLayer.sameMeaningNotation("ねてた", "寝てた", "ねてた"))
        assertTrue(NotationLayer.sameMeaningNotation("いった", "行った", "いった"))
        assertTrue(NotationLayer.sameMeaningNotation("おこなう", "行なう", "行う"))
        // 漢字同士の同音異義・活用語尾脱落・活用違いは束ねない
        assertTrue(!NotationLayer.sameMeaningNotation("はし", "橋", "箸"))
        assertTrue(!NotationLayer.sameMeaningNotation("ひかる", "光る", "光"))
        assertTrue(!NotationLayer.sameMeaningNotation("たべた", "食べた", "食べて"))
    }

    @Test
    fun alignToPartnerKanaNotation() {
        val words = listOf(ChipWord(0, 4, "学校"), ChipWord(4, 6, "行っ"), ChipWord(6, 7, "た"))
        val aligned = NotationLayer.alignToPartner(
            reading = "がっこういった",
            words = words,
            records = emptyList(),
            partnerTexts = listOf("学校いった？"),
        )
        assertEquals("学校いった", aligned)
        // 相手表記が無ければ無変更
        assertEquals(
            "学校行った",
            NotationLayer.alignToPartner("がっこういった", words, emptyList(), listOf("明日行くね")),
        )
        // 後ろに接続が続いても語として拾う（学校いったから）
        assertEquals(
            "学校いった",
            NotationLayer.alignToPartner("がっこういった", words, emptyList(), listOf("学校いったから帰る")),
        )
        // 語の途中（いったい）では拾わない
        assertEquals(
            "学校行った",
            NotationLayer.alignToPartner("がっこういった", words, emptyList(), listOf("いったい何なの")),
        )
    }

    @Test
    fun pauseShadowOffByDefault() {
        assertTrue(!SumireLmGate.pauseShadowEnabled)
        assertTrue(!NotationLayer.shadowEnabled)
        assertEquals(SumireLmGate.POOL_SIZE, SumireLmGate.pausePoolSize)
        assertEquals(SumireLmGate.poolSize, SumireLmGate.poolSizeFor(paused = false))
    }
}
