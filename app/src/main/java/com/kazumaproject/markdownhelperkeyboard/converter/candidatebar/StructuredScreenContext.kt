package com.kazumaproject.markdownhelperkeyboard.converter.candidatebar

import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon

/**
 * 画面文脈の構造化（最終案 §4.1、2026-12-27）。
 *
 * 画面文字列を丸ごと使うのをやめ、アクセシビリティ木のノード単位で
 * 役割・相手/自分・位置・新しさを持たせる。UI文言は [ScreenNodeFilter] で落とし、
 * 本文・見出し・ラベルだけを残す。保存はせず、メモリ内のみ（期限は呼び出し側）。
 */
enum class ScreenRole { EDITOR, MESSAGE, HEADING, LABEL, UI, UNKNOWN }
enum class ScreenSide { PARTNER, SELF, UNKNOWN }
enum class ExpressionSource { EDITOR, PARTNER, SELF, COMMIT, SCREEN_UNKNOWN }

/** 相手/自分判定の根拠（診断で内訳を見るため。保存はしない）。 */
enum class SideReason { VIEW_ID, BUBBLE_EDGE, FULL_WIDTH_CHAT, LABEL_EDGE, META_ADJACENT, NAME_ADJACENT, CONFLICT, QUOTE, NONE }

data class ScreenNodeSnapshot(
    val text: String,
    val role: ScreenRole,
    val side: ScreenSide,
    val clickable: Boolean,
    val editable: Boolean,
    val focused: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val capturedAt: Long,
    val order: Int,
    /** 相手/自分判定の確からしさ 0..1（不明は 0）。表記同調など強い用途は高いものだけ使う。 */
    val sideConfidence: Double = 0.0,
    val sideReason: SideReason = SideReason.NONE,
) {
    val centerX: Int get() = if (left >= 0 && right > left) (left + right) / 2 else -1
    val width: Int get() = if (right > left) right - left else -1
}

object StructuredScreenContext {
    const val MAX_CHARS = 6000

    /** 構造化の結果と品質（落としたUI数を含む。診断はこれを使う）。 */
    data class Result(val snapshots: List<ScreenNodeSnapshot>, val quality: ScreenQuality)

    private class Cand(
        val node: ScreenNodeFilter.Node,
        val text: String,
        val role: ScreenRole,
        val order: Int,
        val isNameLabel: Boolean = false,
    )

    private enum class MetaKind { TIME, READ }
    private class Meta(val node: ScreenNodeFilter.Node, val kind: MetaKind)

