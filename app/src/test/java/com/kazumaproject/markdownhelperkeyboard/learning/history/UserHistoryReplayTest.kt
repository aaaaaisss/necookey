package com.kazumaproject.markdownhelperkeyboard.learning.history

import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Cand
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory.Seg
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer

/**
 * 端末の変換ミス記録を時系列に再生して [UserHistory] を評価する（nk-dia/h1211、export_replay.py が書いた表）。
 * NK_HIST_REPLAY=表のパス、NK_HIST_OUT=結果の出力先（件数だけ。行の中身は書かない）。無ければ飛ばす。
 *
 * 表: R 行 = 集合, id, 読み, 正解（正規化済み、| 区切り）, 正解の区切り（a:b:表記 を \u001F 区切り）, 日付（dl だけ）;
 *     続く C 行 = 候補（表記, 区切り）。先頭がシステムの 1 位（学習なし）。
 * 手順: dl を順に（打つ → 後段 → 確定 = 正解、学習）。その後の状態を凍結して、ほかの集合で 学習なし と比べる。
 */
class UserHistoryReplayTest {
    private class Row(val set: String, val id: String, val reading: String, val golds: Set<String>, val goldSegs: List<Seg>, val day: Int) {
        val cands = ArrayList<Cand>()
    }

    private fun segs(s: String): List<Seg> = s.split('\u001F').map { p ->
        val c = p.split(':', limit = 3)
        Seg(c[0].toInt(), c[1].toInt(), c[2])
    }

    @Test
    fun replay() {
        val path = System.getenv("NK_HIST_REPLAY")
        assumeTrue(!path.isNullOrBlank() && File(path).exists())
        val rows = ArrayList<Row>()
        File(path!!).forEachLine { line ->
            val c = line.split('\t')
            when (c[0]) {
                "R" -> rows += Row(c[1], c[2], c[3], c[4].split('|').toSet(), segs(c[5]), c[6].toInt())
                "C" -> {
                    val r = rows.last()
                    val sg = segs(c[2])
                    // 区間が表記を綴っていない候補は 1 区間（sim.py の load_set と同じ）
                    val ok = UserHistory.covers(r.reading, sg) && sg.joinToString("") { it.surface } == c[1]
                    r.cands += Cand(c[1], if (ok) sg else listOf(Seg(0, r.reading.length, c[1])))
                }
            }
        }
        val h = UserHistory()
        val day = 86_400_000L
        val t0 = 1_700_000_000_000L
        var k = 0
        var fixed = 0
        var broken = 0
        var n = 0
        var baseOk = 0
        val dl = rows.filter { it.set == "dl" }
        for (r in dl) {
            val now = t0 + r.day * day + k * 120_000L
            k++
            val base = r.cands.first()
            val shown = h.rewrite(r.reading, r.cands, now) ?: base
            val ok = norm(shown.surface) in r.golds
            val bOk = norm(base.surface) in r.golds
            n++
            if (bOk) baseOk++
            if (ok && !bOk) fixed++
            if (!ok && bOk) broken++
            // 確定 = 正解。正解と同じ（正規化で同じ）ならユーザーは何も直していない。
            h.learn(r.reading, shown.segs, if (ok) shown.segs else r.goldSegs, now)
        }
        val dlReadings = dl.mapTo(HashSet()) { it.reading }
        val frozen = t0 + (dl.maxOf { it.day } + 1) * day
        val fixedR = HashSet<String>()
        val brokenR = HashSet<String>()
        var guardBroken = 0
        for (r in rows) {
            if (r.set == "dl") continue
            val base = r.cands.first()
            val out = h.rewrite(r.reading, r.cands, frozen) ?: base
            val ok = norm(out.surface) in r.golds
            val bOk = norm(base.surface) in r.golds
            if (ok && !bOk) fixedR += r.reading
            if (!ok && bOk) {
                brokenR += r.reading
                if (r.set == "gd") guardBroken++
            }
        }
        val report = buildString {
            appendLine("dl rows $n base_ok $baseOk fixed $fixed broken $broken")
            appendLine("ctl uniq readings fixed exact/new ${fixedR.count { it in dlReadings }}/${fixedR.count { it !in dlReadings }} " +
                "broken exact/new ${brokenR.count { it in dlReadings }}/${brokenR.count { it !in dlReadings }} guard_broken $guardBroken")
            appendLine("items ${h.itemCount} predictions ${h.predictionCount}")
            appendLine("prediction dl: " + predictionReplay(dl))
            appendLine("prediction dl+controls: " + predictionReplay(dl + rows.filter { it.set != "dl" }))
        }
        println(report)
        System.getenv("NK_HIST_OUT")?.takeIf { it.isNotBlank() }?.let { File(it).writeText(report) }
    }

