package com.kazumaproject.markdownhelperkeyboard.learning.history

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** h1213 N6: 履歴予測を読みの索引で引いても、全件の走査と同じ答え（同点は先に入った方）。 */
class UserHistoryIndexedPredictionTest {
    @After
    fun tearDown() { UserHistory.indexedPrediction = true }

    private fun both(h: UserHistory, prefix: String): Pair<Pair<String, String>?, Pair<String, String>?> {
        UserHistory.indexedPrediction = false
        val a = h.predict(prefix)
        UserHistory.indexedPrediction = true
        val b = h.predict(prefix)
        return a to b
    }

    @Test
    fun indexedPredictionMatchesFullScan() {
        val rnd = Random(1213)
        val kana = "かきくけこさしす"
        val surf = "火木九毛子差詩巣"
        var nonNull = 0
        var checks = 0
        for (round in 0 until 6) {
            val h = UserHistory(itemCapacity = 200, predictionCapacity = if (round % 2 == 0) 40 else 20_000)
            val readings = ArrayList<String>()
            for (step in 0 until 400) {
                val now = 1_000_000L + (step / 3) * 1000L // 同じ時刻を作る
                when (rnd.nextInt(10)) {
                    in 0..5 -> {
                        val len = 4 + rnd.nextInt(5)
                        val r = if (readings.isNotEmpty() && rnd.nextInt(3) == 0) {
                            val base = readings[rnd.nextInt(readings.size)]
                            (base.take(4) + (0 until len - 4).map { kana[rnd.nextInt(kana.length)] }.joinToString("")).take(maxOf(len, 4))
                        } else (0 until len).map { kana[rnd.nextInt(kana.length)] }.joinToString("")
                        readings += r
                        val cut = 2 + rnd.nextInt(r.length - 2)
                        fun out(s: String) = s.map { c -> if (rnd.nextBoolean()) surf[kana.indexOf(c)] else c }.joinToString("")
                        val committed = listOf(UserHistory.Seg(0, cut, out(r.substring(0, cut))), UserHistory.Seg(cut, r.length, out(r.substring(cut))))
                        val shown = listOf(UserHistory.Seg(0, r.length, r))
                        h.learn(r, shown, committed, now)
                    }
                    6 -> if (readings.isNotEmpty()) {
                        val r = readings[rnd.nextInt(readings.size)]
                        h.predict(r.take(4))?.let { h.predictionIgnored(it.first, it.second) }
                    }
                    7 -> h.revertLast()
                    8 -> if (readings.isNotEmpty()) {
                        val r = readings[rnd.nextInt(readings.size)]
                        UserHistory.indexedPrediction = false
                        h.predict(r.take(4))?.let { h.forget(it.first, it.second) }
                        UserHistory.indexedPrediction = true
                    }
                    9 -> if (rnd.nextInt(8) == 0) { val t = h.serialize(); h.loadFrom(t) }
                }
                for (q in 0 until 4) {
                    val r = if (readings.isEmpty()) "かきくけ" else readings[rnd.nextInt(readings.size)]
                    val p = r.take(4 + rnd.nextInt(maxOf(1, r.length - 3)))
                    val (a, b) = both(h, p)
                    assertEquals("round $round step $step prefix $p", a, b)
                    checks++
                    if (a != null) nonNull++
                }
            }
        }
        assertTrue("predictions were exercised ($nonNull/$checks)", nonNull > 50)
    }
}