    /**
     * ノード列を構造化する（2026-12-28 見直し）。
     *
     * 実機診断で partner_rate=0.000 だった原因は、全幅の相手本文（AIチャット等）が
     * 「全幅＝左右で決められない」で全部 UNKNOWN になっていたことと、同じ文言の
     * 親（全幅）・子（吹き出し幅）重複で先に来た全幅側だけ残っていたこと。
     * 判定は2パス: まず画面全体の証拠（右寄り吹き出しの有無・入力欄の有無・
     * viewId の手がかり）を見てチャット画面らしいかを決め、それから各ノードを
     * 辺の寄り（左端/右端）・吹き出し容器の位置・viewId で判定する。
     * 全幅の左寄り本文は、チャット証拠があるときだけ相手（弱い確信）にする。
     * 記事・文書（入力欄だけ・右寄りなし）では不明のままにして、表記同調で
     * 自分の文章に寄せる事故を避ける。
     */
    fun analyze(
        nodes: List<ScreenNodeFilter.Node>,
        screenWidth: Int = -1,
        screenLeft: Int = 0,
        screenTop: Int = 0,
        screenHeight: Int = -1,
        editorPresent: Boolean = false,
        now: Long = System.currentTimeMillis(),
        maxChars: Int = MAX_CHARS,
    ): Result {
        var droppedUi = 0
        val cands = ArrayList<Cand>()
        val metas = ArrayList<Meta>()
        for ((index, n) in nodes.withIndex()) {
            val name = ScreenNodeFilter.nameOfDescription(n.text)
            val text = (name ?: n.text).trim()
            if (text.isEmpty()) continue
            // 時刻・既読はUIとして落とす前に、側判定の隣接証拠としてだけ保持する（本文には入れない）。
            metaKindOf(text)?.let { metas += Meta(n, it) }
            val kind = if (name != null) ScreenNodeFilter.Kind.LABEL else ScreenNodeFilter.kindOf(n)
            if (kind == ScreenNodeFilter.Kind.UI && !n.editable) { droppedUi++; continue }
            val role = roleOf(n, kind, text, screenTop, screenHeight)
            cands += Cand(n, text, role, index, isNameLabel = name != null)
        }
        // 同じ文言の重複は、位置情報が一番よいもの（狭い＝吹き出し寄りが分かる）を残す。
        // 親コンテナ（全幅）と子テキスト（吹き出し幅）の両方に同じ文がある形が典型。
        val deduped = cands.groupBy { if (it.role == ScreenRole.EDITOR) "\u0000editor${it.order}" else it.text }
            .values.map { group -> group.maxByOrNull { geometryScore(it.node, screenWidth, screenLeft) }!! }
            .sortedBy { it.order }
        // 画面全体の証拠（チャットらしいか）
        val selfBubbles = deduped.count {
            (it.role == ScreenRole.MESSAGE || it.role == ScreenRole.LABEL) &&
                edgeSide(it.node, screenWidth, screenLeft)?.first == ScreenSide.SELF
        }
        val viewIdSides = deduped.count { viewIdSide(it.node) != null }
        // 全幅本文を相手にするのは強いチャット証拠（自分吹き出し/viewId側）があるときだけ。
        // 入力欄＋本文だけでは記事・全幅の自分文まで相手に誤帰属する（影評価で汚染の主因）。
        val chatEvidence = selfBubbles > 0 || viewIdSides > 0
        // 文字数の上限では新しい（下にある）ものを残す（ScreenNodeFilter.select と同じ向き）。
        // 前は上から詰めていたので、長い画面では一番下の新着の吹き出しが構造化・表現バンクから
        // 落ち、表記同調・S9 相手文だけ古い画面を見ていた（2026-12-29）。出力の順は画面の順。
        val keep = BooleanArray(deduped.size)
        var budget = maxChars
        for (i in deduped.indices.reversed()) {
            val c = deduped[i]
            if (c.role == ScreenRole.EDITOR) { keep[i] = true; continue }
            if (c.text.length > budget) continue
            keep[i] = true
            budget -= c.text.length
        }
        val out = ArrayList<ScreenNodeSnapshot>()
        for ((index, c) in deduped.withIndex()) {
            if (!keep[index]) continue
            val (side, conf, reason) = inferSideWithVotes(c, deduped, metas, screenWidth, screenLeft, chatEvidence)
            out += ScreenNodeSnapshot(
                text = c.text, role = c.role, side = side,
                clickable = c.node.clickable, editable = c.node.editable, focused = c.node.focused,
                left = c.node.left, top = c.node.top, right = c.node.right, bottom = c.node.bottom,
                capturedAt = now, order = c.order,
                sideConfidence = conf, sideReason = reason,
            )
        }
        return Result(out, quality(out, droppedUi, rawNodes = nodes.size,
            editorPresent = editorPresent, chatEvidence = chatEvidence, screenWidth = screenWidth, screenLeft = screenLeft))
    }

    fun fromNodes(
        nodes: List<ScreenNodeFilter.Node>,
        screenWidth: Int = -1,
        now: Long = System.currentTimeMillis(),
        maxChars: Int = MAX_CHARS,
    ): List<ScreenNodeSnapshot> = analyze(nodes, screenWidth = screenWidth, now = now, maxChars = maxChars).snapshots