    /**
     * 予測の再生（pred.py と同じ）: 読みを 1 字ずつ打ち、そのたび履歴予測の先頭 1 個を見る。確定の残り（次の区切りまでの表記）と
     * 同じならタップして続ける。打鍵 = 打った字 + タップ + 最後の変換確定 1。誤った先頭 = 出したのに使わなかった回数。
     */
    private fun predictionReplay(stream: List<Row>): String {
        val h = UserHistory()
        val t0 = 1_700_000_000_000L
        var total = 0
        var used = 0
        var shown = 0
        var wrong = 0
        var taps = 0
        stream.forEachIndexed { k, r ->
            val now = t0 + r.day * 86_400_000L + k * 120_000L
            val g = r.goldSegs.joinToString("") { it.surface }
            val bm = UserHistory.boundsMap(r.goldSegs) ?: return@forEachIndexed
            total += r.reading.length + 1
            var p = 0
            var xs = 0
            var typed = 0
            var u = 0
            while (p < r.reading.length) {
                typed++; u++
                val pre = r.reading.substring(p, p + typed)
                val t = h.predict(pre)
                if (t != null) {
                    shown++
                    val (rr, ss) = t
                    val end = p + rr.length
                    val ok = bm.containsKey(p) && r.reading.startsWith(rr, p) && bm.containsKey(end) && g.substring(xs, bm[end]!!) == ss
                    if (ok) {
                        taps++; u++
                        xs = bm[end]!!; p = end; typed = 0
                        continue
                    }
                    wrong++
                    h.predictionIgnored(rr, ss)
                }
                if (p + typed >= r.reading.length) {
                    u++
                    break
                }
            }
            used += u
            h.learn(r.reading, r.goldSegs, r.goldSegs, now)
        }
        val saved = total - used
        return "keys $total saved $saved (${"%.2f".format(100.0 * saved / total)}%) shown $shown wrong_top $wrong " +
            "(${"%.3f".format(if (shown == 0) 0.0 else wrong.toDouble() / shown)}) taps $taps"
    }

    companion object {
        private const val D = "〇一二三四五六七八九"

        private fun kanji(n0: Long): String {
            var n = n0
            if (n == 0L) return "〇"
            val sb = StringBuilder()
            if (n >= 10_000) {
                sb.append(kanji(n / 10_000)).append('万'); n %= 10_000
            }
            for ((u, c) in listOf(1000L to '千', 100L to '百', 10L to '十')) {
                if (n >= u) {
                    val d = (n / u).toInt()
                    if (d != 1) sb.append(D[d])
                    sb.append(c); n %= u
                }
            }
            if (n > 0) sb.append(D[n.toInt()])
            return sb.toString()
        }

        /** nk-dia/h1210/cmp.py の N と同じ: NFKC、9 桁未満の算用数字は漢数字に（算用数字と漢数字は同じ答え）。 */
        fun norm(s: String): String {
            val t = Normalizer.normalize(s, Normalizer.Form.NFKC)
            return Regex("\\d+").replace(t) { m -> if (m.value.length < 9) kanji(m.value.toLong()) else m.value }
        }
    }
}
