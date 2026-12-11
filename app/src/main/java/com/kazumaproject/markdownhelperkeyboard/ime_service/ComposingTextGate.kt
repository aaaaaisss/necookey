package com.kazumaproject.markdownhelperkeyboard.ime_service

/**
 * ライブ変換で入力欄（composing）を 1 打鍵につき 1 回だけ変えるための門（2026-12-11、ちらつき対策）。
 *
 * 並べ替え（SUMIRE-LM と後段）が走る入力では、ラティスの 1 位（[base]）をすぐ入力欄に書かずにここで待たせ、
 * 並べ替えの最終 1 位が来たらそれだけを書く。期限（[IMEService] の RERANK_COMPOSING_DEADLINE_MS）までに
 * 来なければ base を書く（その後の最終 1 位は従来どおり 1 回だけ差し替えてよい）。
 * 確定（finishComposingText）が待ちの間に来たら、来ていれば最終 1 位、無ければ base を書いてから確定する。
 *
 * 状態: 待ち（pending あり）か、閉じている（null）。書くのは呼び出し側（IMEService）。スレッドをまたぐので synchronized。
 * 時計は差し替え可能（単体テスト用）。
 */
class ComposingTextGate<T : Any>(private val now: () -> Long) {

    private class Pending<T>(
        val generation: Long,
        val input: String,
        val base: T,
        /** これより前には入力欄を変えない（トグル入力などの従来の保護遅延）。 */
        val notBefore: Long,
        var final: T? = null,
    )

    private var generation = 0L
    private var pending: Pending<T>? = null

    /** [input] のラティス 1 位 [base] を書かずに待つ。前の待ちは捨てる。期限の照合に使う世代を返す。 */
    @Synchronized
    fun arm(input: String, base: T, protectMs: Long): Long {
        generation += 1
        pending = Pending(generation, input, base, now() + protectMs.coerceAtLeast(0L))
        return generation
    }

    @Synchronized
    fun isWaiting(input: String): Boolean = pending?.input == input

    @Synchronized
    fun isWaiting(): Boolean = pending != null

    /**
     * 最終 1 位が出た（書く直前）。待ちならそれを覚え、書く前に待つべき残り ms を返す（保護遅延の残り）。
     * 待ちでなければ 0（従来どおりすぐ書く）。
     */
    @Synchronized
    fun offerFinal(input: String, final: T): Long {
        val p = pending?.takeIf { it.input == input } ?: return 0L
        p.final = final
        return (p.notBefore - now()).coerceAtLeast(0L)
    }

    /** 最終 1 位を書いた（または書かないと決めた）: 待ちを閉じる。 */
    @Synchronized
    fun close(input: String) {
        if (pending?.input == input) pending = null
    }

    /** 期限: 同じ世代がまだ待っていれば、書くもの（最終 1 位があればそれ、無ければ base）を返して閉じる。 */
    @Synchronized
    fun onDeadline(generation: Long): T? {
        val p = pending?.takeIf { it.generation == generation } ?: return null
        pending = null
        return p.final ?: p.base
    }

    /**
     * 並べ替えが何も書かずに終わった（失敗・1 位が変わらない・同じ表示）: まだ待っていれば書くものを返して閉じる。
     * 保護遅延の前なら null を返し、待ちは残す（期限が書く）。
     */
    @Synchronized
    fun release(input: String): T? {
        val p = pending?.takeIf { it.input == input } ?: return null
        if (now() < p.notBefore) return null
        pending = null
        return p.final ?: p.base
    }

    /** 確定の直前: 待っていれば（読み, 書くもの）を返して閉じる。 */
    @Synchronized
    fun flush(): Pair<String, T>? {
        val p = pending ?: return null
        pending = null
        return p.input to (p.final ?: p.base)
    }

    /** ほかの経路が入力欄を書いた・確定した・入力が空になった: 待ちを捨てる（何も書かない）。 */
    @Synchronized
    fun clear() {
        pending = null
    }
}