    private fun roleOf(
        n: ScreenNodeFilter.Node, kind: ScreenNodeFilter.Kind, text: String,
        screenTop: Int, screenHeight: Int,
    ): ScreenRole = when {
        n.editable -> ScreenRole.EDITOR
        // 見出しは明示フラグか、画面上部（高さの12%以内）の短いラベルだけ。
        // 従来は top<=200px 固定で、画面上部の相手メッセージまで見出しになり相手判定から外れていた。
        n.heading -> ScreenRole.HEADING
        kind == ScreenNodeFilter.Kind.BODY -> ScreenRole.MESSAGE
        kind == ScreenNodeFilter.Kind.LABEL &&
            screenHeight > 0 && n.top >= screenTop && n.top - screenTop <= screenHeight * 0.12 &&
            text.length <= 40 -> ScreenRole.HEADING
        kind == ScreenNodeFilter.Kind.LABEL -> ScreenRole.LABEL
        else -> ScreenRole.UNKNOWN
    }

    /** 位置の良さ（重複時に残す方を選ぶ）。狭くて辺に寄っているほど高い。 */
    private fun geometryScore(n: ScreenNodeFilter.Node, screenWidth: Int, screenLeft: Int): Double {
        val g = geometry(n, screenWidth, screenLeft) ?: return 0.0
        return (1.0 - g.widthRatio) + maxOf(0.0, 0.5 - kotlin.math.abs(g.centerRatio - 0.5))
    }

    private data class Geometry(val leftRatio: Double, val rightRatio: Double) {
        val widthRatio: Double get() = rightRatio - leftRatio
        val centerRatio: Double get() = (leftRatio + rightRatio) / 2
    }

    /** 文字ノードと吹き出し容器のうち、寄りが分かる方（狭い方）の位置。 */
    private fun geometry(n: ScreenNodeFilter.Node, screenWidth: Int, screenLeft: Int): Geometry? {
        if (screenWidth <= 0) return null
        fun of(l: Int, r: Int): Geometry? =
            if (r > l) Geometry((l - screenLeft).toDouble() / screenWidth, (r - screenLeft).toDouble() / screenWidth) else null
        val own = of(n.left, n.right)
        val container = of(n.containerLeft, n.containerRight)
        return when {
            own == null -> container
            container == null -> own
            container.widthRatio < own.widthRatio - 0.05 -> container
            else -> own
        }
    }

    /** 辺の寄りだけで決まる相手/自分（吹き出し型）。決まらなければ null。 */
    private fun edgeSide(n: ScreenNodeFilter.Node, screenWidth: Int, screenLeft: Int): Pair<ScreenSide, Double>? {
        val g = geometry(n, screenWidth, screenLeft) ?: return null
        if (g.widthRatio >= 0.92) return null // 全幅は辺では決めない（チャット証拠側で扱う）
        return when {
            // 左端に張り付き、右側に余白がある＝相手の吹き出し
            g.leftRatio <= 0.20 && g.rightRatio <= 0.85 && g.centerRatio < 0.50 ->
                ScreenSide.PARTNER to (0.95 - g.leftRatio).coerceIn(0.65, 0.95)
            // 右端に張り付き、左側に余白がある＝自分の吹き出し
            g.rightRatio >= 0.80 && g.leftRatio >= 0.15 && g.centerRatio > 0.50 ->
                ScreenSide.SELF to (0.95 - (1.0 - g.rightRatio)).coerceIn(0.65, 0.95)
            g.centerRatio < 0.40 -> ScreenSide.PARTNER to 0.60
            g.centerRatio > 0.60 -> ScreenSide.SELF to 0.60
            else -> null
        }
    }

    private val SELF_ID_TOKENS = setOf("self", "me", "mine", "outgoing", "sent", "own", "user", "sender")
    private val PARTNER_ID_TOKENS = setOf(
        "partner", "other", "incoming", "received", "assistant", "bot", "opponent", "receiver", "ai",
    )

