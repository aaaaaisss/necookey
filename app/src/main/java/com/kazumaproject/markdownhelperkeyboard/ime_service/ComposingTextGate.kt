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
 * 保護遅延は持たない。次の打鍵で読みが変わった古い結果は、読みの照合（この門）と候補トークン・編集世代の
 * 照合（呼び出し側）で書く直前に弾く。入力欄の表示ではなく内部の読みが正なので、最終 1 位をすぐ書いても
 * トグル等の次の打鍵は読み側で処理でき、確定前（composing）のまま置き換わる。
 */
class ComposingTextGate<T : Any> {

    private class Pending<T>(
        val input: String,
        val base: T,
        var final: T? = null,
    )

    private var pending: Pending<T>? = null

    /** [input] のラティス 1 位 [base] を書かずに待つ。前の待ち（古い打鍵）は捨てる。 */
    @Synchronized
    fun arm(input: String, base: T) {
        pending = Pending(input, base)
    }

    @Synchronized
    fun isWaiting(input: String): Boolean = pending?.input == input

    @Synchronized
    fun isWaiting(): Boolean = pending != null

    /** 最終 1 位が出た（書く直前）: 待ちなら覚える。待っていなければ何もしない。 */
    @Synchronized
    fun offerFinal(input: String, final: T) {
        pending?.takeIf { it.input == input }?.final = final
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

    /**
     * 本家 #1642（PendingLiveRanking / finishInterruptedLiveRanking）: 次の打鍵で並べ替えが打ち切られた。
     * 待っていた読みを [next] がそのまま延ばしている（前の読み＋追加のかな）ときだけ、（前の読み, 書くもの）を
     * 1 回だけ返して閉じる。速く打ち続けても入力欄が何も変わらないままにならないようにする。
     * 読みが続いていない（削除・別の読み）・同じ読みのときは何も返さず、待ちもそのまま（次の [arm] が捨てる）。
     */
    @Synchronized
    fun takeInterrupted(next: String): Pair<String, T>? {
        val p = pending ?: return null
        if (p.input.isEmpty() || next.length <= p.input.length || !next.startsWith(p.input)) return null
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
