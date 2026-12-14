package com.kazumaproject.markdownhelperkeyboard.converter.sumirelm

import kotlin.math.exp
import kotlin.math.min

/**
 * 歯止めの学習版（2026-12-13、提案 A の小さい版）。
 *
 * 歯止め（カタカナ・1 字漢字・ラティス 1 位に戻す 等）が、並べ替えの点の 1 位を別の候補に替えたとき、
 * 10 個の特徴（点差・カタカナ/漢字/ひらがなの数の差・区切りが違うか・ラティス 1 位か 等）のロジスティックで
 * 「点の 1 位に戻すか」を決める。固定の差 1.5 の代わり。固有名詞の歯止めと画面文脈の歯止めはこの後／対象外のまま。
 *
 * 学習: 口語の正解つき 6,000 文（disc-train/pairs/tr12 の 1/3、h57 表と DiscRerank の学習に未使用）を端末と同じ道でダンプし、
 * 歯止めが 1 位を替えた 489 文で学習（カタカナを持ち込む壊しは 4 倍の罰）。tools/eval_hark/guard_learn/。
 * 実測（tools/eval_hark/ev-big.sh、dump gl1）: 固有名詞の歯止めの前に置く既定で big exact 2355 → 2368、in/reg/dia/dev/訂正ログ 変化 0。
 * 模擬では固有名詞の歯止めの後に置くと big 直し 64・壊し 3（約 2416）だが、in で 2 文壊す（とりま→鳥羽、ほたえな→保田）。
 * そのため後に置く方は [overProperNoun]（既定オフ）。
 */
object GuardLearn {
    @Volatile @JvmStatic var enabled: Boolean = true
    @Volatile @JvmStatic var threshold: Double = 0.7
    /** true なら固有名詞の歯止めの後に効かせる（big は大きく伸びるが、ありえない固有名詞を 2 文持ち込む）。既定オフ。 */
    @Volatile @JvmStatic var overProperNoun: Boolean = System.getenv("NK_GUARD_OVER_PN") == "1"
    /**
     * [overProperNoun] のとき、戻した 1 位が固有名詞を持ち込む区間のラティス 1 位が漢字を含まない（かな）なら戻さない
     * （固有名詞の歯止めを前のまま効かせる）。漢字→固有名詞の漢字の置き換えだけ許す。false で無条件（前の overProperNoun）。
     */
    @Volatile @JvmStatic var pnLatticeKanjiOnly: Boolean = System.getenv("NK_GUARD_PN_KANJI") != "0"

    private val W = doubleArrayOf(1.097785, 0.241541, 0.080299, 0.074981, 0.516437, 0.026983, 0.029220, 0.116460, 0.337197, -0.150142)
    private const val B = 0.586469
    private val MU = doubleArrayOf(1.303478, 0.484615, 0.261538, 0.842308, 0.165385, -1.273077, 0.207692, 0.315385, 0.246154, 0.762885)
    private val SD = doubleArrayOf(1.291207, 0.499764, 0.439474, 1.653127, 0.952505, 1.693440, 0.405656, 0.464670, 0.291373, 0.269754)

    private fun kat(s: String) = s.count { it in '\u30A1'..'\u30FA' }
    private fun kan(s: String) = s.count { it in '\u4E00'..'\u9FA0' || it == '々' }
    private fun hir(s: String) = s.count { it in '\u3041'..'\u3096' }
    private fun fold(s: String) = buildString { for (c in s) append(if (c in '\u30A1'..'\u30F6') c - 0x60 else c) }

    internal fun probability(surfaces: List<String>, readings: List<List<String>>, scores: DoubleArray, a: Int, f: Int): Double {
        val sa = surfaces[a]; val sf = surfaces[f]
        val x = doubleArrayOf(
            scores[a] - scores[f],
            if (f == 0) 1.0 else 0.0,
            if (a == 0) 1.0 else 0.0,
            (kat(sa) - kat(sf)).toDouble(),
            (kan(sa) - kan(sf)).toDouble(),
            (hir(sa) - hir(sf)).toDouble(),
            if (readings[a].map { it.length } != readings[f].map { it.length }) 1.0 else 0.0,
            if (fold(sa) == fold(sf)) 1.0 else 0.0,
            min(a, 9) / 9.0,
            sa.length / 20.0,
        )
        var z = B
        for (i in x.indices) z += W[i] * (x[i] - MU[i]) / SD[i]
        return 1.0 / (1.0 + exp(-z))
    }

    /** 歯止めの後の順 [order] の 1 位が点の 1 位でなく、学習の確率が [threshold] を超えれば点の 1 位を先頭にした順。変えないなら null。 */
    fun apply(surfaces: List<String>, readings: List<List<String>>, scores: DoubleArray, order: List<Int>): List<Int>? {
        if (!enabled || order.size < 2) return null
        val a = scores.indices.maxWithOrNull(compareBy<Int> { scores[it] }.thenByDescending { it }) ?: return null
        val f = order[0]
        if (a == f || a !in order) return null
        if (probability(surfaces, readings, scores, a, f) <= threshold) return null
        return listOf(a) + order.filter { it != a }
    }
}