    /** resource-id の語からの相手/自分（message_user / assistant_bubble 等）。無ければ null。 */
    fun viewIdSide(n: ScreenNodeFilter.Node): ScreenSide? {
        for (id in listOf(n.viewId, n.containerViewId)) {
            if (id.isEmpty()) continue
            val tokens = id.substringAfterLast('/').split(Regex("[^A-Za-z]+"))
                .flatMap { it.split(Regex("(?<=[a-z])(?=[A-Z])")) }
                .map { it.lowercase() }.toSet()
            val self = tokens.any { it in SELF_ID_TOKENS }
            val partner = tokens.any { it in PARTNER_ID_TOKENS }
            if (self xor partner) return if (self) ScreenSide.SELF else ScreenSide.PARTNER
        }
        return null
    }

    private val TIME_RE = Regex("""^\d{1,2}:\d{2}$""")
    private val READ_RE = Regex("""^(既読|未読|送信済み|配信済み|既読済み)(\s*\d+)?$""")
    private val QUOTE_ID_TOKENS = setOf("quote", "quoted", "citation")

    private fun metaKindOf(text: String): MetaKind? = when {
        TIME_RE.matches(text) -> MetaKind.TIME
        READ_RE.matches(text) -> MetaKind.READ
        else -> null
    }

    private fun idTokens(id: String): Set<String> =
        id.substringAfterLast('/').split(Regex("[^A-Za-z]+"))
            .flatMap { it.split(Regex("(?<=[a-z])(?=[A-Z])")) }
            .map { it.lowercase() }.toSet()

    private fun isQuoteNode(n: ScreenNodeFilter.Node): Boolean =
        idTokens(n.viewId).any { it in QUOTE_ID_TOKENS } ||
            idTokens(n.containerViewId).any { it in QUOTE_ID_TOKENS }

    /**
     * 証拠の投票で相手/自分を決める（2026-12-29、影評価の提案判定を移植）。
     * viewId・辺・時刻/既読の隣接・名前ラベルの隣接・全幅を重み付きで合算し、
     * 両側に強い証拠が割れたら不明へ降格する（誤帰属は文脈なしより悪いため）。
     * 引用ブロックは吹き出し主の発話として数えない。
     */
    private fun inferSideWithVotes(
        c: Cand, all: List<Cand>, metas: List<Meta>,
        screenWidth: Int, screenLeft: Int, strongChat: Boolean,
    ): Triple<ScreenSide, Double, SideReason> {
        val n = c.node
        if (c.role != ScreenRole.MESSAGE && c.role != ScreenRole.LABEL && c.role != ScreenRole.HEADING) {
            return Triple(ScreenSide.UNKNOWN, 0.0, SideReason.NONE)
        }
        if (isQuoteNode(n)) return Triple(ScreenSide.UNKNOWN, 0.0, SideReason.QUOTE)
        val unit = if (screenWidth > 0) screenWidth / 1000.0 else 1.0
        var partner = 0.0
        var self = 0.0
        var reason = SideReason.NONE
        var reasonWeight = 0.0
        fun vote(side: ScreenSide, weight: Double, r: SideReason) {
            if (side == ScreenSide.PARTNER) partner += weight else if (side == ScreenSide.SELF) self += weight
            if (weight > reasonWeight) { reasonWeight = weight; reason = r }
        }
        viewIdSide(n)?.let { vote(it, 3.0, SideReason.VIEW_ID) }
        val edge = edgeSide(n, screenWidth, screenLeft)
        edge?.let { (side, conf) ->
            vote(side, if (conf >= 0.65) 3.0 else 0.8,
                if (c.role == ScreenRole.LABEL) SideReason.LABEL_EDGE else SideReason.BUBBLE_EDGE)
        }
        // 時刻/既読の隣接: 既読が左・時刻が左＝自分、時刻が右＝相手。
        if (n.right > n.left) {
            for (m in metas) {
                val mn = m.node
                if (mn.right <= mn.left) continue
                if (mn.top > n.bottom + 40 * unit || mn.bottom < n.top - 40 * unit) continue
                when {
                    mn.right <= n.left + 10 * unit ->
                        vote(ScreenSide.SELF, if (m.kind == MetaKind.READ) 3.0 else 1.5, SideReason.META_ADJACENT)
                    mn.left >= n.right - 10 * unit && m.kind == MetaKind.TIME ->
                        vote(ScreenSide.PARTNER, 1.5, SideReason.META_ADJACENT)
                }
            }
            // 名前/アバターの隣接（上・左に揃う短いラベル）は相手への投票。
            for (lab in all) {
                if (lab === c || lab.role != ScreenRole.LABEL) continue
                val ln = lab.node
                if (ln.right <= ln.left) continue
                val shortLabel = lab.isNameLabel ||
                    (!ln.clickable && lab.text.length <= 16 && lab.text.none { it in "。、！？!?" } &&
                        (screenWidth <= 0 || ln.right - ln.left <= screenWidth * 0.40))
                if (!shortLabel) continue
                val above = ln.bottom <= n.top + 10 * unit && n.top - ln.bottom <= 90 * unit
                val leftAligned = kotlin.math.abs(ln.left - n.left) <= 140 * unit || ln.right <= n.left
                val sameRowLeft = ln.right <= n.left + 10 * unit && ln.top < n.bottom && ln.bottom > n.top
                if ((above && leftAligned) || sameRowLeft) {
                    vote(ScreenSide.PARTNER, 2.0, SideReason.NAME_ADJACENT)
                    break
                }
            }
        }
        // 全幅の左寄り本文は強いチャット証拠があるときだけ弱い相手投票。
        val g = geometry(n, screenWidth, screenLeft)
        if (strongChat && c.role == ScreenRole.MESSAGE && edge == null && viewIdSide(n) == null &&
            g != null && g.leftRatio <= 0.12 && g.widthRatio >= 0.80
        ) {
            vote(ScreenSide.PARTNER, 0.7, SideReason.FULL_WIDTH_CHAT)
        }
        if (partner == 0.0 && self == 0.0) return Triple(ScreenSide.UNKNOWN, 0.0, SideReason.NONE)
        val weaker = minOf(partner, self)
        val stronger = maxOf(partner, self)
        if (weaker >= 2.0 && stronger < 2.0 * weaker) {
            return Triple(ScreenSide.UNKNOWN, 0.3, SideReason.CONFLICT)
        }
        val margin = kotlin.math.abs(partner - self)
        val conf = 0.5 + 0.45 * margin / (margin + 2.0)
        return Triple(if (partner > self) ScreenSide.PARTNER else ScreenSide.SELF, conf, reason)
    }

