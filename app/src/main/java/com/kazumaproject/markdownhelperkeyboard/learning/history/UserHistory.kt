package com.kazumaproject.markdownhelperkeyboard.learning.history

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/**
 * 確定履歴の後段（学習と履歴予測、2026-12-11、nk-dia/h1211/DESIGN.md）。純粋 Kotlin（Android・DB に依存しない）。
 *
 * 学習はシステムの順位付け（ラティス・並べ替え）が終わった後の 1 段だけで効く。並べ替えのコードには入らない。
 *
 * 覚えるもの:
 * - 直した区間: 最初に出した変換と確定の差分を、両方の区切りが一致する境目で切った最大区間（読み, 表記）。1 字の区間は隣とつなぐ。
 *   区間ごとに 左右の文脈（直前・直後 [CONTEXT_CHARS] 字の表記、文頭 ^ / 文末 $）・左だけ・右だけ・文脈なし の 4 項目。
 * - 全文: 直して確定した読み全体 → 表記。
 * - 既定のまま確定した区間（覚えている読みが別の表記で確定された）: 「その文脈ではそれ」を同じ形で書く（競合の証拠）。
 * - 予測用: 確定した全文と、先頭から各区切りまでの部分（助詞終わりの途中形は助詞を落とした
 *   完結した語に直して覚え、断片のままの途中形・文の断片の全文は覚えない。[PredictionQuality]。
 *   短い文節の塊「これから」だけは最短の連鎖員として覚える）。
 *   直された形を覚えた予測は確定のたびに落とし、長押し削除（[forget]）は包含連鎖をまとめて落とす。
 *
 * 効かせ方（[rewrite]）: 全文一致ならその表記。ほかは「先頭との違いがすべて覚えた区間で説明できる候補」だけを比べ、違う区間ごとに
 * 学習の重みが先頭の同じ区間の重みより大きいものを 1 つ先頭へ（左右一致 3 > 片側 2 > 文脈なし 1）。片側だけの文脈は、その側に
 * ひらがな以外の字があるときだけ。文脈なしは 読み [UNIGRAM_MIN_READING] 字以上で別の表記を確定したことが無いとき、または
 * 読み [RECENT_MIN_READING] 字以上で [RECENT_MS] 以内に使ったときだけ。
 *
 * 忘れ方: 学習で出した表記を同じ区間で直されたら支えた項目を消す。[revertLast] で直前の確定の書き込みを戻す。LRU（上限あり）、期限なし。
 */
