package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import java.io.File
import kotlin.random.Random

// 実表 lc_np1m.slc で Kotlin 核（Table.correction の数値部分を配列ループで再現）と
// C++ バッチ核を比べ、結果一致とバッチサイズ別の1辺あたり時間を出す。
// 実行: java -Djava.library.path=<libnkcore.so の場所> -cp ... com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.NativeLatticeLmBenchKt <lc_np1m.slc>
fun main(args: Array<String>) {
    val table = LatticeLmCost.load(File(args[0]).inputStream())
    val d = table.exportForNative()
    println("words=${table.wordCount} pairs=${table.pairCount}")

    // 実在する語ハッシュから辺を作る（既知語どうし＋一部OOV）
    val known = ArrayList<Int>()
    for (k in d.wordKeys) if (k != 0) known.add(k)
    val rnd = Random(42)
    val n = 200_000
    val hv = IntArray(n); val hw = IntArray(n); val wi = IntArray(n); val flags = IntArray(n)
    for (i in 0 until n) {
        hv[i] = known[rnd.nextInt(known.size)]
        if (i % 10 == 9) { hw[i] = rnd.nextInt(); wi[i] = -1; flags[i] = 0 }
        else { hw[i] = known[rnd.nextInt(known.size)]; wi[i] = table.wordIndex(hw[i]); flags[i] = 0 }
    }

    // Kotlin 核（Table.correction の既知/OOV無分割経路と同じ計算）
    fun kotlinBatch(out: IntArray, m: Int) {
        for (i in 0 until m) {
            val lp1w = if (wi[i] >= 0) d.lp1[wi[i]].toInt() else d.lfloorQ
            val vi = table.wordIndex(hv[i])
            var lpq = (if (vi >= 0) d.la[vi].toInt() else 0) + lp1w
            if (wi[i] >= 0 && vi >= 0) {
                val p = table.pairValue(LatticeLmCost.pairKey(hv[i], hw[i]))
                if (p != Int.MIN_VALUE) lpq = p
            }
            val oov = if (wi[i] >= 0) 0.0 else d.omega
            out[i] = Math.rint(d.lam * (-lpq / d.qs) + d.mu + oov).toInt()
        }
    }

    val outK = IntArray(n); val outC = IntArray(n)
    kotlinBatch(outK, n)
    NativeLatticeLm.enabled = true
    check(NativeLatticeLm.batch(table, hv, hw, wi, flags, outC, n)) { "native batch failed (.so missing?)" }
    var mismatch = 0
    for (i in 0 until n) if (outK[i] != outC[i]) mismatch++
    println("mismatch=$mismatch / $n")

    fun bench(name: String, m: Int, f: () -> Unit) {
        repeat(3) { f() }
        val reps = maxOf(1, 2_000_000 / m)
        val t0 = System.nanoTime()
        repeat(reps) { f() }
        val ns = (System.nanoTime() - t0).toDouble() / reps / m
        println("$name batch=$m  ${"%.1f".format(ns)} ns/edge")
    }
    for (m in intArrayOf(1, 16, 64, 256, 1024, 200_000)) {
        bench("kotlin", m) { kotlinBatch(outK, m) }
        bench("native", m) { NativeLatticeLm.batch(table, hv, hw, wi, flags, outC, m) }
    }
}