    fun inferSide(
        n: ScreenNodeFilter.Node, role: ScreenRole, screenWidth: Int,
        screenLeft: Int = 0, chatEvidence: Boolean = false,
    ): Triple<ScreenSide, Double, SideReason> =
        inferSideWithVotes(Cand(n, n.text, role, 0), emptyList(), emptyList(), screenWidth, screenLeft, chatEvidence)

    /**
     * 画面品質（2026-12-27、2026-12-28 拡張）。
     * 相手/自分が推定できた割合、UIノイズ率、文らしい本文の割合に加え、
     * 判定根拠の内訳と全幅率・位置不明率を出す。数字だけ保存する診断用。
     */
    data class ScreenQuality(
        val partnerNodes: Int,
        val selfNodes: Int,
        val unknownSideNodes: Int,
        val labelNodes: Int,
        /** 入力ノードのうちUI文言として落とした割合（0..1）。 */
        val uiNoiseRatio: Double,
        /** 本文ノードのうち文らしい（かな比率が高い）割合（0..1）。 */
        val sentenceLikeRatio: Double,
        val partnerStrongNodes: Int = 0,
        val partnerWeakNodes: Int = 0,
        val messageNodes: Int = 0,
        val droppedUiNodes: Int = 0,
        val rawNodes: Int = 0,
        val editorPresent: Boolean = false,
        val chatEvidence: Boolean = false,
        /** 本文のうち全幅（幅92%以上）の割合。相手判定が落ちる主因の監視用。 */
        val fullWidthRatio: Double = 0.0,
        /** 本文・ラベルのうち位置が取れた割合。 */
        val boundsKnownRatio: Double = 0.0,
    ) {
        /** 相手の発話が取れているか（表記同調・文脈委任の前提）。 */
        val hasPartner: Boolean get() = partnerNodes > 0
        val hasPartnerStrong: Boolean get() = partnerStrongNodes > 0
    }

