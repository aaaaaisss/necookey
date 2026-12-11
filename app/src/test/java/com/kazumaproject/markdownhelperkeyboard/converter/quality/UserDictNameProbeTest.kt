package com.kazumaproject.markdownhelperkeyboard.converter.quality

import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DiscRerank
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TopicCue
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateRerankers
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.io.File

/**
 * 診断（2026-12-11）: ユーザー辞書の人名が 1 位に来るか。NK_UDPROBE_OUT に書く（無ければ skip）。
 * lc+rr = 実機相当（LatticeLmCost.userDictNeutral 既定 true）、ud0 = 修正前、nolc = ラティス LM なし（参考）。
 */
class UserDictNameProbeTest {
    @Test
    fun probe() {
        val outPath = System.getenv("NK_UDPROBE_OUT")
        assumeTrue(!outPath.isNullOrBlank())
        val out = StringBuilder()
        val words = listOf(
            UserWord(1, "山田太朗", "やまだたろう", 0, 4000),
            UserWord(2, "悠星", "ゆうせい", 0, 4000),
            UserWord(3, "鈴木雄星", "すずきゆうせい", 0, 4000),
            UserWord(4, "瑠夏", "るか", 0, 4000),
        )
        val dc = DeviceConfigConversion(useNgram = true, utDict = true)
        runBlocking {
            whenever(dc.userDict.commonPrefixSearchInUserDict(any())).thenAnswer { inv ->
                val s = inv.getArgument<String>(0); words.filter { s.startsWith(it.reading) }
            }
            whenever(dc.userDict.exactMatchesForConversion(any())).thenAnswer { inv ->
                val s = inv.getArgument<String>(0); words.filter { s == it.reading }
            }
        }
        val engine = dc.newEngine()
        val lcFile = DeviceConfigConversion.latticeTableFile()
        val lc = lcFile?.inputStream()?.use { LatticeLmCost.load(it) }
        val reranker = System.getenv("NK_RERANK_DIR")?.takeIf { it.isNotBlank() }?.let { CandidateRerankers.load(File(it)) }
        val a = DeviceConfigConversion.assetsDir()
        File(a, "disc_rerank").takeIf { it.isDirectory }?.let { p ->
            File(p, "dv.i8").inputStream().use { t -> File(p, "dv.tsv").inputStream().use { m -> DiscRerank.load(t, m) } }
        }
        File(a, "topic_vec").takeIf { it.isDirectory }?.let { p ->
            File(p, "words.txt").inputStream().use { w -> File(p, "vec.i8").inputStream().use { v -> TopicCue.load(w, v) } }
        }
        out.append("lc=${lcFile} reranker=${reranker != null}\n")
        val readings = (System.getenv("NK_UDPROBE_IN")?.split(',') ?: listOf(
            "やまだたろう", "ゆうせい", "すずきゆうせい", "るか",
            "やまだたろうです", "ゆうせいがきた", "きょうはゆうせいとあう", "やまだたろうさんにれんらくした",
            "るかとあそぶ", "すずきゆうせいです",
            // ユーザー語が文中の別の語をのみ込まないか（るか・ゆうせい を含むがユーザー語ではない読み）
            "どうするかな", "あるかもしれない", "わかるかな", "ゆうせいてき", "ゆうせいみんえいか", "やまだたろうかな",
        ))
        val configs = listOf(
            "lc+rr" to { LatticeLmCost.table = lc; LatticeLmCost.userDictNeutral = true; SumireLmGate.properNounGuard = true; DiscRerank.latMargin = 2.0; DiscRerank.enabled = true },
            "lc+rr ud0" to { LatticeLmCost.userDictNeutral = false },
            "lc oov0 ud0" to { LatticeLmCost.oovSplit = 0 },
            "nolc" to { LatticeLmCost.table = null; LatticeLmCost.oovSplit = LatticeLmCost.DEFAULT_OOV_SPLIT; LatticeLmCost.userDictNeutral = true },
        )
        for ((name, apply) in configs) {
            apply()
            out.append("## $name\n")
            for (r in readings) {
                val segs = LinkedHashMap<String, List<CandidateConversionSegment>>()
                val res = runBlocking { dc.conversion(engine, r, SumireLmGate.POOL_SIZE, segs) }
                val seen = HashSet<String>()
                val pool = res.candidates.filter { it.length.toInt() == r.length && seen.add(it.string) }
                val top5 = pool.take(5).joinToString(" | ") { "${it.string}(t${it.type},${it.score})" }
                val d = if (reranker != null && !name.startsWith("lc oov") && name != "nolc") SumireLmGate.rerank(reranker, r, "", res.candidates, { c -> segs[c.string].orEmpty() }) else null
                val udIdx = pool.indexOfFirst { it.type.toInt() == 28 }
                out.append("$r\tlattice=${pool.firstOrNull()?.string}\trerank=${d?.top?.string ?: "-"}\tudRank=$udIdx\t$top5\n")
            }
        }
        LatticeLmCost.table = null
        File(outPath!!).writeText(out.toString())
    }
}
