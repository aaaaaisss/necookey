package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 予測・後続候補の質フィルタ（文の断片・包含重複・履歴汚染）。 */
class PredictionQualityTest {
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
    fun fragmentsArePenalizedAndCompleteWordsAreNot() {
        // ユーザーが挙げた連なりは全部「文の断片」。
        assertTrue(PredictionQuality.isFragment("後続語と"))
        assertTrue(PredictionQuality.isFragment("後続語と予測も"))
        assertTrue(PredictionQuality.isFragment("後続語と予測も下手"))
        assertTrue(PredictionQuality.isFragment("学校に"))
        assertTrue(PredictionQuality.isFragment("私の"))
        // 完結した語・定型・語彙化した形は罰しない。
        for (word in listOf(
            "後続語", "予測変換", "学校", "何か", "誰も", "山の手", "こと",
            "ありがとうございます", "お疲れ様です", "おはようございます",
        )) {
            assertTrue(word, PredictionQuality.fragmentPenalty(word) < 0.5)
        }
        // 句（「学校に行く」）は断片ではないが、語より少し下げる。
        val phrase = PredictionQuality.fragmentPenalty("学校に行く")
        assertTrue(phrase > 0.0 && phrase < PredictionQuality.FRAGMENT_THRESHOLD)
        // 後続候補では文節の塊（助詞終わり）を罰しない。文らしい断片は下げる。
        assertEquals(0.0, PredictionQuality.fragmentPenalty("予測も", forSuccessor = true), 0.0)
        assertTrue(
            PredictionQuality.fragmentPenalty("後続語と予測も下手", forSuccessor = true) >=
                PredictionQuality.FRAGMENT_THRESHOLD,
        )
    }

    @Test
    fun kanaMixedFragmentChainIsPenalized() {
        // かな混じりの連なりも断片・連鎖員として数える（最短の塊だけが残る側）。
        assertTrue(PredictionQuality.isChainMember("これから"))
        assertTrue(PredictionQuality.isFragment("これからしばらくは"))
        assertTrue(PredictionQuality.isFragment("これからしばらくは情報収集"))
        assertTrue(PredictionQuality.isFragment("これからしばらくは情報収集して煮詰める"))
        assertTrue(PredictionQuality.isChainMember("これからしばらく"))
        // 短いほど罰が小さい（同じ証拠なら最短の完結形が先に来る）。
        val chain = listOf(
            "これから", "これからしばらくは",
            "これからしばらくは情報収集", "これからしばらくは情報収集して煮詰める",
        )
        assertEquals(
            "これから",
            chain.minByOrNull { PredictionQuality.fragmentPenalty(it) },
        )
        // 挨拶・定型・短いかな語は罰しない。
        for (word in listOf(
            "こと", "あした", "こんにちは", "こんばんは", "さようなら",
            "ありがとうございます", "お疲れ様です", "情報収集",
        )) {
            assertTrue(word, PredictionQuality.fragmentPenalty(word) < 0.5)
        }
    }

    @Test
    fun kanaFragmentChainCollapsesToOneInAnyOrder() {
        val chain = listOf(
            "これから", "これからしばらくは",
            "これからしばらくは情報収集", "これからしばらくは情報収集して煮詰める",
        )
        // 最短が先なら最短だけ、文脈で長い形が先ならその1件だけ（連鎖は並ばない）。
        assertEquals(listOf("これから"), PredictionQuality.collapseContained(chain) { it })
        assertEquals(
            listOf("これからしばらくは情報収集"),
            PredictionQuality.collapseContained(
                listOf(
                    "これからしばらくは情報収集", "これからしばらくは情報収集して煮詰める",
                    "これから", "これからしばらくは",
                ),
            ) { it },
        )
        // 完結した語と定型句は包含していても残る。
        assertEquals(
            listOf("情報収集", "ありがとう", "ありがとうございます"),
            PredictionQuality.collapseContained(
                listOf("情報収集", "ありがとう", "ありがとうございます"),
            ) { it },
        )
    }

    @Test
    fun trimTrailingParticleMakesCompleteWord() {
        assertEquals(
            "こうぞくご" to "後続語",
            PredictionQuality.trimTrailingParticle("こうぞくごと", "後続語と"),
        )
        assertEquals("がっこう" to "学校", PredictionQuality.trimTrailingParticle("がっこうには", "学校には"))
        assertEquals("わたし" to "私", PredictionQuality.trimTrailingParticle("わたしの", "私の"))
        // 語彙化した形・活用の途中は落とさない。
        assertNull(PredictionQuality.trimTrailingParticle("なにも", "何も"))
        assertNull(PredictionQuality.trimTrailingParticle("よんで", "読んで"))
        assertNull(PredictionQuality.trimTrailingParticle("いっても", "行っても"))
        assertNull(PredictionQuality.trimTrailingParticle("こうぞくご", "後続語"))
    }

    @Test
    fun collapseContainedKeepsBestOneAndCompleteWords() {
        val ranked = listOf("後続語", "後続語と", "後続語と予測も", "後続語と予測も下手", "後続語彙", "予測", "予測変換")
        assertEquals(
            listOf("後続語", "後続語彙", "予測", "予測変換"),
            PredictionQuality.collapseContained(ranked) { it },
        )
        // 強い証拠で断片の句が上に来ても、完結した語は落とさない。
        assertEquals(
            listOf("後続語と予測も下手", "後続語"),
            PredictionQuality.collapseContained(listOf("後続語と予測も下手", "後続語", "後続語と")) { it },
        )
    }