    fun quality(
        snapshots: List<ScreenNodeSnapshot>,
        droppedUiNodes: Int = 0,
        rawNodes: Int = 0,
        editorPresent: Boolean = false,
        chatEvidence: Boolean = false,
        screenWidth: Int = -1,
        screenLeft: Int = 0,
    ): ScreenQuality {
        val messages = snapshots.filter { it.role == ScreenRole.MESSAGE }
        val sentenceLike = messages.count { snap ->
            val kana = snap.text.count { it in 'ぁ'..'ゖ' || it in 'ァ'..'ヺ' }
            snap.text.isNotEmpty() && kana.toDouble() / snap.text.length >= 0.3
        }
        val total = if (rawNodes > 0) rawNodes else snapshots.size + droppedUiNodes
        val sideTargets = snapshots.filter {
            it.role == ScreenRole.MESSAGE || it.role == ScreenRole.LABEL || it.role == ScreenRole.HEADING
        }
        val boundsKnown = sideTargets.count { it.right > it.left }
        val fullWidth = if (screenWidth > 0) {
            messages.count { it.right > it.left && (it.right - it.left) >= screenWidth * 0.92 }
        } else {
            0
        }
        return ScreenQuality(
            partnerNodes = snapshots.count { it.side == ScreenSide.PARTNER },
            selfNodes = snapshots.count { it.side == ScreenSide.SELF },
            unknownSideNodes = snapshots.count { it.side == ScreenSide.UNKNOWN },
            labelNodes = snapshots.count { it.role == ScreenRole.LABEL },
            uiNoiseRatio = if (total > 0) droppedUiNodes.toDouble() / total else 0.0,
            sentenceLikeRatio = if (messages.isNotEmpty()) {
                sentenceLike.toDouble() / messages.size
            } else {
                0.0
            },
            partnerStrongNodes = snapshots.count { it.side == ScreenSide.PARTNER && it.sideConfidence >= 0.65 },
            partnerWeakNodes = snapshots.count { it.side == ScreenSide.PARTNER && it.sideConfidence < 0.65 },
            messageNodes = messages.size,
            droppedUiNodes = droppedUiNodes,
            rawNodes = total,
            editorPresent = editorPresent,
            chatEvidence = chatEvidence,
            fullWidthRatio = if (messages.isNotEmpty()) fullWidth.toDouble() / messages.size else 0.0,
            boundsKnownRatio = if (sideTargets.isNotEmpty()) boundsKnown.toDouble() / sideTargets.size else 0.0,
        )
    }

    fun sourceOf(s: ScreenNodeSnapshot): ExpressionSource = when {
        s.role == ScreenRole.EDITOR -> ExpressionSource.EDITOR
        s.side == ScreenSide.PARTNER -> ExpressionSource.PARTNER
        s.side == ScreenSide.SELF -> ExpressionSource.SELF
        else -> ExpressionSource.SCREEN_UNKNOWN
    }
}

/**
 * 表現バンク（最終案 §4.2）。画面・相手・確定の表現そのものを、出典・時刻・距離つきで持つ。
 * 候補化はまだせず、素性（一致の段階化・キャップ付き）としてだけ使う影評価用。
 * 漢字直後のひらがな並び（学校いった の いった）も表現として拾い、1字漢字も対象にする。
 */
