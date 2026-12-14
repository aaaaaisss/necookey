package com.kazumaproject.markdownhelperkeyboard.ime_service

/**
 * ライブ変換で入力欄（composing）を 1 打鍵につき 1 回だけ変えるための門（2026-12-11 / 12-14、ちらつき対策）。
 *
 * 並べ替え（SUMIRE-LM・DiscRerank・ガード・画面文脈の同音の対など、後段すべて）が走る入力では、ラティスの 1 位
 * （[base]）をすぐ入力欄に書かずにここで待たせ、並べ替えが終わったら最終 1 位だけを書く。期限は無い（遅くても
 * ラティスの 1 位を先に書かない。2026-12-14、期限 100ms で「ラティス→並べ替え」と 2 回変わっていたのをやめた）。
 * 並べ替えが失敗・1 位が変わらない・使えないときは [release] で base を 1 回だけ書く。
 * 確定（finishComposingText）が待ちの間に来たら、来ていれば最終 1 位、無ければ base を書いてから確定する。
 *
 * 状態: 待ち（pending あり）か、閉じている（null）。書くのは呼び出し側（IMEService）。スレッドをまたぐので synchronized。
 * 時計は差し替え可能（単体テスト用）。
 */
class ComposingTextGate<T : Any>(private val now: () -> Long) {

    private class Pending<T>(
        val input: String,
        val base: T,
        /** これより前には入力欄を変えない（トグル入力などの従来の保護遅延）。 */
        val notBefore: Long,
        var final: T? = null,
    )

    private var pending: Pending<T>? = null

    /** [input] のラティス 1 位 [base] を書かずに待つ。前の待ち（古い打鍵）は捨てる。 */
    @Synchronized
    fun arm(input: String, base: T, protectMs: Long) {
        pending = Pending(input, base, now() + protectMs.coerceAtLeast(0L))
    }

    @Synchronized
    fun isWaiting(input: String): Boolean = pending?.input == input

    @Synchronized
    fun isWaiting(): Boolean = pending != null

    /**
     * 最終 1 位が出た（書く直前）。待ちならそれを覚え、書く前に待つべき残り ms を返す（保護遅延の残り）。
     * 待ちでなければ 0（すぐ書く）。
     */
    @Synchronized
    fun offerFinal(input: String, final: T): Long {
        val p = pending?.takeIf { it.input == input } ?: return 0L
        p.final = final
        return (p.notBefore - now()).coerceAtLeast(0L)
    }

    /** [input] を待っているなら、保護遅延の残り ms（[release] の前に待つ）。待っていなければ 0。 */
    @Synchronized
    fun remainingProtect(input: String): Long {
        val p = pending?.takeIf { it.input == input } ?: return 0L
        return (p.notBefore - now()).coerceAtLeast(0L)
    }

    /** 最終 1 位を書いた（または書かないと決めた）: 待ちを閉じる。 */
    @Synchronized
    fun close(input: String) {
        if (pending?.input == input) pending = null
    }

    /**
     * 並べ替えが何も書かずに終わった（失敗・1 位が変わらない・使えない）: まだ [input] を待っていれば
     * 書くもの（最終 1 位があればそれ、無ければ base）を返して閉じる。古い打鍵の [input] なら null。
     */
    @Synchronized
    fun release(input: String): T? {
        val p = pending?.takeIf { it.input == input } ?: return null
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

/**
 * 候補欄（2 段バー・チップ列・従来の候補リスト）の「ラティスの結果」を、並べ替えが終わるまで出さずに持つ（2026-12-14）。
 * 並べ替えの最終結果が出たら [drop] して最終結果だけを出す。失敗・1 位が変わらないなら [take] で持っていた
 * ラティスの結果を 1 回だけ出す。読み（input）が違う＝古い打鍵の結果は取り出せない（新しい [hold] が上書き）。
 */
class HeldCandidateUi<U : Any> {
    private var held: Pair<String, U>? = null

    @Synchronized
    fun hold(input: String, ui: U) {
        held = input to ui
    }

    @Synchronized
    fun isHolding(input: String): Boolean = held?.first == input

    /** [input] のものを持っていれば返して手放す（出すのは呼び出し側）。 */
    @Synchronized
    fun take(input: String): U? {
        val h = held?.takeIf { it.first == input } ?: return null
        held = null
        return h.second
    }

    /** 最終結果を出す・ほかの経路が出した: [input] のものを捨てる。 */
    @Synchronized
    fun drop(input: String) {
        if (held?.first == input) held = null
    }

    @Synchronized
    fun clear() {
        held = null
    }
}