    @Test
    fun learningSentenceDoesNotStoreFragmentPartials() {
        val h = UserHistory()
        val r = "こうぞくごとよそくもへた"
        val committed = segs("こうぞくごと|よそくも|へた", "後続語と|予測も|下手")
        h.learn(r, committed, committed, t0)
        val list = h.predictList("こうぞく", limit = 6, now = t0 + day)
        // 助詞を落とした完結した語が先頭。途中形の連なりは並ばない。
        assertEquals("後続語", list.first().second)
        assertTrue(list.none { it.second in listOf("後続語と", "後続語と予測も", "後続語と予測も下手") })
    }

    @Test
    fun existingFragmentChainCollapsesToCompleteWord() {
        // 旧版が覚えた断片の連なり（回数も多い）が残っていても、表示は完結した語1件に絞る。
        val h = UserHistory()
        h.loadFrom(
            listOf(
                "P\tこうぞくご\t後続語\t$t0\t5\t0",
                "P\tこうぞくごと\t後続語と\t$t0\t5\t0",
                "P\tこうぞくごとよそくも\t後続語と予測も\t$t0\t5\t0",
                "P\tこうぞくごとよそくもへた\t後続語と予測も下手\t$t0\t5\t0",
            ).joinToString("\n"),
        )
        val list = h.predictList("こうぞく", limit = 6, now = t0 + day)
        assertEquals(listOf("後続語"), list.map { it.second })
        // 長押し削除は包含する予測をまとめて落とし、完結した語は残す。
        assertEquals(3, h.forget("こうぞくごと", "後続語と"))
        assertEquals(1, h.predictionCount)
        assertEquals(listOf("後続語"), h.predictList("こうぞく", limit = 6, now = t0 + day).map { it.second })
    }

    @Test
    fun learningKanaSentenceStoresOnlyShortestChunk() {
        // 文を確定しても途中形の連なりは溜めず、最短の文節の塊だけ覚える。
        val h = UserHistory()
        val r = "これからしばらくはじょうほうしゅうしゅうしてにつめる"
        val committed = segs(
            "これから|しばらくは|じょうほうしゅうしゅうして|につめる",
            "これから|しばらくは|情報収集して|煮詰める",
        )
        h.learn(r, committed, committed, t0)
        assertEquals(
            listOf("これから"),
            h.predictList("これ", limit = 6, now = t0 + day).map { it.second },
        )
    }

    @Test
    fun existingKanaChainCollapsesAndForgetDeletesWholeChain() {
        // 旧版が覚えたかな混じりの連なり（回数も多い）が残っていても表示は1件。
        val rows = listOf(
            "P\tこれから\tこれから\t$t0\t5\t0",
            "P\tこれからしばらくは\tこれからしばらくは\t$t0\t5\t0",
            "P\tこれからしばらくはじょうほうしゅうしゅう\tこれからしばらくは情報収集\t$t0\t5\t0",
            "P\tこれからしばらくはじょうほうしゅうしゅうしてにつめる\tこれからしばらくは情報収集して煮詰める\t$t0\t5\t0",
        )
        val h = UserHistory()
        h.loadFrom(rows.joinToString("\n"))
        assertEquals(
            listOf("これから"),
            h.predictList("これ", limit = 6, now = t0 + day).map { it.second },
        )
        // 長い形を長押し削除しても短い連鎖員までまとめて消える。
        assertEquals(
            4,
            h.forget(
                "これからしばらくはじょうほうしゅうしゅう",
                "これからしばらくは情報収集",
            ),
        )
        assertEquals(0, h.predictionCount)

        // 最短の塊を消しても連鎖全体が消える。
        val h2 = UserHistory()
        h2.loadFrom(rows.joinToString("\n"))
        assertEquals(4, h2.forget("これから", "これから"))
        assertEquals(0, h2.predictionCount)
    }

    @Test
    fun correctingAMistakeSuppressesItsPredictions() {
        val h = UserHistory()
        val r = "かがくのじっけん"
        val wrong = segs("かがく|の|じっけん", "科学|の|実験")
        val right = segs("かがく|の|じっけん", "化学|の|実験")
        h.learn(r, wrong, wrong, t0)
        // 2026-12-30: 予測に覚えるのは頭の 2 文節まで（3 文節の全文は覚えない）
        assertTrue(h.predictList("かが", limit = 6, now = t0 + day).any { it.second.startsWith("科学") })
        // 直して確定したら、直す前の形の予測はまとめて消える（長押し不要）。
        h.learn(r, wrong, right, t0 + day)
        val list = h.predictList("かが", limit = 6, now = t0 + 2 * day)
        assertTrue(list.none { it.second.contains("科学") })
        assertTrue(list.any { it.second.startsWith("化学") })
    }

    @Test
    fun oneOffOldAndFragmentPredictionsAreHidden() {
        val h = UserHistory()
        h.loadFrom(
            listOf(
                // 古い一度きりの語・一度きりの断片は出さない。
                "P\tふるいことば\t古い言葉\t$t0\t1\t0",
                "P\tたんぺんと\t短編と\t${t0 + 59 * day}\t1\t0",
                // 繰り返し使った語と、直近の一度きりは残る。
                "P\tよくつかうことば\t良く使う言葉\t$t0\t3\t0",
                "P\tさいきんのことば\t最近の言葉\t${t0 + 59 * day}\t1\t0",
            ).joinToString("\n"),
        )
        val now = t0 + 60 * day
        assertTrue(h.predictList("ふるい", limit = 6, now = now).isEmpty())
        assertTrue(h.predictList("たんぺん", limit = 6, now = now).isEmpty())
        assertEquals("良く使う言葉", h.predictList("よくつかう", limit = 6, now = now).first().second)
        assertEquals("最近の言葉", h.predictList("さいきん", limit = 6, now = now).first().second)
    }
}