class UserHistory(
    private val itemCapacity: Int = ITEM_CAPACITY,
    private val predictionCapacity: Int = PREDICTION_CAPACITY,
) {
    /** 読みの区間 [start, end) と、その区間の表記。 */
    data class Seg(val start: Int, val end: Int, val surface: String)

    /** 候補: 表記と、読みを隙間なく覆う区間（語でも文節でもよい）。 */
    data class Cand(val surface: String, val segs: List<Seg>)

    /** 学習の項目。left/right が null の側は文脈を見ない。 */
    data class Item(val reading: String, val surface: String, val left: String?, val right: String?)

    class Stat(var time: Long, var count: Int)

    class PredStat(var time: Long, var count: Int, var unused: Int)

    /** 全文の記憶: 表記・時刻・確定した区間（区切りもそのまま再現する）。 */
    data class Whole(val surface: String, val time: Long, val segs: List<Seg>)

    private val items = LinkedHashMap<Item, Stat>()
    private val byReading = HashMap<String, MutableSet<Item>>()
    /** 読み → 確定で使われた表記 → 時刻と回数（競合の証拠。回数は表記好みの競合比に使う）。 */
    private val accepted = LinkedHashMap<String, HashMap<String, Stat>>()
    private val whole = LinkedHashMap<String, Whole>()
    private val symbolPicks = LinkedHashMap<Pair<String, String>, Int>()
    private val predictions = LinkedHashMap<Pair<String, String>, PredStat>()
    /**
     * 予測の索引（h1213 N6）: 読み → 表記 → [predictions] に入った順番号。[predictions] の挿入順と同じ順番号を持つので、
     * 同点のときは今までどおり先に入った方が勝つ。[predictions] を書き換えるところは必ず [predSet]/[predRemove] を通す。
     */
    private val predIndex = java.util.TreeMap<String, HashMap<String, Long>>()
    /**
     * 利用者が候補タップなどで明示的に選んだ（読み, 表記）→ 最後に選んだ時刻（2026-12-30）。1 位をそのまま確定した
     * （素通り）ものや自動直しは入れない。S9 の保護で「1 回でも守る」根拠に使う。保存は "E" 行（古い版は読み飛ばす）。
     */
    private val explicitPicks = LinkedHashMap<Pair<String, String>, Long>()
    /**
     * 頭 [PREDICTION_MAX_BUNSETSU] 文節を超える全文（読み, 表記）を確定した回数（2026-12-30）。長文は一度きりでは予測に
     * 入れず、[PREDICTION_FIXED_PHRASE_MIN_REPEATS] 回繰り返した決まり文句だけを予測に入れる。保存は "L" 行。
     */
    private val longPhraseRepeats = LinkedHashMap<Pair<String, String>, Int>()
    /**
     * チップの区切りの好み（2026-12-31）: （読み, 表記）→ その範囲の区切り（範囲内の相対位置の区間）と時刻。表記は変えずに
     * 区切りだけ直した確定（チップの結合「s|9」→「s9」・分割）から覚え、次回同じ読み・表記の並びに同じ区切りを当てる。
     * 項目（[items]）は数字を含む表記を覚えないが、区切りは表記を変えないので英字・数字混じりも覚える。保存は "B" 行。
     */
    private val boundaryPrefs = LinkedHashMap<Pair<String, String>, Pair<List<Seg>, Long>>()
    /**
     * チップ単位の学習（2027-01-02 設計変更）: 確定したチップ列そのもの（読み, 表記）と
     * 隣り合うチップの遷移（直前チップ → 次チップ）を新しい層で覚える。予測・後続の単位を
     * チップに揃えるためで、旧い断片予測（[predictions]）は捨てずに減衰させて併用する。
     * 保存は "C" 行（チップ）と "T" 行（遷移）。古い版は未知の行を読み飛ばす。
     */
    private val chipCounts = LinkedHashMap<Pair<String, String>, Stat>()
    /** 読み → 表記の集合（前方一致で引くための索引。[chipCounts] の書き換えは必ず [chipPut]/[chipRemove] 経由）。 */
    private val chipIndex = java.util.TreeMap<String, MutableSet<String>>()
    /** 遷移: (直前読み, 直前表記, 読み, 表記)。文頭は直前が ("", "")。 */
    private val chipTransitions = LinkedHashMap<List<String>, Stat>()
    private var predSeq = 0L

    private fun chipPut(key: Pair<String, String>, st: Stat) {
        if (chipCounts.put(key, st) == null) chipIndex.getOrPut(key.first) { HashSet() } += key.second
    }

    private fun chipRemove(key: Pair<String, String>) {
        if (chipCounts.remove(key) == null) return
        val set = chipIndex[key.first] ?: return
        set.remove(key.second)
        if (set.isEmpty()) chipIndex.remove(key.first)
    }

    private fun predSet(key: Pair<String, String>, st: PredStat) {
        if (predictions.put(key, st) == null) predIndex.getOrPut(key.first) { HashMap() }[key.second] = predSeq++
    }

    private fun predRemove(key: Pair<String, String>) {
        if (predictions.remove(key) == null) return
        val m = predIndex[key.first] ?: return
        m.remove(key.second)
        if (m.isEmpty()) predIndex.remove(key.first)
    }

    /** 直前の [learn] が書き換えた値（取り消し用）。key → 前の値（null = 無かった）。 */
    private var journal: MutableList<() -> Unit>? = null
    private var lastJournal: List<() -> Unit> = emptyList()

    val itemCount: Int get() = items.size
    val predictionCount: Int get() = predictions.size
    val isEmpty: Boolean get() = items.isEmpty() && whole.isEmpty() && predictions.isEmpty()

    // ------------------------------------------------------------------ rewrite (post-stage)

    /**
     * 後段: [cands]（システムの順。先頭 = いま出す変換）の先頭を学習で替えるなら、新しい先頭を返す（null = 替えない）。
     * 返す候補は [cands] にあるもの、または先頭に覚えた区間を差し込んだ（全文なら全文の）新しい候補。
     */
    fun rewrite(reading: String, candsIn: List<Cand>, now: Long): Cand? {
        if (reading.isEmpty() || candsIn.isEmpty()) return null
        // 区間が表記を綴っていない・読みを覆っていない候補は 1 区間として扱う（区切りが分からない）。
        val cands = candsIn.map { c ->
            if (covers(reading, c.segs) && c.segs.joinToString("") { it.surface } == c.surface) c
            else Cand(c.surface, listOf(Seg(0, reading.length, c.surface)))
        }
        val top = cands.first()
        whole[reading]?.let { w ->
            if (w.surface == top.surface) return null
            return cands.firstOrNull { it.surface == w.surface }
                ?: Cand(w.surface, w.segs.takeIf { covers(reading, it) } ?: listOf(Seg(0, reading.length, w.surface)))
        }
        if (byReading.isEmpty()) return null
        val pool = ArrayList<Pair<Cand, Int>>()
        cands.take(POOL).forEachIndexed { i, c -> pool += c to i }
        substitutions(reading, top).forEach { pool += it to SUBSTITUTION_RANK }
        var best: Cand? = null
        var bestKey: Triple<Double, Long, Int>? = null
        for ((c, rank) in pool) {
            if (c.surface == top.surface) continue
            val spans = diffSpans(c, top)
            if (spans.isEmpty()) continue
            var gain = 0.0
            var latest = 0L
            var ok = true
            for (sp in spans) {
                val r = reading.substring(sp.start, sp.end)
                val wc = weight(r, c.surface.substring(sp.xa, sp.ya), c.surface, sp.xa, sp.ya, now)
                val wt = weight(r, top.surface.substring(sp.xb, sp.yb), top.surface, sp.xb, sp.yb, now)
                if (wc.first == 0.0 || !greater(wc, wt)) {
                    ok = false
                    break
                }
                gain += wc.first - wt.first
                latest = maxOf(latest, wc.second)
            }
            if (!ok) continue
            val key = Triple(gain, latest, -rank)
            if (bestKey == null || compareKeys(key, bestKey) > 0) {
                bestKey = key
                best = c
            }
        }
        return best
    }

    private fun greater(a: Pair<Double, Long>, b: Pair<Double, Long>): Boolean =
        a.first > b.first || (a.first == b.first && a.second > b.second)

    private fun compareKeys(a: Triple<Double, Long, Int>, b: Triple<Double, Long, Int>): Int =
        compareValuesBy(a, b, { it.first }, { it.second }, { it.third })

    /** 学習の重み（重み, 項目の時刻）。0 = 支えなし。 */
    internal fun weight(r: String, o: String, surface: String, x: Int, y: Int, now: Long): Pair<Double, Long> {
        val keys = byReading[r] ?: return 0.0 to 0L
        val (l, rt) = contextOf(surface, x, y)
        var best = 0.0 to 0L
        for (key in keys) {
            if (key.surface != o || key.left == null && key.right == null) continue
            val st = items[key] ?: continue
            val w = when {
                key.left != null && key.right != null -> if (key.left == l && key.right == rt) W_BOTH else 0.0
                key.left != null -> if (key.left == l && key.left != BOS && !isHiragana(key.left)) W_ONE else 0.0
                else -> if (key.right == rt && key.right != EOS && !isHiragana(key.right!!)) W_ONE else 0.0
            }
            if (w > 0 && greater(w to st.time, best)) best = w to st.time
        }
        if (best.first > 0) return best
        val free = items[Item(r, o, null, null)] ?: return best
        // 競合の回数（同じ読みで別表記を確定した回数の合計）。
        val conflictCount = accepted[r]?.entries?.filter { it.key != o }?.sumOf { it.value.count } ?: 0
        if (notationPreferenceEnabled) {
            // 表記好み（設定で切り替え、既定オフ）: 明示修正（文脈なし項目の回数）が
            // 2 回以上・読み3字以上なら、文脈が変わっても半減期30日で効かせる。
            // 競合は回数比で見る（既定確定1回で永久に止めない）。
            if (r.length >= NOTATION_MIN_READING && free.count >= NOTATION_MIN_EXPLICIT &&
                conflictCount < free.count
            ) {
                val ageMs = (now - free.time).coerceAtLeast(0)
                val decay = Math.pow(0.5, ageMs.toDouble() / NOTATION_HALF_LIFE_MS)
                return W_FREE * decay to free.time
            }
            // それ以外は従来条件。ただし競合も回数比（明示回数未満なら止めない）。
            if (conflictCount >= maxOf(1, free.count)) return best
        } else if (conflictCount > 0) {
            return best
        }
        val long = r.length >= UNIGRAM_MIN_READING
        val recent = r.length >= RECENT_MIN_READING && now - free.time in 0..RECENT_MS
        return if (long || recent) W_FREE to free.time else best
    }

    private fun substitutions(reading: String, top: Cand): List<Cand> {
        val bm = boundsMap(top.segs) ?: return emptyList()
        val pos = bm.keys.sorted()
        val out = ArrayList<Cand>()
        // 先頭の境目の組ごとに覚えた読みを引く（覚えた項目の数に依らず、境目の数の 2 乗で済む）。
        for (i in pos.indices) for (k in i + 1 until pos.size) {
            val a = pos[i]
            val b = pos[k]
            if (b - a > MAX_ITEM_READING) break
            val keys = byReading[reading.substring(a, b)] ?: continue
            val x = bm[a]!!
            val y = bm[b]!!
            for (o in keys.mapTo(LinkedHashSet()) { it.surface }) {
                if (top.surface.substring(x, y) == o) continue
                val segs = top.segs.filter { it.end <= a } + Seg(a, b, o) + top.segs.filter { it.start >= b }
                out += Cand(top.surface.substring(0, x) + o + top.surface.substring(y), segs)
            }
        }
        return out
    }

    // ------------------------------------------------------------------ learning

    /**
     * 確定を覚える。[shown] = 最初に出した変換の区間（ユーザーが見たもの）、[committed] = 確定した区間（チップ）。
     * 区間はどちらも読みを隙間なく覆うこと（覆っていなければ何もしない）。直した区間が 1 つも無ければ既定の確定として扱う。
     */
    fun learn(reading: String, shown: List<Seg>, committed: List<Seg>, now: Long, explicit: List<Seg> = emptyList()) {
        if (reading.isEmpty()) return
        if (!covers(reading, shown) || !covers(reading, committed)) return
        val j = ArrayList<() -> Unit>()
        journal = j
        try {
            learnInternal(reading, shown, committed, now)
            learnBoundaries(reading, shown, committed, now)
            learnChips(reading, shown, committed, now)
            for (seg in explicit) {
                if (seg.start < 0 || seg.end > reading.length || seg.start >= seg.end) continue
                noteExplicitPick(reading.substring(seg.start, seg.end), seg.surface, now)
            }
            // 直された形（変換ミス）を覚えた予測は、確定のたびにまとめて落とす。
            // 一個ずつ長押しで消さなくても、直す行為そのものが掃除になる。
            val shownSurface = shown.joinToString("") { it.surface }
            val committedSurface = committed.joinToString("") { it.surface }
            if (shownSurface != committedSurface) {
                suppressWrongPredictions(reading, shownSurface, committedSurface)
            }
            learnPrediction(reading, committed, now)
        } finally {
            journal = null
            lastJournal = j
        }
    }

    private fun learnInternal(reading: String, shownIn: List<Seg>, committedIn: List<Seg>, now: Long) {
        var shown = shownIn
        var committed = committedIn
        val g = committed.joinToString("") { it.surface }
        var regs = regions(reading, shown, committed)
        val explicit = regs.isNotEmpty()
        if (explicit && g.none { it.isLetterOrDigit() }) {
            // 絵文字・記号だけの表記は全文一致としてだけ、同じものを 2 回選んでから覚える。
            val k = reading to g
            val n = (symbolPicks[k] ?: 0) + 1
            jPut(symbolPicks, k, n)
            if (n >= SYMBOL_MIN_PICKS) jPut(whole, reading, Whole(g, now, committed))
            return
        }
        if (explicit) {
            // 1 字の区間は隣の区間とつないで 2 字以上にする。
            val common = commonBounds(shown, committed)
            val drop = HashSet<Int>()
            for (rg in regs) {
                if (rg.end - rg.start >= MIN_ITEM_READING) continue
                val i = common.indexOf(rg.end)
                if (i >= 0 && i + 1 < common.size) drop += rg.end else if (common.indexOf(rg.start) > 0) drop += rg.start
            }
            if (drop.isNotEmpty()) {
                shown = mergeAt(shown, drop)
                committed = mergeAt(committed, drop)
                regs = regions(reading, shown, committed)
            }
            val shownSurface = shown.joinToString("") { it.surface }
            val sb = boundsMap(shown)!!
            for (rg in regs) {
                // 学習で出した表記を直された → それを支えた項目を消す（同じ文脈のものと文脈なし）。
                val x = sb[rg.start]!!
                val y = sb[rg.end]!!
                val so = shownSurface.substring(x, y)
                val (l, rt) = contextOf(shownSurface, x, y)
                for (key in byReading[rg.reading].orEmpty().toList()) {
                    if (key.surface != so) continue
                    val fits = (key.left == null || key.left == l) && (key.right == null || key.right == rt)
                    if (fits) jRemoveItem(key)
                }
            }
            whole[reading]?.let { if (it.surface != g) jRemove(whole, reading) }
            val cb = boundsMap(committed)!!
            for (rg in regs) {
                val x = cb[rg.start]!!
                val y = cb[rg.end]!!
                val o = g.substring(x, y)
                if (o.isEmpty() || rg.reading.length > MAX_ITEM_READING || o.any { it.isDigit() }) continue
                val (l, rt) = contextOf(g, x, y)
                for (key in listOf(Item(rg.reading, o, l, rt), Item(rg.reading, o, l, null), Item(rg.reading, o, null, rt), Item(rg.reading, o, null, null))) {
                    putItem(key, now)
                }
                acceptedPut(rg.reading, o, now)
            }
            if (reading.length <= MAX_WHOLE_READING) jPut(whole, reading, Whole(g, now, committed))
        } else {
            whole[reading]?.let { if (it.surface == g) jPut(whole, reading, Whole(g, now, committed)) }
        }
        // 覚えている読みが（直していない区間で）確定された: 競合の証拠を書き、同じ表記の項目は新しくする。
        val cb = boundsMap(committed)!!
        val pos = cb.keys.sorted()
        for (i in pos.indices) for (k in i + 1 until pos.size) {
            val a = pos[i]
            val b = pos[k]
            val r = reading.substring(a, b)
            val keys = byReading[r] ?: continue
            if (explicit && regs.any { it.start == a && it.end == b }) continue
            val x = cb[a]!!
            val y = cb[b]!!
            val o = g.substring(x, y)
            acceptedPut(r, o, now)
            val (l, rt) = contextOf(g, x, y)
            val ctxKeys = listOf(Item(r, o, l, rt), Item(r, o, l, null), Item(r, o, null, rt))
            val known = keys.any { it.surface == o }
            for (key in ctxKeys) if (!known || items.containsKey(key)) putItem(key, now)
        }
    }

    /** 半角カナ・句読点/括弧だけの表記は学習しない（絵文字・顔文字は学習する）。 */
    private fun unlearnableSurface(surface: String): Boolean =
        surface.any { it in '\uFF66'..'\uFF9F' } ||
            (surface.isNotEmpty() && surface.all { it in "、。，．,.！？!?・…「」『』（）()ー〜~　 " })

    private fun putItem(key: Item, now: Long) {
        if (unlearnableSurface(key.surface)) return
        val old = items[key]
        jSnapshotItem(key, old)
        if (old == null) {
            items[key] = Stat(now, 1)
            byReading.getOrPut(key.reading) { HashSet() } += key
        } else {
            items.remove(key)
            items[key] = Stat(now, minOf(old.count + 1, MAX_COUNT))
        }
        while (items.size > itemCapacity) {
            val oldest = items.keys.first()
            jSnapshotItem(oldest, items[oldest])
            removeItemRaw(oldest)
        }
    }

    private fun removeItemRaw(key: Item) {
        items.remove(key)
        byReading[key.reading]?.let { set ->
            set.remove(key)
            if (set.isEmpty()) byReading.remove(key.reading)
        }
    }

    private fun jRemoveItem(key: Item) {
        val old = items[key] ?: return
        jSnapshotItem(key, old)
        removeItemRaw(key)
    }

    private fun jSnapshotItem(key: Item, old: Stat?) {
        val copy = old?.let { Stat(it.time, it.count) }
        journal?.add {
            removeItemRaw(key)
            if (copy != null) {
                items[key] = copy
                byReading.getOrPut(key.reading) { HashSet() } += key
            }
        }
    }

    private fun acceptedPut(r: String, o: String, now: Long) {
        val m = accepted[r]
        val before = m?.let { old -> HashMap(old.mapValues { Stat(it.value.time, it.value.count) }) }
        journal?.add { if (before == null) accepted.remove(r) else accepted[r] = before }
        val mm = accepted.remove(r) ?: HashMap()
        val prev = mm[o]
        mm[o] = Stat(now, minOf((prev?.count ?: 0) + 1, MAX_COUNT))
        accepted[r] = mm
        while (accepted.size > itemCapacity) accepted.remove(accepted.keys.first())
    }

    private fun <K, V> jPut(map: LinkedHashMap<K, V>, key: K, value: V) {
        val had = map.containsKey(key)
        val old = map[key]
        journal?.add {
            map.remove(key)
            @Suppress("UNCHECKED_CAST")
            if (had) map[key] = old as V
        }
        map.remove(key)
        map[key] = value
        val cap = if (map === whole) WHOLE_CAPACITY else itemCapacity
        while (map.size > cap) map.remove(map.keys.first())
    }

    private fun <K, V> jRemove(map: LinkedHashMap<K, V>, key: K) {
        if (!map.containsKey(key)) return
        val old = map[key]
        journal?.add {
            @Suppress("UNCHECKED_CAST")
            map[key] = old as V
        }
        map.remove(key)
    }

    /** 直前の [learn] の書き込みをすべて戻す（確定直後の後退）。 */
    fun revertLast() {
        val j = lastJournal
        lastJournal = emptyList()
        for (undo in j.asReversed()) undo()
    }

    /**
     * 長押しの「学習を消す」: この読み・表記の項目・全文を消し、予測は包含連鎖を
     * まとめて消す（「後続語と」を消したら「後続語と予測も」「後続語と予測も下手」も、
     * 長い形「これからしばらくは情報収集」を消したら短い連鎖員「これから」も一緒に。
     * 表示で最良の 1 件だけ見えている連鎖を一個ずつ長押ししなくて済むように）。
     * 消した予測の件数を返す。短い完結した語（「後続語」）は連鎖員ではないので残る。
     */
    fun forget(reading: String, surface: String): Int {
        for (key in byReading[reading].orEmpty().toList()) if (key.surface == surface) removeItemRaw(key)
        if (whole[reading]?.surface == surface) whole.remove(reading)
        accepted[reading]?.remove(surface)
        explicitPicks.remove(reading to surface)
        boundaryPrefs.remove(reading to surface)
        chipRemove(reading to surface)
        chipTransitions.keys.removeAll {
            (it[0] == reading && it[1] == surface) || (it[2] == reading && it[3] == surface)
        }
        longPhraseRepeats.keys.removeAll { (r, s) -> r.startsWith(reading) && s.startsWith(surface) }
        if (reading.isEmpty() || surface.isEmpty()) {
            return if (predictions.containsKey(reading to surface)) {
                predRemove(reading to surface); 1
            } else 0
        }
        val doomed = predictions.keys.filter { (r, s) ->
            (r.startsWith(reading) && s.startsWith(surface)) ||
                (reading.startsWith(r) && surface.startsWith(s) && PredictionQuality.isChainMember(s))
        }
        doomed.forEach { predRemove(it) }
        return doomed.size
    }

    /**
     * 明示修正で結ばれた表記対（読み, 表記, 明示修正回数）。文脈なし項目の回数が
     * 明示修正の回数（既定確定では文脈なし項目は書かれない）。
     * NotationLayer の束ねと ownTendency の供給元。
     */
    fun explicitNotationPairs(minCount: Int = NOTATION_MIN_EXPLICIT): List<Triple<String, String, Int>> =
        items.entries
            .filter { it.key.left == null && it.key.right == null && it.value.count >= minCount }
            .map { Triple(it.key.reading, it.key.surface, it.value.count) }

    /** 自分の表記傾向 0..1: 明示修正回数を競合回数との比で正規化する。 */
    fun ownTendency(reading: String, surface: String): Double {
        val free = items[Item(reading, surface, null, null)] ?: return 0.0
        if (free.count < NOTATION_MIN_EXPLICIT) return 0.0
        val conflictCount = accepted[reading]?.entries
            ?.filter { it.key != surface }?.sumOf { it.value.count } ?: 0
        return free.count.toDouble() / (free.count + conflictCount)
    }

    /**
     * 区切りだけ直した範囲を覚える: 確定の 1 区間が最初の区間の並びをちょうど覆う（結合）、
     * または最初の 1 区間を確定の区間の並びが覆う（分割）。
     * 表記も一緒に変わった場合（結合して s|9 → S9）も、区切りの意図は明示されているので覚える。
     * そのときは確定表記と表示表記の両方をキーにする（次回どちらの表記で割れて出ても当たる）。
     */
    private fun learnBoundaries(reading: String, shown: List<Seg>, committed: List<Seg>, now: Long) {
        fun inner(segs: List<Seg>, a: Int, b: Int) = segs.filter { it.start > a && it.start < b }
        fun tiles(segs: List<Seg>, a: Int, b: Int): List<Seg>? {
            val inside = segs.filter { it.start >= a && it.end <= b }
            return inside.takeIf { it.isNotEmpty() && it.first().start == a && it.last().end == b && it.zipWithNext().all { (x, y) -> x.end == y.start } }
        }
        fun put(a: Int, b: Int, surface: String, segs: List<Seg>) {
            if (b - a < MIN_ITEM_READING || b - a > MAX_ITEM_READING) return
            val key = reading.substring(a, b) to surface
            val rel = segs.map { Seg(it.start - a, it.end - a, it.surface) }
            val old = boundaryPrefs[key]
            journal?.add { if (old == null) boundaryPrefs.remove(key) else boundaryPrefs[key] = old }
            boundaryPrefs.remove(key)
            boundaryPrefs[key] = rel to now
            while (boundaryPrefs.size > itemCapacity) boundaryPrefs.remove(boundaryPrefs.keys.first())
        }
        for (c in committed) {
            if (inner(shown, c.start, c.end).isEmpty()) continue
            val parts = tiles(shown, c.start, c.end) ?: continue
            put(c.start, c.end, c.surface, listOf(c))
            val shownSurface = parts.joinToString("") { it.surface }
            if (shownSurface != c.surface) {
                put(c.start, c.end, shownSurface, listOf(Seg(c.start, c.end, shownSurface)))
            }
        }
        for (s in shown) {
            if (inner(committed, s.start, s.end).isEmpty()) continue
            val parts = tiles(committed, s.start, s.end) ?: continue
            val committedSurface = parts.joinToString("") { it.surface }
            put(s.start, s.end, committedSurface, parts)
            // 分割で表記も変わったときは、表示表記の割り方（表記の切り分け）が分からないので
            // 確定表記のキーだけ覚える。次回その表記で 1 区間になっていれば当たる。
        }
    }

    /** [refineBoundaries] の結果: 新しい区間と、チップの区切りに足す・外す位置（読みの絶対位置）。 */
    data class BoundaryRefinement(val segs: List<Seg>, val addCuts: Set<Int>, val removeCuts: Set<Int>)

    /**
     * 覚えた区切りの好みを区間の並び [segs] に当てる。連続する区間（最大 [BOUNDARY_MAX_WINDOW] 個）の読み・表記が
     * 覚えた範囲と一致すれば、その範囲の区切りを覚えた形にする（長い範囲を優先）。
     *
     * 一般化（2027-01-02）: 覚えた範囲が 1 区間の中に埋まっている場合（「s9は」が 1 区間で出た、
     * 「はs9」が 1 区間で出た）も当てる。読みと表記の両方がその位置で一致するときだけ区間を
     * 割り、覚えた範囲の両端にチップの区切りを足して 1 チップとして切り出す。一致が無ければ null。
     */
    fun refineBoundaries(reading: String, segs: List<Seg>): BoundaryRefinement? {
        if (boundaryPrefs.isEmpty() || segs.isEmpty() || !covers(reading, segs)) return null
        val work = segs.toMutableList()
        val add = HashSet<Int>()
        val remove = HashSet<Int>()
        var matched = false
        var i = 0
        while (i < work.size) {
            // 1) 区間の並びにちょうど当たる場合（従来）。
            var hit = false
            for (j in minOf(work.size, i + BOUNDARY_MAX_WINDOW) - 1 downTo i) {
                val a = work[i].start
                val b = work[j].end
                if (b - a > MAX_ITEM_READING) continue
                val surface = buildString { for (k in i..j) append(work[k].surface) }
                val pref = boundaryPrefs[reading.substring(a, b) to surface]?.first ?: continue
                val learned = pref.map { Seg(it.start + a, it.end + a, it.surface) }
                val cur = (i + 1..j).mapTo(HashSet()) { work[it].start }
                val want = learned.drop(1).mapTo(HashSet()) { it.start }
                work.subList(i, j + 1).clear()
                work.addAll(i, learned)
                remove += cur - want
                add += want
                matched = true
                hit = true
                i += learned.size
                break
            }
            if (hit) continue
            // 2) 1 区間の中に埋まっている場合。区間 [seg] の中で、読みと表記の両方が
            //    覚えた範囲と一致する位置を探す（長い読みを優先）。
            val seg = work[i]
            val sub = findEmbeddedBoundary(reading, seg)
            if (sub == null) {
                i++
                continue
            }
            val (a, b, learned, surfStart, surfEnd) = sub
            val replacement = ArrayList<Seg>()
            if (a > seg.start) replacement += Seg(seg.start, a, seg.surface.substring(0, surfStart))
            replacement += learned
            if (b < seg.end) replacement += Seg(b, seg.end, seg.surface.substring(surfEnd))
            work.removeAt(i)
            work.addAll(i, replacement)
            // 覚えた範囲を 1 チップとして切り出す（両端に区切り、内側は覚えた形）。
            add += a
            add += b
            add += learned.drop(1).map { it.start }
            matched = true
            i += replacement.size
        }
        return if (matched) BoundaryRefinement(work, add, remove) else null
    }

    /**
     * 区間 [seg] の中に埋まった覚えた範囲を探す。当たれば（開始, 終了, 覚えた区間列）。
     * 表記の切り分けが一意に決まる場合だけ: 覚えた表記が区間表記の部分文字列として現れ、
     * その前後の表記の長さが読みの前後の長さと矛盾しない（かな・英数など表記=読みに近い場合と、
     * 区間の頭・尻に付いている場合）。曖昧な場合は当てない。
     */
    private data class EmbeddedBoundary(
        val start: Int, val end: Int, val learned: List<Seg>, val surfStart: Int, val surfEnd: Int,
    )

    private fun findEmbeddedBoundary(reading: String, seg: Seg): EmbeddedBoundary? {
        val segReading = reading.substring(seg.start, seg.end)
        // 打鍵ごとの仕事を bounded にする。長すぎる区間の中の埋め込みは当てない。
        if (segReading.length !in 3..32 || seg.surface.length > 32) return null
        // 長い読みから。範囲は区間の中に完全に入り、区間全体ではない。
        for (len in minOf(MAX_ITEM_READING, segReading.length - 1) downTo MIN_ITEM_READING) {
            for (off in 0..segReading.length - len) {
                if (off == 0 && len == segReading.length) continue
                val subReading = segReading.substring(off, off + len)
                // 表記候補: 区間表記の部分文字列のうち、読みの前後と長さが合うもの。
                // 前の表記長は off 以下（漢字化で縮む）か、表記=読みの恒等の場合に off。
                for (surfStart in 0..seg.surface.length) {
                    // 前の読み off 字に対して表記が surfStart 字: 0 < surfStart <= off か off==0 で 0。
                    if (off == 0 && surfStart != 0) break
                    if (off > 0 && (surfStart == 0 || surfStart > off)) continue
                    for (surfEnd in surfStart + 1..seg.surface.length) {
                        val afterReading = segReading.length - (off + len)
                        val afterSurface = seg.surface.length - surfEnd
                        if (afterReading == 0 && afterSurface != 0) continue
                        if (afterReading > 0 && (afterSurface == 0 || afterSurface > afterReading)) continue
                        val subSurface = seg.surface.substring(surfStart, surfEnd)
                        val pref = boundaryPrefs[subReading to subSurface]?.first ?: continue
                        val a = seg.start + off
                        val learned = pref.map { Seg(it.start + a, it.end + a, it.surface) }
                        // 既にその形（1 区間が覚えた範囲そのもの）なら当てない。
                        if (learned.size == 1 && off == 0 && len == segReading.length) continue
                        return EmbeddedBoundary(a, a + len, learned, surfStart, surfEnd)
                    }
                }
            }
        }
        return null
    }


    // ------------------------------------------------------------------ chip layer (2027-01-02)

    /** チップとして覚えてよいか（半角カナ・句読点のみは除く。読みは上限まで）。 */
    private fun learnableChip(reading: String, surface: String): Boolean =
        reading.isNotEmpty() && reading.length <= MAX_ITEM_READING &&
            surface.isNotEmpty() && !unlearnableSurface(surface)

    /**
     * 確定したチップ列を新しい層に記録する。チップそのものと、隣り合う遷移
     * （文頭 → 先頭チップを含む）。半角カナ・句読点のみのチップは記録せず、
     * その前後の遷移もつながない（句読点を挟んだ遷移を覚えない）。
     */
    private fun learnChips(reading: String, shown: List<Seg>, committed: List<Seg>, now: Long) {
        // 直されたチップ（同じ範囲で表記が変わった）はチップ層からも落とす。
        // 残すと、直したはずの表記が予測に残り続ける。
        for (sh in shown) {
            val fixed = committed.firstOrNull { it.start == sh.start && it.end == sh.end } ?: continue
            if (fixed.surface == sh.surface) continue
            val r = reading.substring(sh.start, sh.end)
            val key = r to sh.surface
            chipCounts[key]?.let { old ->
                val copy = Stat(old.time, old.count)
                journal?.add { chipPut(key, copy) }
                chipRemove(key)
            }
            val doomed = chipTransitions.entries.filter {
                (it.key[0] == r && it.key[1] == sh.surface) ||
                    (it.key[2] == r && it.key[3] == sh.surface)
            }
            for ((tKey, tOld) in doomed) {
                val copy = Stat(tOld.time, tOld.count)
                journal?.add { chipTransitions[tKey] = copy }
                chipTransitions.remove(tKey)
            }
        }
        var prev: Pair<String, String>? = "" to ""
        for (seg in committed) {
            val r = reading.substring(seg.start, seg.end)
            if (!learnableChip(r, seg.surface)) {
                prev = null
                continue
            }
            val key = r to seg.surface
            val old = chipCounts[key]
            val copy = old?.let { Stat(it.time, it.count) }
            journal?.add {
                chipRemove(key)
                if (copy != null) chipPut(key, copy)
            }
            chipRemove(key)
            chipPut(key, Stat(now, minOf((old?.count ?: 0) + 1, MAX_COUNT)))
            while (chipCounts.size > itemCapacity) chipRemove(chipCounts.keys.first())
            prev?.let { (pr, ps) ->
                val tKey = listOf(pr, ps, r, seg.surface)
                val tOld = chipTransitions[tKey]
                val tCopy = tOld?.let { Stat(it.time, it.count) }
                journal?.add {
                    chipTransitions.remove(tKey)
                    if (tCopy != null) chipTransitions[tKey] = tCopy
                }
                chipTransitions.remove(tKey)
                chipTransitions[tKey] = Stat(now, minOf((tOld?.count ?: 0) + 1, MAX_COUNT))
                while (chipTransitions.size > itemCapacity) {
                    chipTransitions.remove(chipTransitions.keys.first())
                }
            }
            prev = key
        }
    }

    /** 助詞チップか（後続の別枠判定。表記が助詞そのものの場合だけ）。 */
    fun isParticleChip(reading: String, surface: String): Boolean =
        surface in PARTICLE_SURFACES && reading in PARTICLE_SURFACES

    /** チップ層の予測 1 件。 */
    data class ChipPrediction(
        val reading: String,
        val surface: String,
        val score: Double,
        /** true = チップ層、false = 旧い断片予測（減衰済み）。 */
        val fromChipLayer: Boolean,
    )

    /**
     * 読み [prefix] で始まるチップの補完候補（チップ層を優先し、旧い断片予測は減衰させて混ぜる）。
     * [prev] は直前チップ（読み to 表記）。遷移の証拠があれば加点する。
     * 助詞で終わる途中形などの断片は出さない（[PredictionQuality]）。
     */
    fun chipPredictions(
        prefix: String,
        prev: Pair<String, String>? = null,
        limit: Int = 6,
        now: Long,
    ): List<ChipPrediction> {
        if (prefix.isEmpty() || limit <= 0) return emptyList()
        val best = LinkedHashMap<String, ChipPrediction>()
        fun offer(cp: ChipPrediction) {
            val old = best[cp.surface]
            if (old == null || cp.score > old.score) best[cp.surface] = cp
        }
        var scanned = 0
        for ((r, surfaces) in chipIndex.tailMap(prefix, true)) {
            if (!r.startsWith(prefix)) break
            // 1 字の接頭辞で全件走査しない（打鍵ごとの仕事を bounded にする）。
            if (++scanned > CHIP_PREDICTION_MAX_SCAN) break
            if (r.length <= prefix.length) continue
            for (surface in surfaces) {
                if (PredictionQuality.fragmentPenalty(surface) >= PredictionQuality.FRAGMENT_THRESHOLD) continue
                val st = chipCounts[r to surface] ?: continue
                // 出して使われなかった回数（predictionIgnored）はチップ層にも効かせる（2027-01-02）。
                val unused = predictions[r to surface]?.unused ?: 0
                var score = predictionScore(PredStat(st.time, st.count, unused), now) + CHIP_LAYER_BONUS
                if (prev != null) {
                    chipTransitions[listOf(prev.first, prev.second, r, surface)]?.let { t ->
                        score += TRANSITION_BONUS + 0.3 * ln(1.0 + t.count)
                    }
                }
                offer(ChipPrediction(r, surface, score, fromChipLayer = true))
            }
        }
        // 旧い断片予測は捨てずに減衰させて併用する（新層が同じ表記を持てば新層が勝つ）。
        for ((r, surface) in predictListOld(prefix, limit * 2, now)) {
            val st = predictions[r to surface] ?: continue
            val score = predictionScore(st, now) -
                PREDICTION_FRAGMENT_WEIGHT * PredictionQuality.fragmentPenalty(surface) -
                OLD_PREDICTION_DECAY
            offer(ChipPrediction(r, surface, score, fromChipLayer = false))
        }
        return best.values.sortedByDescending { it.score }.take(limit)
    }

    /**
     * 文の途中の予測（2027-01-02）: 読みの末尾 1〜[TAIL_MAX_SUFFIX] 字をそれぞれ前方一致の
     * 接頭辞として引き、補完候補を返す。末尾チップの区切りが不安定でも、どこかの長さで当たる。
     * 返り値は（接頭辞の開始位置, 候補）。開始位置が小さい（＝長い接頭辞）ほど証拠は強いので加点する。
     * 出すのはチップ層・旧履歴の学習語だけ（辞書語は呼び出し側が同じ形で足す）。
     */
    fun tailChipPredictions(
        reading: String,
        prevOf: (Int) -> Pair<String, String>?,
        limit: Int = 6,
        now: Long,
    ): List<Pair<Int, ChipPrediction>> {
        if (reading.length < 3 || limit <= 0) return emptyList()
        val best = LinkedHashMap<String, Pair<Int, ChipPrediction>>()
        val maxSuffix = minOf(TAIL_MAX_SUFFIX, reading.length - 1)
        for (suffixLen in maxSuffix downTo 1) {
            val start = reading.length - suffixLen
            if (start < 1) continue
            val suffix = reading.substring(start)
            for (cp in chipPredictions(suffix, prevOf(start), limit, now)) {
                // 補完で読みが伸びる分だけ（同じ読みの言い換えは予測ではない）。
                if (cp.reading.length <= suffixLen) continue
                val scored = cp.copy(score = cp.score + TAIL_SUFFIX_WEIGHT * suffixLen)
                val old = best[cp.surface]
                if (old == null || scored.score > old.second.score) best[cp.surface] = start to scored
            }
        }
        return best.values.sortedByDescending { it.second.score }.take(limit)
    }

    /** 後続語の影計測 1 回分（数字のみ）。 */
    data class SuccessorShadow(
        val total: Int, val hit: Int,
        val particleTotal: Int, val particleHit: Int,
        val contentTotal: Int, val contentHit: Int,
    )

    /**
     * 後続語の影計測（表示はしない）: 確定チップ列の各遷移について、直前チップからの
     * 遷移候補（助詞枠 [SUCCESSOR_PARTICLE_SLOTS] 件・内容語枠 [SUCCESSOR_CONTENT_SLOTS] 件、
     * 頻度と直近で順位付け）に実際に打った次のチップがあったかを数える。
     * 学習する前に呼ぶこと（自分の確定で当たったことにしない）。
     */
    fun successorShadow(committed: List<Seg>, reading: String, now: Long): SuccessorShadow {
        var total = 0; var hit = 0
        var pTotal = 0; var pHit = 0
        var cTotal = 0; var cHit = 0
        var prev: Pair<String, String>? = "" to ""
        for (seg in committed) {
            val r = reading.substring(seg.start, seg.end)
            if (!learnableChip(r, seg.surface)) {
                prev = null
                continue
            }
            val p = prev
            if (p != null && p.first.isNotEmpty()) {
                val candidates = successorCandidates(p, now)
                val isParticle = isParticleChip(r, seg.surface)
                val found = candidates.any { it.first == r && it.second == seg.surface }
                total++; if (found) hit++
                if (isParticle) { pTotal++; if (found) pHit++ } else { cTotal++; if (found) cHit++ }
            }
            prev = r to seg.surface
        }
        return SuccessorShadow(total, hit, pTotal, pHit, cTotal, cHit)
    }

    /**
     * 直前チップ [prev] からの遷移候補。助詞と内容語を別枠で取り、助詞が内容語の枠を食わない。
     * 影計測と将来の後続表示で共用する。
     */
    fun successorCandidates(
        prev: Pair<String, String>,
        now: Long,
        particleSlots: Int = SUCCESSOR_PARTICLE_SLOTS,
        contentSlots: Int = SUCCESSOR_CONTENT_SLOTS,
    ): List<Pair<String, String>> {
        val scored = ArrayList<Triple<Pair<String, String>, Double, Boolean>>()
        for ((key, st) in chipTransitions) {
            if (key[0] != prev.first || key[1] != prev.second) continue
            val next = key[2] to key[3]
            val score = predictionScore(PredStat(st.time, st.count, 0), now)
            scored += Triple(next, score, isParticleChip(next.first, next.second))
        }
        val particles = scored.filter { it.third }
            .sortedByDescending { it.second }.take(particleSlots)
        val contents = scored.filter { !it.third }
            .sortedByDescending { it.second }.take(contentSlots)
        return (particles + contents).map { it.first }
    }

    /** 明示選択の印を付ける（[explicitPicks]）。取り消し（[revertLast]）できるよう journal に積む。 */
    fun noteExplicitPick(reading: String, surface: String, now: Long) {
        if (reading.isEmpty() || surface.isEmpty()) return
        val key = reading to surface
        val old = explicitPicks[key]
        journal?.add { if (old == null) explicitPicks.remove(key) else explicitPicks[key] = old }
        explicitPicks.remove(key)
        explicitPicks[key] = now
        while (explicitPicks.size > itemCapacity) explicitPicks.remove(explicitPicks.keys.first())
    }

    /** 候補タップなどで明示的に選んだことがあるか（素通りの確定・自動直しでは真にならない）。 */
    fun explicitlyChosen(reading: String, surface: String): Boolean = explicitPicks.containsKey(reading to surface)

    fun timesUsed(reading: String, surface: String): Int {
        var n = accepted[reading]?.get(surface)?.count ?: 0
        byReading[reading]?.forEach { item -> if (item.surface == surface) n = maxOf(n, items[item]?.count ?: 0) }
        n = maxOf(n, predictions[reading to surface]?.count ?: 0)
        if (n == 0 && whole[reading]?.surface == surface) n = 1
        return n
    }

    fun knows(reading: String, surface: String): Boolean =
        byReading[reading]?.any { it.surface == surface } == true || whole[reading]?.surface == surface ||
            predictions.containsKey(reading to surface)

    fun clear() {
        items.clear(); byReading.clear(); accepted.clear(); whole.clear(); symbolPicks.clear(); predictions.clear(); predIndex.clear()
        explicitPicks.clear(); longPhraseRepeats.clear(); boundaryPrefs.clear()
        chipCounts.clear(); chipIndex.clear(); chipTransitions.clear()
        lastJournal = emptyList()
    }

    // ------------------------------------------------------------------ prediction

    /**
     * 直された形を覚えた予測を落とす: 読み・表記とも [shown]（直す前の変換）の接頭で、
     * [committed] の接頭でないもの。共有する接頭（直していない部分）は残す。
     */
    private fun suppressWrongPredictions(reading: String, shown: String, committed: String) {
        val doomed = predictions.keys.filter { (r, s) ->
            reading.startsWith(r) && shown.startsWith(s) && !committed.startsWith(s)
        }
        for (key in doomed) {
            val old = predictions[key] ?: continue
            val copy = PredStat(old.time, old.count, old.unused)
            journal?.add { predSet(key, copy) }
            predRemove(key)
        }
    }

    private fun learnPrediction(reading: String, committed: List<Seg>, now: Long) {
        val g = committed.joinToString("") { it.surface }
        if (g.isEmpty() || g.any { it.isDigit() } && g.length <= 4) return
        if (g.all { it.code < 128 } && g.any { it.isDigit() }) return  // パスワード・番号らしいもの
        // 全文は定型・完結した句だけ覚える（繰り返し使う文は予測に出てよい）。
        // 文の断片の全文（「これからしばらくは情報収集して煮詰める」）は覚えない:
        // 覚えると長さ違いの連鎖の最長員になって下段を汚す。変換の全文一致学習は別に残る。
        // 2026-12-30 ユーザー「予測が学習した長い文を丸ごと出すのは意味がない。後続語があるのだから分けて出せばいい」:
        // 予測に覚えるのは頭の [PREDICTION_MAX_BUNSETSU] 文節まで。続きは確定後の後続語が出す。
        if (committed.size <= PREDICTION_MAX_BUNSETSU &&
            PredictionQuality.fragmentPenalty(g) < PredictionQuality.FRAGMENT_THRESHOLD
        ) {
            predPut(reading to g, now)
        } else if (committed.size > PREDICTION_MAX_BUNSETSU &&
            reading.length <= PREDICTION_FIXED_PHRASE_MAX_READING &&
            endsLikePhrase(g)
        ) {
            // 自分の決まり文句（2026-12-30）: 長い全文は一度きりでは覚えず（長文の垂れ流し防止）、同じ全文を
            // [PREDICTION_FIXED_PHRASE_MIN_REPEATS] 回確定したら予測に入れる（回数つきなので長さの上限も越えて出る）。
            // 長い文は内部の助詞・長さで断片らしさの罰が付くので、ここでは繰り返しを証拠にし、文の途中で切れた
            // 形（助詞・読点・て/ば終わり）だけを除く。
            val key = reading to g
            val old = longPhraseRepeats[key]
            journal?.add { if (old == null) longPhraseRepeats.remove(key) else longPhraseRepeats[key] = old }
            val n = (old ?: 0) + 1
            longPhraseRepeats.remove(key)
            longPhraseRepeats[key] = n
            while (longPhraseRepeats.size > WHOLE_CAPACITY) longPhraseRepeats.remove(longPhraseRepeats.keys.first())
            if (predictions.containsKey(key)) {
                predPut(key, now)
            } else if (n >= PREDICTION_FIXED_PHRASE_MIN_REPEATS) {
                journal?.add { predRemove(key) }
                predSet(key, PredStat(now, n, 0))
                while (predictions.size > predictionCapacity) predRemove(predictions.keys.first())
            }
        }
        val cb = boundsMap(committed) ?: return
        for ((index, b) in cb.keys.sorted().withIndex()) {
            if (index > PREDICTION_MAX_BUNSETSU) break  // 0 番目は読みの頭（0）
            if (b < PREDICTION_MIN_CHUNK || b >= reading.length) continue
            val r = reading.substring(0, b)
            val s = g.substring(0, cb[b]!!)
            // 文節境界の途中形（「後続語と」）はそのまま覚えず、助詞を落とした
            // 完結した語（「後続語」）を覚える。落としても断片のままなら覚えない。
            // 落とす先が無い短い文節の塊（「これから」）だけは最短の連鎖員として覚える
            // （表示ではこの 1 件に絞られ、続きは後続候補が担う）。
            val trimmed = PredictionQuality.trimTrailingParticle(r, s)
            val penalty = PredictionQuality.fragmentPenalty(s)
            when {
                trimmed != null ->
                    if (PredictionQuality.fragmentPenalty(trimmed.second) <= PredictionQuality.PARTIAL_MAX_PENALTY) {
                        predPut(trimmed, now)
                    }
                penalty <= PredictionQuality.PARTIAL_MAX_PENALTY ->
                    predPut(r to s, now)
                s.length <= PREDICTION_MAX_CHUNK_SURFACE &&
                    penalty < PredictionQuality.FRAGMENT_THRESHOLD ->
                    predPut(r to s, now)
            }
        }
    }

    /** 文として終わっている（末尾が助詞・読点・て/ば でない。文末の か/ね/よ/わ は可）。 */
    private fun endsLikePhrase(g: String): Boolean {
        if (g.length < 2) return false
        val trailing = PredictionQuality.fragmentPenalty(g) - PredictionQuality.fragmentPenalty(g, forSuccessor = true)
        return trailing < PredictionQuality.CHAIN_MIN_PENALTY || g.last() in "かねよわ"
    }

    /** 自分の決まり文句として予測に入った長い全文か（包含の絞り込みで短い連鎖員に負けさせない）。 */
    private fun isFixedPhrase(key: Pair<String, String>, st: PredStat): Boolean =
        st.count >= PREDICTION_FIXED_PHRASE_MIN_REPEATS && (longPhraseRepeats[key] ?: 0) >= PREDICTION_FIXED_PHRASE_MIN_REPEATS

    private fun predPut(key: Pair<String, String>, now: Long) {
        val old = predictions[key]
        val copy = old?.let { PredStat(it.time, it.count, it.unused) }
        journal?.add {
            predRemove(key)
            if (copy != null) predSet(key, copy)
        }
        predRemove(key)
        predSet(key, PredStat(now, (old?.count ?: 0) + 1, 0))
        while (predictions.size > predictionCapacity) predRemove(predictions.keys.first())
    }

    /**
     * 履歴予測の先頭 1 個（読み to 表記）。null = 出さない。打った読み [PREDICTION_MIN_PREFIX] 字以上、補完で
     * [PREDICTION_MIN_REST] 字以上減り、今の前方一致の続きが履歴で 1 通りだけのとき。
     */
    fun predict(prefix: String): Pair<String, String>? {
        if (prefix.length < PREDICTION_MIN_PREFIX) return null
        if (indexedPrediction) return predictIndexed(prefix)
        var best: Pair<String, String>? = null
        var bestKey: Triple<Boolean, Long, Int>? = null
        val continuations = HashSet<String>()
        for ((key, st) in predictions) {
            val r = key.first
            if (!r.startsWith(prefix) || r.length - prefix.length < PREDICTION_MIN_REST) continue
            if (st.unused > PREDICTION_MAX_UNUSED) continue
            if (st.count < 2 && PredictionQuality.isFragment(key.second)) continue
            continuations += r.substring(0, minOf(r.length, prefix.length + 2))
            if (continuations.size > 1) return null
            val k = Triple(st.count >= 2, st.time, -r.length)
            if (bestKey == null || compareValuesBy(k, bestKey, { it.first }, { it.second }, { it.third }) > 0) {
                bestKey = k
                best = key
            }
        }
        return best
    }

    /** [predict] と同じ答えを、読みの前方一致の範囲だけ見て出す（同点は [predictions] に先に入った方）。 */
    private fun predictIndexed(prefix: String): Pair<String, String>? {
        var best: Pair<String, String>? = null
        var bestKey: Triple<Boolean, Long, Int>? = null
        var bestSeq = Long.MAX_VALUE
        val continuations = HashSet<String>()
        for ((r, surfaces) in predIndex.tailMap(prefix, true)) {
            if (!r.startsWith(prefix)) break
            if (r.length - prefix.length < PREDICTION_MIN_REST) continue
            for ((surface, seq) in surfaces) {
                val key = r to surface
                val st = predictions[key] ?: continue
                if (st.unused > PREDICTION_MAX_UNUSED) continue
                if (st.count < 2 && PredictionQuality.isFragment(surface)) continue
                continuations += r.substring(0, minOf(r.length, prefix.length + 2))
                if (continuations.size > 1) return null
                val k = Triple(st.count >= 2, st.time, -r.length)
                val c = if (bestKey == null) 1 else compareValuesBy(k, bestKey, { it.first }, { it.second }, { it.third })
                if (c > 0 || (c == 0 && seq < bestSeq)) {
                    bestKey = k
                    best = key
                    bestSeq = seq
                }
            }
        }
        return best
    }

    /**
     * 履歴予測の複数件（読み to 表記、使いたい順）。[predict] と違い続きが複数あっても出し、
     * 2字の前方一致から効く。並びは減衰つき頻度（半減期 [PREDICTION_HALF_LIFE_DAYS] 日）＋
     * 直近使用の加点−出して使われなかった回数の罰−断片らしさ（[PredictionQuality]）で、
     * 同じ表記は最上位の1件だけ、包含重複（「後続語と」/「後続語と予測も」/…）は
     * 最良の1件に絞る。一度きりの断片と、古い一度きりは出さない
     * （繰り返し使った文・直近の語は残る）。絞り込みは上限を取る前に行うので、
     * 断片の連なりが枠を食って本当に使いたい語を押し出さない。
     * 予測行の並べ替え（PredictionRanker）で後続語・相手表記と競わせるための供給側。
     */
    fun predictList(prefix: String, limit: Int = 6, now: Long): List<Pair<String, String>> {
        if (prefix.length < PREDICTION_LIST_MIN_PREFIX || limit <= 0) return emptyList()
        // 新しいチップ層を優先する（断片らしいチップは除く）。旧い断片予測は減衰させて後ろに残す。
        val merged = chipPredictions(prefix, prev = null, limit = limit, now = now)
        if (merged.isEmpty()) return predictListOld(prefix, limit, now)
        return merged.map { it.reading to it.surface }
    }

    private fun predictListOld(prefix: String, limit: Int = 6, now: Long): List<Pair<String, String>> {
        if (prefix.length < PREDICTION_LIST_MIN_PREFIX || limit <= 0) return emptyList()
        val scored = ArrayList<Triple<Pair<String, String>, Double, Long>>()
        for ((r, surfaces) in predIndex.tailMap(prefix, true)) {
            if (!r.startsWith(prefix)) break
            if (r.length - prefix.length < PREDICTION_LIST_MIN_REST) continue
            for (surface in surfaces.keys) {
                val st = predictions[r to surface] ?: continue
                // 前に覚えた長い文（3 文節以上）は、繰り返し使った定型（3 回以上）でなければ出さない
                if (r.length > PREDICTION_LIST_MAX_READING && st.count < PREDICTION_FIXED_PHRASE_MIN_REPEATS) continue
                if (st.unused >= PREDICTION_LIST_MAX_UNUSED && st.count < 3) continue
                val penalty = PredictionQuality.fragmentPenalty(surface)
                if (st.count < 2) {
                    // 一度きりの文の断片は予測を汚すだけ。古い一度きりの語も出さない
                    // （変換の後段・全文一致の学習は別に残る）。
                    if (penalty >= PredictionQuality.FRAGMENT_THRESHOLD) continue
                    if (now - st.time > PREDICTION_ONE_OFF_MAX_AGE_MS) continue
                }
                val score = predictionScore(st, now) - PREDICTION_FRAGMENT_WEIGHT * penalty
                scored += Triple(r to surface, score, st.time)
            }
        }
        val ranked = scored
            .sortedWith(
                compareByDescending<Triple<Pair<String, String>, Double, Long>> { it.second }
                    .thenByDescending { it.third }
                    .thenBy { it.first.first.length },
            )
            .distinctBy { it.first.second }
            .map { it.first }
        return PredictionQuality.collapseContained(
            ranked,
            exempt = { key -> predictions[key]?.let { isFixedPhrase(key, it) } == true },
        ) { it.second }.take(limit)
    }

    /** 履歴予測の点数（大きいほど上）: ln(1+減衰後の回数)＋直近加点−未使用の罰。 */
    internal fun predictionScore(st: PredStat, now: Long): Double {
        val ageDays = ((now - st.time).coerceAtLeast(0L)) / 86_400_000.0
        val strength = st.count.coerceAtLeast(1) * 0.5.pow(ageDays / PREDICTION_HALF_LIFE_DAYS)
        val recency = 0.45 * exp(-ageDays / 2.0)
        return ln(1.0 + strength) + recency - 0.55 * st.unused
    }

    /** 出した予測が使われなかった（別の確定をした）。[PREDICTION_MAX_UNUSED] 回を超えたら出さない（次に同じものを確定すれば戻る）。 */
    fun predictionIgnored(reading: String, surface: String) {
        predictions[reading to surface]?.let { it.unused += 1 }
    }

    // ------------------------------------------------------------------ persistence (TSV)

    fun serialize(): String = buildString {
        for ((k, v) in items) appendLine(listOf("I", k.reading, k.surface, k.left.orEmpty(), k.right.orEmpty(), v.time, v.count).joinToString("\t"))
        for ((r, m) in accepted) for ((o, st) in m) appendLine(listOf("A", r, o, st.time, st.count).joinToString("\t"))
        for ((r, v) in whole) appendLine(listOf("W", r, v.surface, v.time, v.segs.joinToString("\u001F") { "${it.start}:${it.end}:${it.surface}" }).joinToString("\t"))
        for ((k, n) in symbolPicks) appendLine(listOf("S", k.first, k.second, n).joinToString("\t"))
        for ((k, v) in predictions) appendLine(listOf("P", k.first, k.second, v.time, v.count, v.unused).joinToString("\t"))
        for ((k, t) in explicitPicks) appendLine(listOf("E", k.first, k.second, t).joinToString("\t"))
        for ((k, n) in longPhraseRepeats) appendLine(listOf("L", k.first, k.second, n).joinToString("\t"))
        for ((k, v) in chipCounts) appendLine(listOf("C", k.first, k.second, v.time, v.count).joinToString("\t"))
        for ((k, v) in chipTransitions) appendLine(listOf("T", k[0], k[1], k[2], k[3], v.time, v.count).joinToString("\t"))
        for ((k, v) in boundaryPrefs) appendLine(
            listOf("B", k.first, k.second, v.second, v.first.joinToString("\u001F") { "${it.start}:${it.end}:${it.surface}" }).joinToString("\t")
        )
    }

    fun loadFrom(text: String) {
        clear()
        for (line in text.lineSequence()) {
            val c = line.split('\t')
            try {
                when (c.firstOrNull()) {
                    "I" -> if (c.size >= 7) {
                        val key = Item(c[1], c[2], c[3].ifEmpty { null }, c[4].ifEmpty { null })
                        items[key] = Stat(c[5].toLong(), c[6].toInt())
                        byReading.getOrPut(key.reading) { HashSet() } += key
                    }
                    "A" -> if (c.size >= 4) accepted.getOrPut(c[1]) { HashMap() }[c[2]] =
                        Stat(c[3].toLong(), c.getOrNull(4)?.toIntOrNull() ?: 1)
                    "W" -> if (c.size >= 4) {
                        val segs = c.getOrNull(4)?.takeIf { it.isNotEmpty() }?.split('\u001F')?.map { p ->
                            val q = p.split(':', limit = 3)
                            Seg(q[0].toInt(), q[1].toInt(), q[2])
                        } ?: listOf(Seg(0, c[1].length, c[2]))
                        whole[c[1]] = Whole(c[2], c[3].toLong(), segs)
                    }
                    "S" -> if (c.size >= 4) symbolPicks[c[1] to c[2]] = c[3].toInt()
                    "B" -> if (c.size >= 5 && c[4].isNotEmpty()) {
                        val segs = c[4].split('\u001F').map { p ->
                            val q = p.split(':', limit = 3)
                            Seg(q[0].toInt(), q[1].toInt(), q[2])
                        }
                        if (covers(c[1], segs)) boundaryPrefs[c[1] to c[2]] = segs to c[3].toLong()
                    }
                    "L" -> if (c.size >= 4) longPhraseRepeats[c[1] to c[2]] = c[3].toInt()
                    "E" -> if (c.size >= 4) explicitPicks[c[1] to c[2]] = c[3].toLong()
                    "P" -> if (c.size >= 6) predSet(c[1] to c[2], PredStat(c[3].toLong(), c[4].toInt(), c[5].toInt()))
                    // チップ層（2027-01-02）。古い版は未知の行として読み飛ばす。
                    "C" -> if (c.size >= 5) chipPut(c[1] to c[2], Stat(c[3].toLong(), c[4].toInt()))
                    "T" -> if (c.size >= 7) chipTransitions[listOf(c[1], c[2], c[3], c[4])] =
                        Stat(c[5].toLong(), c[6].toInt())
                }
            } catch (e: NumberFormatException) {
                // 壊れた行は捨てる
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    internal data class Region(val start: Int, val end: Int, val reading: String)

    internal data class Span(val start: Int, val end: Int, val xa: Int, val ya: Int, val xb: Int, val yb: Int)

    companion object {
        /** 予測を読みの索引で引く（h1213 N6、答えは同じ）。false で従来の全件の走査。 */
        @JvmStatic
        @Volatile
        var indexedPrediction: Boolean = true
        const val ITEM_CAPACITY = 20_000
        const val PREDICTION_CAPACITY = 20_000
        const val WHOLE_CAPACITY = 5_000
        const val CONTEXT_CHARS = 3
        const val W_BOTH = 3.0
        const val W_ONE = 2.0
        const val W_FREE = 1.0
        const val UNIGRAM_MIN_READING = 5
        const val RECENT_MIN_READING = 3
        const val RECENT_MS = 30 * 60 * 1000L
        /** 表記好み学習（明示修正2回以上・半減期30日・競合は回数比）。設定で切り替え、既定オフ。 */
        @JvmStatic
        @Volatile
        var notationPreferenceEnabled: Boolean = false
        const val NOTATION_MIN_READING = 3
        const val NOTATION_MIN_EXPLICIT = 2
        const val NOTATION_HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000
        const val MIN_ITEM_READING = 2
        const val MAX_ITEM_READING = 16
        const val MAX_WHOLE_READING = 64
        const val SYMBOL_MIN_PICKS = 2
        const val MAX_COUNT = 1_000
        const val POOL = 50
        const val SUBSTITUTION_RANK = 10_000
        const val PREDICTION_MIN_PREFIX = 4
        const val PREDICTION_MIN_REST = 2
        const val PREDICTION_MIN_CHUNK = 2
        /** 途中形でも覚える短い文節の塊（「これから」）の表記の上限。 */
        const val PREDICTION_MAX_CHUNK_SURFACE = 5
        const val PREDICTION_MAX_UNUSED = 0
        /** [predictList] 用: 2字から、補完で1字でも減れば出す。 */
        const val PREDICTION_LIST_MIN_PREFIX = 2
        const val PREDICTION_LIST_MIN_REST = 1
        /** 予測に覚える頭の文節数（続きは後続語）。 */
        const val PREDICTION_MAX_BUNSETSU = 2
        /** 長い全文（3 文節以上）を自分の決まり文句として予測に入れる確定回数（[PREDICTION_LIST_MAX_READING] 超でも出る回数）。 */
        const val PREDICTION_FIXED_PHRASE_MIN_REPEATS = 3
        /** [refineBoundaries] で一度に見る連続区間の数の上限。 */
        const val BOUNDARY_MAX_WINDOW = 6
        /** チップ層の加点（旧い断片予測より優先する）。 */
        const val CHIP_LAYER_BONUS = 0.8
        /** 旧い断片予測の減衰（捨てずに弱める）。 */
        const val OLD_PREDICTION_DECAY = 0.7
        /** 直前チップからの遷移の証拠の加点。 */
        const val TRANSITION_BONUS = 1.2
        /** 末尾予測で見る接尾辞の最大長。 */
        const val TAIL_MAX_SUFFIX = 8
        const val CHIP_PREDICTION_MAX_SCAN = 2_000
        /** 末尾予測で接尾辞が長いほど付ける加点（1字あたり）。 */
        const val TAIL_SUFFIX_WEIGHT = 0.15
        /** 後続候補の助詞枠・内容語枠（助詞が内容語を押し出さない）。 */
        const val SUCCESSOR_PARTICLE_SLOTS = 3
        const val SUCCESSOR_CONTENT_SLOTS = 5
        val PARTICLE_SURFACES = setOf(
            "は", "が", "を", "に", "へ", "と", "も", "で", "や", "か", "ね", "よ", "わ", "の",
            "から", "まで", "より", "だけ", "しか", "ほど", "など", "って", "けど", "ので", "のに",
        )
        /** 決まり文句として数える全文の読みの上限（それより長い文は数えない）。 */
        const val PREDICTION_FIXED_PHRASE_MAX_READING = 40
        /** 繰り返していない予測で出す読みの長さの上限。 */
        const val PREDICTION_LIST_MAX_READING = 10
        const val PREDICTION_LIST_MAX_UNUSED = 3
        const val PREDICTION_HALF_LIFE_DAYS = 21.0
        /** [predictList] の並びで断片らしさ（[PredictionQuality.fragmentPenalty]）にかける重み。 */
        const val PREDICTION_FRAGMENT_WEIGHT = 0.8
        /** 一度きりの履歴予測を出す期限。これより古い一度きりは出さない。 */
        const val PREDICTION_ONE_OFF_MAX_AGE_MS = 45L * 24 * 60 * 60 * 1000
        const val BOS = "^"
        const val EOS = "$"

        fun isHiragana(s: String): Boolean = s.all { it in '\u3040'..'\u309f' || it == 'ー' }

        internal fun contextOf(surface: String, x: Int, y: Int): Pair<String, String> {
            val l = if (x > 0) surface.substring(maxOf(0, x - CONTEXT_CHARS), x) else BOS
            val r = if (y < surface.length) surface.substring(y, minOf(surface.length, y + CONTEXT_CHARS)) else EOS
            return l to r
        }

        /** 読みの境目 → 表記の位置（各区間の境目すべて）。区間が隙間なく続いていなければ null。 */
        internal fun boundsMap(segs: List<Seg>): Map<Int, Int>? {
            val m = LinkedHashMap<Int, Int>()
            m[0] = 0
            var x = 0
            var pos = 0
            for (s in segs) {
                if (s.start != pos || s.end <= s.start) return null
                x += s.surface.length
                m[s.end] = x
                pos = s.end
            }
            return m
        }

        internal fun covers(reading: String, segs: List<Seg>): Boolean =
            segs.isNotEmpty() && boundsMap(segs) != null && segs.last().end == reading.length

        internal fun commonBounds(a: List<Seg>, b: List<Seg>): List<Int> {
            val ba = boundsMap(a) ?: return emptyList()
            val bb = boundsMap(b) ?: return emptyList()
            return ba.keys.filter { it in bb }.sorted()
        }

        /** 最初に出した変換と確定が違う最大区間（両方の境目で切る、隣り合う違いはつなぐ）。 */
        internal fun regions(reading: String, shown: List<Seg>, committed: List<Seg>): List<Region> {
            val bs = boundsMap(shown) ?: return emptyList()
            val bc = boundsMap(committed) ?: return emptyList()
            val s = shown.joinToString("") { it.surface }
            val g = committed.joinToString("") { it.surface }
            val common = bs.keys.filter { it in bc }.sorted()
            val out = ArrayList<Region>()
            for ((p, q) in common.zipWithNext()) {
                if (s.substring(bs[p]!!, bs[q]!!) == g.substring(bc[p]!!, bc[q]!!)) continue
                val last = out.lastOrNull()
                if (last != null && last.end == p) out[out.size - 1] = Region(last.start, q, reading.substring(last.start, q))
                else out += Region(p, q, reading.substring(p, q))
            }
            return out
        }

        internal fun diffSpans(a: Cand, b: Cand): List<Span> {
            val ba = boundsMap(a.segs) ?: return emptyList()
            val bb = boundsMap(b.segs) ?: return emptyList()
            val common = ba.keys.filter { it in bb }.sorted()
            val out = ArrayList<Span>()
            for ((p, q) in common.zipWithNext()) {
                if (a.surface.substring(ba[p]!!, ba[q]!!) == b.surface.substring(bb[p]!!, bb[q]!!)) continue
                val last = out.lastOrNull()
                if (last != null && last.end == p) out[out.size - 1] = last.copy(end = q, ya = ba[q]!!, yb = bb[q]!!)
                else out += Span(p, q, ba[p]!!, ba[q]!!, bb[p]!!, bb[q]!!)
            }
            return out
        }

        internal fun mergeAt(segs: List<Seg>, drop: Set<Int>): List<Seg> {
            val out = ArrayList<Seg>()
            for (s in segs) {
                val last = out.lastOrNull()
                if (last != null && s.start in drop) out[out.size - 1] = Seg(last.start, s.end, last.surface + s.surface)
                else out += s
            }
            return out
        }
    }
}
