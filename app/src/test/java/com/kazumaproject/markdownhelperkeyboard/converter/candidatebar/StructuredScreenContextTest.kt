package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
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
        // 右寄り吹き出しがあるチャット画面では全幅の左寄り本文は相手（弱い推定、2026-12-28）
        assertEquals(ScreenSide.PARTNER, snaps[2].side)
        assertTrue(snaps[2].sideConfidence < 0.65)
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
    fun charCapKeepsNewestMessages() {
        // 長い画面では一番下の新着を残す（前は上から詰めて新着が落ちていた、2026-12-29）。
        val nodes = listOf(
            ScreenNodeFilter.Node("あしたの朝に学校へ行きます。", left = 20, top = 100, right = 420, bottom = 180),
            ScreenNodeFilter.Node("きのうの夜に家へ帰りました。", left = 20, top = 220, right = 420, bottom = 300),
            ScreenNodeFilter.Node("ねむいからもう寝るね。", left = 20, top = 340, right = 420, bottom = 420),
        )
        val snaps = StructuredScreenContext.analyze(
            nodes, screenWidth = 1000, screenHeight = 2000, now = 0L, maxChars = 30,
        ).snapshots
        assertEquals(listOf("きのうの夜に家へ帰りました。", "ねむいからもう寝るね。"), snaps.map { it.text })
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
    fun alignToPartnerTwoCharKanaVerbInflected() {
        // 相手「後でもちつく」（2字の つく）→ 自分「ついたら見せて」。
        // 従来は3字以上・完全一致だけだったので影でも拾えなかった（2026-12-29）。
        val words = listOf(
            ChipWord(0, 2, "着い"), ChipWord(2, 4, "たら"),
            ChipWord(4, 6, "見せ"), ChipWord(6, 7, "て"),
        )
        assertEquals(
            "ついたら見せて",
            NotationLayer.alignToPartner("ついたらみせて", words, emptyList(), listOf("後でもちつく")),
        )
        // 相手が漢字で書いていたらかなに寄せない
        assertEquals(
            "着いたら見せて",
            NotationLayer.alignToPartner("ついたらみせて", words, emptyList(), listOf("後で餅搗く")),
        )
        // 相手文にその語が無ければ無変更（全部かな化しない）
        assertEquals(
            "着いたら見せて",
            NotationLayer.alignToPartner("ついたらみせて", words, emptyList(), listOf("明日あめがふる")),
        )
    }

    @Test
    fun alignToPartnerTilingInsideOneSegment() {
        // 古典1区間 優しい人 を記録で割り、左片だけ相手表記 やさしい へ寄せる
        fun rec(s: Int, e: Int, reading: String, surface: String) =
            SegmentCandidateRecord(s, e, reading, surface, emptySet(), 0, 0.0, 0, 0, 0.0, null)
        val aligned = NotationLayer.alignToPartner(
            reading = "やさしいひと",
            words = listOf(ChipWord(0, 6, "優しい人")),
            records = listOf(
                rec(0, 4, "やさしい", "やさしい"),
                rec(0, 4, "やさしい", "優しい"),
                rec(4, 6, "ひと", "人"),
            ),
            partnerTexts = listOf("やさしいね"),
        )
        assertEquals("やさしい人", aligned)
    }

    @Test
    fun pauseShadowOffByDefault() {
        assertTrue(!SumireLmGate.pauseShadowEnabled)
        assertTrue(!NotationLayer.shadowEnabled)
        assertEquals(SumireLmGate.POOL_SIZE, SumireLmGate.pausePoolSize)
        assertEquals(SumireLmGate.poolSize, SumireLmGate.poolSizeFor(paused = false))
    }
}

class StructuredScreenContextV2Test {
    @Test
    fun fullWidthPartnerInChatWithSelfBubble() {
        // AIチャット型: 相手本文は全幅、自分の発話は右寄り吹き出し
        val nodes = listOf(
            ScreenNodeFilter.Node("相手の長い本文です。これは全幅に広がっています。", left = 16, top = 100, right = 984, bottom = 300),
            ScreenNodeFilter.Node("わかった", left = 700, top = 340, right = 960, bottom = 400),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, editorPresent = true, now = 0L)
        assertEquals(ScreenSide.PARTNER, r.snapshots[0].side)
        assertTrue(r.snapshots[0].sideConfidence < 0.65) // 弱い推定
        assertEquals(SideReason.FULL_WIDTH_CHAT, r.snapshots[0].sideReason)
        assertEquals(ScreenSide.SELF, r.snapshots[1].side)
        assertTrue(r.quality.hasPartner)
        assertEquals(1, r.quality.partnerWeakNodes)
        assertTrue(r.quality.chatEvidence)
    }

