package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

/**
 * LatticeLmCost の数値核の C++ 版（libnkcore.so、native/core）への受け口。
 *
 * 辺ごとに JNI を呼ぶと境界コストで負けるため、入口はバッチのみ。
 * 既定オフ（[enabled]=false）。FindPath 側で辺をまとめて渡す配線が入るまでは
 * 本番経路からは呼ばれない。.so が無い・読み込みに失敗したら常に false を返し、
 * 呼び出し側は Kotlin 実装に落ちる（結果は変わらない）。
 */
object NativeLatticeLm {
    class TableData(
        val lam: Double, val mu: Double, val omega: Double, val qs: Double,
        val lfloorQ: Int, val zeroWordIndex: Int,
        val wordKeys: IntArray, val wordIdx: IntArray,
        val lp1: ByteArray, val la: ByteArray,
        val pairKeys: IntArray, val pairVals: ByteArray,
    )

    /** OOV分割見積もりが要る辺に C++ 核が返す値。Kotlin 側で計算し直す。 */
    const val FALLBACK: Int = Int.MIN_VALUE
    const val FLAG_NO_PREV: Int = 1
    const val FLAG_MAY_SPLIT: Int = 2

    @Volatile var enabled: Boolean = false

    private val loaded: Boolean by lazy {
        try {
            System.loadLibrary("nkcore")
            true
        } catch (t: Throwable) {
            false
        }
    }

    private var handle: Long = 0
    private var loadedTable: LatticeLmCost.Table? = null

    @Synchronized
    private fun ensure(table: LatticeLmCost.Table): Boolean {
        if (!loaded) return false
        if (loadedTable === table && handle != 0L) return true
        if (handle != 0L) nativeFree(handle)
        val d = table.exportForNative()
        handle = nativeLoad(
            d.lam, d.mu, d.omega, d.qs, d.lfloorQ, d.zeroWordIndex,
            d.wordKeys, d.wordIdx, d.lp1, d.la, d.pairKeys, d.pairVals,
        )
        loadedTable = table
        return handle != 0L
    }

    /**
     * [n] 本の辺の補正をまとめて [out] に書く。成功したら true。
     * [flags] は FLAG_* の組み合わせ。FALLBACK が返った辺は呼び出し側で計算する。
     */
    fun batch(
        table: LatticeLmCost.Table,
        hv: IntArray, hw: IntArray, wi: IntArray, flags: IntArray,
        out: IntArray, n: Int,
    ): Boolean {
        if (!enabled || n <= 0) return false
        val h = synchronized(this) { if (ensure(table)) handle else 0L }
        if (h == 0L) return false
        nativeBatch(h, hv, hw, wi, flags, out, n, LatticeLmCost.uniBeta.toDouble(), LatticeLmCost.muScale.toDouble())
        return true
    }

    @JvmStatic private external fun nativeLoad(
        lam: Double, mu: Double, omega: Double, qs: Double, lfloorQ: Int, zeroWordIndex: Int,
        wordKeys: IntArray, wordIdx: IntArray, lp1: ByteArray, la: ByteArray,
        pairKeys: IntArray, pairVals: ByteArray,
    ): Long

    @JvmStatic private external fun nativeFree(handle: Long)

    @JvmStatic private external fun nativeBatch(
        handle: Long, hv: IntArray, hw: IntArray, wi: IntArray, flags: IntArray,
        out: IntArray, n: Int, uniBeta: Double, muScale: Double,
    )
}
