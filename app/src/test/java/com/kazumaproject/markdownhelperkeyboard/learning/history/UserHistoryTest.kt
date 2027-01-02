package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Cand
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserHistoryTest {
    private val t0 = 1_700_000_000_000L
    private val day = 86_400_000L

    /** "よみ|よみ" と "表記|表記" から区間を作る。 */
    private fun segs(readings: String, surfaces: String): List<Seg> {
        val rs = readings.split('|')
        val os = surfaces.split('|')
        require(rs.size == os.size)
        var p = 0
        return rs.zip(os).map { (r, o) -> Seg(p, p + r.length, o).also { p += r.length } }
    }

    private fun cand(readings: String, surfaces: String) = Cand(surfaces.replace("|", ""), segs(readings, surfaces))

    @Test
    fun sameSentenceComesBackAfterOneCorrection() {
        val h = UserHistory()
        val shown = segs("ぜんたいには|もやが|かって|みえるし", "全体には|モヤが|買って|見えるし")
        val committed = segs("ぜんたいには|もやが|かって|みえるし", "全体には|モヤが|かって|見えるし")
        h.learn("ぜんたいにはもやがかってみえるし", shown, committed, t0)
        val top = Cand("全体にはモヤが買って見えるし", shown)
        val pick = h.rewrite("ぜんたいにはもやがかってみえるし", listOf(top), t0 + 10 * day)
        assertEquals("全体にはモヤがかって見えるし", pick?.surface)
    }

    @Test
    fun movedBoundaryIsReproducedWithItsChips() {
        // 区切りを動かして直した文（読み 15 字）: 次は同じ表記・同じ区切りで出る（チップが 1 つにならない）。
        val h = UserHistory()
        val r = "ここではきものをぬいでください"
        val shown = segs("ここでは|きものを|ぬいで|ください", "ここでは|着物を|脱いで|ください")
        val committed = segs("ここで|はきものを|ぬいで|ください", "ここで|履物を|脱いで|ください")
        h.learn(r, shown, committed, t0)
        val pick = h.rewrite(r, listOf(Cand("ここでは着物を脱いでください", shown)), t0 + 5 * day)
        assertEquals("ここで履物を脱いでください", pick?.surface)
        assertEquals(committed, pick?.segs)
    }

    @Test
    fun dialectChoiceDoesNotLeakIntoOtherSentences() {
        // こんなん（方言）を直して覚えても、「それはこんなんです」「本買ってきた」は変えない（guards）。
        val h = UserHistory()
        h.learn(
            "こんなんでたいちょうくずしたらおわる",
            segs("こんなん|で|たいちょう|くずしたら|おわる", "困難|で|体調|崩したら|終わる"),
            segs("こんなん|で|たいちょう|くずしたら|おわる", "こんなん|で|体調|崩したら|終わる"),
            t0,
        )
        h.learn(
            "しんどいわこんなん",
            segs("しんどい|わ|こんなん", "しんどい|わ|困難"),
            segs("しんどい|わ|こんなん", "しんどい|わ|こんなん"),
            t0 + 1000,
        )
        val top = cand("それは|こんなん|です", "それは|困難|です")
        val alt = cand("それは|こんなん|です", "それは|こんなん|です")
        assertNull(h.rewrite("それはこんなんです", listOf(top, alt), t0 + 2 * day))
        assertNull(h.rewrite("こんなん", listOf(cand("こんなん", "困難"), cand("こんなん", "こんなん")), t0 + 2 * day))
    }

    @Test
    fun sameContextPromotesTheLearnedSurfaceEvenWhenTheSystemDoesNotOfferIt() {
        val h = UserHistory()
        h.learn(
            "こうりょうさあるときに",
            segs("こうりょう|さ|ある|ときに", "香料|差|ある|ときに"),
            segs("こうりょう|さ|ある|ときに", "光量|差|ある|ときに"),
            t0,
        )
        // 別の文、左右の文脈は違うが、読み 5 字以上で別の表記を確定したことが無い → 文脈なしで効く（候補に無くても差し込む）。
        val top = cand("ちょっと|こうりょう|が", "ちょっと|香料|が")
        val pick = h.rewrite("ちょっとこうりょうが", listOf(top), t0 + 3 * day)
        assertEquals("ちょっと光量が", pick?.surface)
    }

    @Test
    fun shortReadingsNeedContextAndKanaOnlyContextDoesNotCount() {
        val h = UserHistory()
        h.learn(
            "そのしようで",
            segs("その|しよう|で", "その|使用|で"),
            segs("その|しよう|で", "その|仕様|で"),
            t0,
        )
        // 「使用期限」: しよう は 3 字、30 分より後、片側の文脈も合わない → 変えない
        val top = cand("しよう|きげん", "使用|期限")
        assertNull(h.rewrite("しようきげん", listOf(top, cand("しよう|きげん", "仕様|期限")), t0 + day))
        // 30 分以内（同じ話題の続き）なら文脈なしでも効く
        assertEquals("仕様書", h.rewrite("しようしょ", listOf(cand("しよう|しょ", "使用|書")), t0 + 60_000)?.surface)
    }

    @Test
    fun correctingALearnedChoiceForgetsIt() {
        val h = UserHistory()
        val r = "かがくのじっけん"
        h.learn(r, segs("かがく|の|じっけん", "科学|の|実験"), segs("かがく|の|じっけん", "化学|の|実験"), t0)
        val top = cand("かがく|の|じっけん", "科学|の|実験")
        val shown = h.rewrite(r, listOf(top), t0 + 1000)
        assertEquals("化学の実験", shown?.surface)
        // 学習で出した 化学 を 科学 に直す → 化学 の項目と全文が消え、次は 科学
        h.learn(r, shown!!.segs, segs("かがく|の|じっけん", "科学|の|実験"), t0 + 2000)
        assertNull(h.rewrite(r, listOf(top, cand("かがく|の|じっけん", "化学|の|実験")), t0 + 3000))
    }

    @Test
    fun symbolsAreLearnedOnlyAfterTwoPicks() {
        val h = UserHistory()
        val shown = segs("はーと", "ハート")
        val heart = segs("はーと", "❤️")
        h.learn("はーと", shown, heart, t0)
        assertNull(h.rewrite("はーと", listOf(Cand("ハート", shown)), t0 + 1000))
        h.learn("はーと", shown, heart, t0 + 2000)
        assertEquals("❤️", h.rewrite("はーと", listOf(Cand("ハート", shown)), t0 + 3000)?.surface)
    }

    @Test
    fun revertUndoesTheLastCommit() {
        val h = UserHistory()
        val r = "かがくのじっけん"
        h.learn(r, segs("かがく|の|じっけん", "科学|の|実験"), segs("かがく|の|じっけん", "化学|の|実験"), t0)
        h.revertLast()
        assertNull(h.rewrite(r, listOf(cand("かがく|の|じっけん", "科学|の|実験")), t0 + 1000))
        assertEquals(0, h.itemCount)
        assertEquals(0, h.predictionCount)
    }

    @Test
    fun serializeRoundTrip() {
        val h = UserHistory()
        h.learn("かがくのじっけん", segs("かがく|の|じっけん", "科学|の|実験"), segs("かがく|の|じっけん", "化学|の|実験"), t0)
        val h2 = UserHistory()
        h2.loadFrom(h.serialize())
        assertEquals(h.serialize(), h2.serialize())
        assertEquals("化学の実験", h2.rewrite("かがくのじっけん", listOf(cand("かがく|の|じっけん", "科学|の|実験")), t0 + day)?.surface)
    }

    @Test
    fun predictionNeedsFourCharsAndAUniqueContinuation() {
        val h = UserHistory()
        h.learn("おつかれさまです", segs("おつかれさまです", "お疲れ様です"), segs("おつかれさまです", "お疲れ様です"), t0)
        assertNull(h.predict("おつか"))
        assertEquals("おつかれさまです" to "お疲れ様です", h.predict("おつかれ"))
        h.learn("おつかれさんでした", segs("おつかれさん|でした", "お疲れさん|でした"), segs("おつかれさん|でした", "お疲れさん|でした"), t0 + 1000)
        // おつかれ → おつかれさま… と おつかれさん… の 2 通り → 出さない。2 字進めば 1 通り。
        assertNull(h.predict("おつかれ"))
        assertEquals("おつかれさまです" to "お疲れ様です", h.predict("おつかれさま"))
    }

    @Test
    fun predictionListShowsSeveralByFrequencyAndRecency() {
        val h = UserHistory()
        // 続きが複数あっても、2字から複数件を頻度・新しさ順で出す。
        repeat(3) {
            h.learn("おつかれさまです", segs("おつかれさまです", "お疲れ様です"), segs("おつかれさまです", "お疲れ様です"), t0 + it * 1000)
        }
        h.learn("おつかれさんでした", segs("おつかれさん|でした", "お疲れさん|でした"), segs("おつかれさん|でした", "お疲れさん|でした"), t0)
        val list = h.predictList("おつ", limit = 6, now = t0 + day)
        assertEquals("お疲れ様です", list.first().second)
        assertTrue(list.any { it.second == "お疲れさんでした" })
        // 出して使われなかった分は下がる。
        h.predictionIgnored("おつかれさまです", "お疲れ様です")
        h.predictionIgnored("おつかれさまです", "お疲れ様です")
        val after = h.predictList("おつ", limit = 6, now = t0 + day)
        assertTrue(after.indexOfFirst { it.second == "お疲れ様です" } > 0 || after.first().second != "お疲れ様です")
    }

    @Test
    fun ignoredPredictionStopsUntilUsedAgain() {
        val h = UserHistory()
        val r = "ありがとうございます"
        h.learn(r, segs(r, "ありがとうございます"), segs(r, "ありがとうございます"), t0)
        assertNotNull(h.predict("ありがと"))
        h.predictionIgnored(r, "ありがとうございます")
        assertNull(h.predict("ありがと"))
        h.learn(r, segs(r, "ありがとうございます"), segs(r, "ありがとうございます"), t0 + 1000)
        assertNotNull(h.predict("ありがと"))
    }

    @Test
    fun lruCapacityDropsOldestItems() {
        val h = UserHistory(itemCapacity = 8)
        for (i in 0 until 10) {
            val r = "かがく" + "あいうえおかきくけこ"[i]
            h.learn(r, segs("かがく|" + r.last(), "科学|" + r.last()), segs("かがく|" + r.last(), "化学|" + r.last()), t0 + i)
        }
        assertEquals(8, h.itemCount)
    }

    @Test
    fun explicitPickIsMarkedButPassThroughIsNot() {
        // S9 保護（2026-12-30）: 候補タップで明示的に選んだ語は 1 回で印が付き、素通りの確定では付かない。
        val h = UserHistory()
        val shown = segs("きしゃが|きた", "汽車が|来た")
        val committed = segs("きしゃが|きた", "記者が|来た")
        h.learn("きしゃがきた", shown, committed, t0, explicit = listOf(Seg(0, 4, "記者が")))
        assertTrue(h.explicitlyChosen("きしゃが", "記者が"))
        assertTrue(!h.explicitlyChosen("きた", "来た"))
        // 素通り（明示なし）: 回数は増えても印は付かない。
        val pass = segs("あめが|ふる", "雨が|降る")
        h.learn("あめがふる", pass, pass, t0)
        assertTrue(!h.explicitlyChosen("あめが", "雨が"))
        // 保存・復元で残り、取り消しで消え、長押し削除でも消える。
        val h2 = UserHistory()
        h2.loadFrom(h.serialize())
        assertTrue(h2.explicitlyChosen("きしゃが", "記者が"))
        h2.forget("きしゃが", "記者が")
        assertTrue(!h2.explicitlyChosen("きしゃが", "記者が"))
        val h3 = UserHistory()
        h3.learn("きしゃがきた", shown, committed, t0, explicit = listOf(Seg(0, 4, "記者が")))
        h3.revertLast()
        assertTrue(!h3.explicitlyChosen("きしゃが", "記者が"))
        // 古い保存（E 行なし）も読める。
        val old = h.serialize().lineSequence().filterNot { it.startsWith("E\t") }.joinToString("\n")
        val h4 = UserHistory()
        h4.loadFrom(old)
        assertTrue(!h4.explicitlyChosen("きしゃが", "記者が"))
    }

    @Test
    fun repeatedLongFixedPhraseBecomesPredictionButOneOffDoesNot() {
        // 予測の長さ制限（2026-12-30）: 3 文節以上の長い全文は一度きりでは予測に出さず（長文の垂れ流し防止）、
        // 同じ全文を 3 回確定した自分の決まり文句は、読み 10 字超でも予測に出す。
        val h = UserHistory()
        val r = "いつもおせわになっております"
        val sg = segs("いつも|おせわに|なっております", "いつも|お世話に|なっております")
        h.learn(r, sg, sg, t0)
        assertTrue(h.predictList("いつもお", limit = 6, now = t0 + 1000).none { it.second == "いつもお世話になっております" })
        h.learn(r, sg, sg, t0 + 2000)
        assertTrue(h.predictList("いつもお", limit = 6, now = t0 + 3000).none { it.second == "いつもお世話になっております" })
        h.learn(r, sg, sg, t0 + 4000)
        assertTrue(h.predictList("いつもお", limit = 6, now = t0 + 5000).any { it.second == "いつもお世話になっております" })
        // 保存・復元しても数え途中が残る。
        val h2 = UserHistory()
        val other = "あしたのかいぎはじゅうじからです"
        val og = segs("あしたの|かいぎは|じゅうじから|です", "明日の|会議は|十時から|です")
        h2.learn(other, og, og, t0)
        h2.learn(other, og, og, t0 + 1000)
        val h3 = UserHistory()
        h3.loadFrom(h2.serialize())
        h3.learn(other, og, og, t0 + 2000)
        assertTrue(h3.predictList("あしたの", limit = 6, now = t0 + 3000).any { it.second == "明日の会議は十時からです" })
        // 取り消しで昇格も戻る。
        val h4 = UserHistory()
        repeat(2) { h4.learn(r, sg, sg, t0 + it) }
        h4.learn(r, sg, sg, t0 + 10)
        h4.revertLast()
        assertTrue(h4.predictList("いつもお", limit = 6, now = t0 + 20).none { it.second == "いつもお世話になっております" })
    }

    @Test
    fun boundaryOnlyMergeIsLearnedWithDigitsAndSurvivesSaveRevertForget() {
        // 区切りの学習（2026-12-31）: 表記を変えずに結合した「s9」は、数字入りでも区切りとして覚える。
        val h = UserHistory()
        val shown = listOf(Seg(0, 1, "s"), Seg(1, 2, "9"))
        h.learn("s9", shown, listOf(Seg(0, 2, "s9")), t0)
        assertEquals(listOf(Seg(0, 2, "s9")), h.refineBoundaries("s9", shown)?.segs)
        val h2 = UserHistory()
        h2.loadFrom(h.serialize())
        assertEquals(setOf(1), h2.refineBoundaries("s9", shown)?.removeCuts)
        h2.forget("s9", "s9")
        assertNull(h2.refineBoundaries("s9", shown))
        val h3 = UserHistory()
        h3.learn("s9", shown, listOf(Seg(0, 2, "s9")), t0)
        h3.revertLast()
        assertNull(h3.refineBoundaries("s9", shown))
        // 後から分割し直せば、新しい方（分割）を当てる。
        h.learn("s9", listOf(Seg(0, 2, "s9")), shown, t0 + 1000)
        assertEquals(shown, h.refineBoundaries("s9", listOf(Seg(0, 2, "s9")))?.segs)
        // 表記も変えた確定（結合して S9）も、区切りの意図は明示されているので覚える
        // （2027-01-02。表示表記 s9 のキーでも当たる）。
        val h4 = UserHistory()
        h4.learn("s9", shown, listOf(Seg(0, 2, "S9")), t0)
        assertEquals(listOf(Seg(0, 2, "s9")), h4.refineBoundaries("s9", shown)?.segs)
    }
}