class ExpressionBank(
    var capturedAt: Long,
    private val entries: Map<String, Entry>,
) {
    data class Entry(
        val surface: String,
        val source: ExpressionSource,
        val side: ScreenSide,
        var capturedAt: Long,
        val order: Int,
        val baseWeight: Double,
    )

    val size: Int get() = entries.size

    /** 画面が不変だったとき、期限だけ延ばす（作り直し省略用）。 */
    fun retime(now: Long) {
        capturedAt = now
        for (e in entries.values) e.capturedAt = now
    }
    fun surfaces(): Set<String> = entries.keys

    /** 相手（または入力欄）由来の表現だけ。表記同調の材料は相手側に限る。 */
    fun partnerSurfaces(now: Long): Set<String> =
        if (now - capturedAt > TTL_MS) {
            emptySet()
        } else {
            entries.values
                .filter { it.source == ExpressionSource.PARTNER || it.source == ExpressionSource.EDITOR }
                .mapTo(HashSet()) { it.surface }
        }
    fun entry(surface: String): Entry? = entries[surface]

    /** 表現 [surface] の一致素性（0..1、期限で減衰）。完全一致のみ。 */
    fun feature(surface: String, now: Long): Double {
        val e = entries[surface] ?: return 0.0
        val age = (now - e.capturedAt).coerceAtLeast(0)
        if (age > TTL_MS) return 0.0
        val decay = 1.0 - age.toDouble() / TTL_MS * 0.5
        return (e.baseWeight * decay).coerceIn(0.0, 1.0)
    }

    /**
     * 候補の語列への加点素性。隣接トークンの連結（最大3つ）でも一致を見る
     * （学校/いっ/た に対して表現 いった が当たる。トークン分割に左右されないため）。
     * 重なる一致は二重に数えず、合計にキャップを付ける（二重計上防止）。
     */
    fun candidateFeature(tokens: List<String>, now: Long, cap: Double = CAP): Double {
        data class Hit(val start: Int, val end: Int, val value: Double)
        val hits = ArrayList<Hit>()
        for (i in tokens.indices) {
            val sb = StringBuilder()
            for (j in i until minOf(tokens.size, i + 3)) {
                sb.append(tokens[j])
                val v = feature(sb.toString(), now)
                if (v > 0.0) hits += Hit(i, j + 1, v)
            }
        }
        val used = BooleanArray(tokens.size)
        var sum = 0.0
        // 同じ値なら短い区間を先に取る（学校いった 全体で飽和させず、学校＋いった と数える）
        for (h in hits.sortedWith(compareByDescending<Hit> { it.value }.thenBy { it.end - it.start })) {
            if ((h.start until h.end).any { used[it] }) continue
            for (k in h.start until h.end) used[k] = true
            sum += h.value
            if (sum >= cap) return cap
        }
        return sum.coerceAtMost(cap)
    }

    companion object {
        const val TTL_MS = 3 * 60 * 1000L
        const val CAP = 1.0
        const val MAX_ENTRIES = 8000
        private const val MAX_SURFACE = 12

        fun fromSnapshots(snapshots: List<ScreenNodeSnapshot>, now: Long): ExpressionBank {
            val map = LinkedHashMap<String, Entry>()
            for (s in snapshots) {
                if (s.role == ScreenRole.UI) continue
                val source = StructuredScreenContext.sourceOf(s)
                // 相手/自分の確信が弱いもの（全幅チャット推定）は重みを落とす
                val scale = if (s.side == ScreenSide.UNKNOWN) 1.0 else 0.5 + 0.5 * s.sideConfidence
                addText(map, s.text, source, s.side, s.capturedAt, s.order, scale)
            }
            return ExpressionBank(now, map)
        }

        fun fromTexts(
            texts: List<String>,
            source: ExpressionSource = ExpressionSource.SCREEN_UNKNOWN,
            now: Long = System.currentTimeMillis(),
        ): ExpressionBank {
            val map = LinkedHashMap<String, Entry>()
            texts.forEachIndexed { i, t -> addText(map, t, source, ScreenSide.UNKNOWN, now, i) }
            return ExpressionBank(now, map)
        }

        private fun baseWeight(source: ExpressionSource): Double = when (source) {
            ExpressionSource.EDITOR -> 1.0
            ExpressionSource.COMMIT -> 0.95
            ExpressionSource.PARTNER -> 0.9
            ExpressionSource.SELF -> 0.7
            ExpressionSource.SCREEN_UNKNOWN -> 0.5
        }

        private fun addText(
            map: MutableMap<String, Entry>,
            text: String,
            source: ExpressionSource,
            side: ScreenSide,
            at: Long,
            order: Int,
            weightScale: Double = 1.0,
        ) {
            for (surface in extractExpressions(text)) {
                if (map.size >= MAX_ENTRIES && surface !in map) continue
                val w = baseWeight(source) * weightScale
                val old = map[surface]
                if (old == null || w > old.baseWeight) {
                    map[surface] = Entry(surface, source, side, at, order, w)
                }
            }
        }

        /**
         * 表現の抽出。句読点・空白で切り、漢字/かな/カタカナ/英数字の並びから
         * 全体と部分表現（漢字+ひらがな、漢字直後のひらがな、1字漢字、カタカナ語）を拾う。
         */
        fun extractExpressions(text: String): Set<String> {
            val out = LinkedHashSet<String>()
            // ひらがなの語は ContextLexicon と同じ切り分けで拾う（学校いった の いった、
            // かわいいね の かわいい。見ている の ている のような送り仮名断片は拾わない）。
            out += ContextLexicon.hiraganaWordsOf(text, includeAfterKanjiCompound = true)
            var i = 0
            while (i < text.length) {
                if (!isExpressionChar(text[i])) { i++; continue }
                var j = i + 1
                while (j < text.length && isExpressionChar(text[j])) j++
                val run = text.substring(i, j)
                addRun(out, run)
                i = j
            }
            return out
        }

        private fun addRun(out: MutableSet<String>, run: String) {
            if (run.length in 2..MAX_SURFACE) out += run
            var i = 0
            while (i < run.length) {
                val c = run[i]
                when {
                    isKanji(c) -> {
                        out += c.toString() // 1字漢字
                        var j = i + 1
                        while (j < run.length && isKanji(run[j])) j++
                        if (j - i in 2..MAX_SURFACE) out += run.substring(i, j)
                        // 漢字+ひらがな（学校いった、溜める）。直後のひらがなだけ（いった）は
                        // 漢字2字以上の直後で送り仮名型でないときだけ（見ている の ている、
                        // 美味しかった の しかった、橋を渡った の った を表現にしない）。
                        var k = j
                        while (k < run.length && isHiragana(run[k])) k++
                        if (k > j) {
                            if (k - i in 2..MAX_SURFACE) out += run.substring(i, k)
                            val tail = run.substring(j, k)
                            if (j - i >= 2 && tail.length in 3..MAX_SURFACE &&
                                !ContextLexicon.isOkuriganaLikeKana(tail)
                            ) {
                                out += tail
                            }
                        }
                        i = j
                    }
                    isKatakana(c) || c == 'ー' -> {
                        var j = i + 1
                        while (j < run.length && (isKatakana(run[j]) || run[j] == 'ー')) j++
                        if (j - i in 2..MAX_SURFACE) out += run.substring(i, j)
                        i = j
                    }
                    isHiragana(c) -> {
                        // ひらがなの並び全体は表現にしない（あめがふってきた 型の断片汚染）。
                        // 語として切り分けたものは extractExpressions 冒頭で入っている。
                        var j = i + 1
                        while (j < run.length && isHiragana(run[j])) j++
                        i = j
                    }
                    else -> { // 英数字
                        var j = i + 1
                        while (j < run.length && run[j].isLetterOrDigit() && !isJapanese(run[j])) j++
                        if (j - i in 2..MAX_SURFACE) out += run.substring(i, j)
                        i = j
                    }
                }
            }
        }

        private fun isKanji(c: Char) = c in '一'..'鿿' || c == '々'
        private fun isHiragana(c: Char) = c in 'ぁ'..'ゖ'
        private fun isKatakana(c: Char) = c in 'ァ'..'ヺ'
        private fun isJapanese(c: Char) = isKanji(c) || isHiragana(c) || isKatakana(c)
        private fun isExpressionChar(c: Char) = isJapanese(c) || c == 'ー' || c.isLetterOrDigit()
    }
}