    @Test
    fun fullWidthProseWithoutChatEvidenceStaysUnknown() {
        // 記事・文書: 入力欄も右寄りも無ければ全幅本文を相手にしない
        val nodes = listOf(
            ScreenNodeFilter.Node("記事の本文です。これは全幅に広がっています。", left = 16, top = 100, right = 984, bottom = 300),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(ScreenSide.UNKNOWN, r.snapshots[0].side)
        assertTrue(!r.quality.hasPartner)
    }

    @Test
    fun duplicateTextKeepsBubbleGeometry() {
        // 親（全幅）と子（吹き出し幅）に同じ文がある形では子の位置で判定する
        val nodes = listOf(
            ScreenNodeFilter.Node("川の向こうへ行きたい。", left = 0, top = 100, right = 1000, bottom = 200),
            ScreenNodeFilter.Node("川の向こうへ行きたい。", left = 20, top = 110, right = 420, bottom = 190),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(1, r.snapshots.size)
        assertEquals(ScreenSide.PARTNER, r.snapshots[0].side)
        assertTrue(r.snapshots[0].sideConfidence >= 0.65)
    }

    @Test
    fun containerBoundsAndViewIdHints() {
        val nodes = listOf(
            ScreenNodeFilter.Node(
                "全幅の文字ノードです。でも容器は左寄りです。", left = 0, top = 100, right = 1000, bottom = 200,
                containerLeft = 20, containerRight = 500,
            ),
            ScreenNodeFilter.Node(
                "自分の発話です。", left = 0, top = 240, right = 1000, bottom = 320,
                viewId = "com.example:id/message_user_bubble",
            ),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(ScreenSide.PARTNER, r.snapshots[0].side)
        assertEquals(ScreenSide.SELF, r.snapshots[1].side)
        assertEquals(SideReason.VIEW_ID, r.snapshots[1].sideReason)
    }

    @Test
    fun articleEditorFullWidthStaysUnknown() {
        // 入力欄＋全幅本文だけでは相手にしない（記事・全幅の自分文の誤帰属防止）
        val nodes = listOf(
            ScreenNodeFilter.Node("記事の本文です。これは全幅に広がっています。", left = 16, top = 100, right = 984, bottom = 300),
            ScreenNodeFilter.Node("続きの本文です。これも全幅に広がっています。", left = 16, top = 320, right = 984, bottom = 520),
            ScreenNodeFilter.Node("さらに続きの本文です。全幅です。", left = 16, top = 540, right = 984, bottom = 740),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, editorPresent = true, now = 0L)
        assertTrue(r.snapshots.all { it.side == ScreenSide.UNKNOWN })
        assertTrue(!r.quality.hasPartner)
    }

    @Test
    fun viewIdEdgeConflictDemotesToUnknown() {
        val nodes = listOf(
            ScreenNodeFilter.Node(
                "相手のはずの文です。", left = 20, top = 100, right = 420, bottom = 180,
                viewId = "com.example:id/message_user_bubble",
            ),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(ScreenSide.UNKNOWN, r.snapshots[0].side)
        assertEquals(SideReason.CONFLICT, r.snapshots[0].sideReason)
    }

    @Test
    fun centerBubbleDecidedByMetaAdjacency() {
        val nodes = listOf(
            ScreenNodeFilter.Node("中央寄りの相手の文です。", left = 200, top = 300, right = 800, bottom = 380),
            ScreenNodeFilter.Node("12:30", left = 812, top = 345, right = 887, bottom = 385),
            ScreenNodeFilter.Node("中央寄りの自分の文です。", left = 200, top = 420, right = 800, bottom = 500),
            ScreenNodeFilter.Node("既読", left = 95, top = 465, right = 160, bottom = 505),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(ScreenSide.PARTNER, r.snapshots[0].side)
        assertEquals(SideReason.META_ADJACENT, r.snapshots[0].sideReason)
        assertEquals(ScreenSide.SELF, r.snapshots[1].side)
    }

    @Test
    fun quoteBlockNotCountedAsPartner() {
        val nodes = listOf(
            ScreenNodeFilter.Node(
                "引用された文です。", left = 20, top = 100, right = 420, bottom = 180,
                containerViewId = "com.example:id/quote_block",
            ),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(ScreenSide.UNKNOWN, r.snapshots[0].side)
        assertEquals(SideReason.QUOTE, r.snapshots[0].sideReason)
    }

    @Test
    fun uiNoiseCountedInQuality() {
        val nodes = listOf(
            ScreenNodeFilter.Node("コピー", clickable = true, left = 0, top = 0, right = 200, bottom = 60),
            ScreenNodeFilter.Node("送信", clickable = true, left = 800, top = 0, right = 1000, bottom = 60),
            ScreenNodeFilter.Node("川の向こうへ行きたい。", left = 20, top = 100, right = 420, bottom = 180),
        )
        val r = StructuredScreenContext.analyze(nodes, screenWidth = 1000, screenHeight = 2000, now = 0L)
        assertEquals(2, r.quality.droppedUiNodes)
        assertTrue(r.quality.uiNoiseRatio > 0.0)
    }
}

class PredictionRankerTest {
    @Test
    fun dedupesAndBoostsScreenExpression() {
        val bank = ExpressionBank.fromTexts(listOf("アーキテクチャ"), ExpressionSource.PARTNER, now = 0L)
        val r = PredictionRanker.rank(
            predictions = listOf("アーキテクチャー", "アーキテクチャ", "アーキテクチャ"),
            textOf = { it },
            nextWords = emptyList(),
            toCandidate = { it.output },
            expressionBank = bank,
            now = 0L,
        )
        assertEquals(listOf("アーキテクチャ", "アーキテクチャー"), r.candidates)
    }

    @Test
    fun contextHistoryAndPartnerBeatDictionaryOrder() {
        // 辞書の前方一致では「ありがたい」が先でも、左文脈で使った後続語・自分の履歴・
        // 相手の表記が上に来る（一致率順に埋もれない）。
        val now = 1_700_000_000_000L
        val bank = ExpressionBank.fromTexts(listOf("ありがとね"), ExpressionSource.PARTNER, now = now)
        val r = PredictionRanker.rank(
            predictions = listOf("ありがたい", "ありがとうございます", "ありがとね", "ありがとう"),
            textOf = { it },
            nextWords = listOf(
                NextWordEntity(
                    context = "本当に", reading = "ありがとうございます",
                    output = "ありがとうございます", usageCount = 3, lastUsedAt = now,
                ),
            ),
            toCandidate = { it.output },
            expressionBank = bank,
            now = now,
            input = "ありがと",
            sourceOf = {
                if (it == "ありがとう") PredictionRanker.Source.HISTORY
                else PredictionRanker.Source.ENGINE
            },
            readingLengthOf = { mapOf("ありがたい" to 5, "ありがとうございます" to 10, "ありがとね" to 5, "ありがとう" to 5)[it] ?: 4 },
        )
        assertEquals("ありがとうございます", r.candidates[0])
        assertTrue(r.candidates.indexOf("ありがとう") < r.candidates.indexOf("ありがたい"))
        assertTrue(r.candidates.indexOf("ありがとね") < r.candidates.indexOf("ありがたい"))
    }

    @Test
    fun absentNextWordIsInsertedNearTop() {
        val now = 1_700_000_000_000L
        val r = PredictionRanker.rank(
            predictions = listOf("学校", "学校へ", "学校の"),
            textOf = { it },
            nextWords = listOf(
                NextWordEntity(
                    context = "明日", reading = "がっこういった", output = "学校いった",
                    usageCount = 2, lastUsedAt = now,
                ),
            ),
            toCandidate = { it.output },
            now = now,
            input = "がっこう",
            readingLengthOf = { 4 },
        )
        assertEquals("学校いった", r.candidates[0])
    }
}
