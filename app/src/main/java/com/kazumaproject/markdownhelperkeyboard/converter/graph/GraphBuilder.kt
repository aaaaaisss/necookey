package com.kazumaproject.markdownhelperkeyboard.converter.graph

import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistoryStage
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeAttributes
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.graph.NodeProvenance
import com.kazumaproject.hiraToKata
import com.kazumaproject.markdownhelperkeyboard.converter.Other.BOS
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTable
import com.kazumaproject.markdownhelperkeyboard.converter.trace.GraphNodeTrace
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHalfWidthAscii
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.PosMapper
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class GraphBuilder {

    internal data class CachedGraph(
        val input: String,
        val signature: Int,
        val graph: MutableMap<Int, MutableList<Node>>,
        /** 同じ入力の再利用で構築時の副作用（ScreenNames・文脈加点の状態表示）を再現するための記録（null = forget）。 */
        val screenNameMatches: List<ScreenNames.Match>? = null,
        val contextBonusApplied: Boolean = false,
        val contextBonusWords: List<String> = emptyList(),
    )

    internal class IncrementalGraph(
        override var reusedThroughEndIndex: Int,
        override val conversionSignature: Int,
        override var forwardDpReusableThroughEndIndex: Int = reusedThroughEndIndex,
    ) : LinkedHashMap<Int, MutableList<Node>>(), IncrementalGraphMetadata {
        override var buildToken: Any? = null
    }

    @Volatile
    private var cachedGraph: CachedGraph? = null

    /** この構築で使う画面文脈の語の集合（[ContextLexicon]、constructGraph の最初に 1 回取る）。 */
    private var contextLexicon: ContextLexicon? = null
    /** この構築で文脈ノード加点が付いたノードがあったか。 */
    private var contextBonusApplied = false
    /** この構築で語そのものの加点が付いた表記（設定の状態表示用、数件だけ）。 */
    private val contextBonusWords = LinkedHashSet<String>()

    private var systemUserYomiTrie: LOUDSWithTermId? = null
    private var systemUserTangoTrie: LOUDS? = null
    private var systemUserTokenArray: TokenArray? = null
    private var systemUserSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorIsLeafYomi: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorTangoLBS: SuccinctBitVector? = null

    private var englishReadingYomiTrie: LOUDSWithTermId? = null
    private var englishReadingTangoTrie: LOUDS? = null
    private var englishReadingTokenArray: TokenArray? = null
    private var englishReadingSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var englishReadingSuccinctBitVectorIsLeafYomi: SuccinctBitVector? = null
    private var englishReadingSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var englishReadingSuccinctBitVectorTangoLBS: SuccinctBitVector? = null

    fun updateSystemUserDictionary(
        yomiTrie: LOUDSWithTermId?,
        tangoTrie: LOUDS?,
        tokenArray: TokenArray?,
        succinctBitVectorLBSYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafYomi: SuccinctBitVector?,
        succinctBitVectorTokenArray: SuccinctBitVector?,
        succinctBitVectorTangoLBS: SuccinctBitVector?,
    ) {
        cachedGraph = null
        systemUserYomiTrie = yomiTrie
        systemUserTangoTrie = tangoTrie
        systemUserTokenArray = tokenArray
        systemUserSuccinctBitVectorLBSYomi = succinctBitVectorLBSYomi
        systemUserSuccinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi
        systemUserSuccinctBitVectorTokenArray = succinctBitVectorTokenArray
        systemUserSuccinctBitVectorTangoLBS = succinctBitVectorTangoLBS
    }

    fun updateEnglishReadingDictionary(
        yomiTrie: LOUDSWithTermId?,
        tangoTrie: LOUDS?,
        tokenArray: TokenArray?,
        succinctBitVectorLBSYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafYomi: SuccinctBitVector?,
        succinctBitVectorTokenArray: SuccinctBitVector?,
        succinctBitVectorTangoLBS: SuccinctBitVector?,
    ) {
        cachedGraph = null
        englishReadingYomiTrie = yomiTrie
        englishReadingTangoTrie = tangoTrie
        englishReadingTokenArray = tokenArray
        englishReadingSuccinctBitVectorLBSYomi = succinctBitVectorLBSYomi
        englishReadingSuccinctBitVectorIsLeafYomi = succinctBitVectorIsLeafYomi
        englishReadingSuccinctBitVectorTokenArray = succinctBitVectorTokenArray
        englishReadingSuccinctBitVectorTangoLBS = succinctBitVectorTangoLBS
    }

    /**
     * グラフにノードを追加または更新する。
     * 同じ終了位置に【同じ単語】かつ【同じ品詞ID(l/r)】のノードが既に存在する場合、
     * 新しいノードのスコアが既存のノードよりも良ければ（低ければ）置き換える。
     * 品詞IDが異なる場合は、別のノードとしてリストに追加する。
     *
     * @param graph グラフ全体
     * @param endIndex ノードの終了インデックス
     * @param newNode 追加する新しいノード
     */
    private fun addOrUpdateNode(
        graph: MutableMap<Int, MutableList<Node>>,
        endIndex: Int,
        newNode: Node,
        mode: GraphNodeDedupMode,
        trace: MutableList<GraphNodeTrace>?,
        input: String,
        source: String,
    ) {
        val reusedThroughEndIndex = (graph as? IncrementalGraph)?.reusedThroughEndIndex ?: -1
        if (endIndex <= reusedThroughEndIndex) return
        newNode.provenance = newNode.provenance or NodeProvenance.fromSource(source)
        applyContextBonus(newNode, source)
        val nodes = graph.computeIfAbsent(endIndex) { mutableListOf() }
        preferContextOverLearned(nodes, newNode, source)

        when (mode) {
            GraphNodeDedupMode.MOZC_KEEP_ALL -> {
                nodes.add(newNode)
                trace?.add(newNode.toTrace(input, endIndex, source, "ADDED"))
            }
            GraphNodeDedupMode.EXISTING_BY_TANGO_L_R -> {
                // tango, l, r の3つがすべて一致するノードを探す。
                // dedupKeyV2（根幹第2段階）: 開始位置と読み長もキーに入れ（同じ表記・品詞で
                // 読みの長さが違うノードが互いを消すのを防ぐ）、ユーザー辞書・学習の出典は
                // 安いシステムノードに置き換わって保護属性を失わないようにする。
                val existingNodeIndex = nodes.indexOfFirst {
                    it.tango == newNode.tango && it.l == newNode.l && it.r == newNode.r &&
                        (!dedupKeyV2 || (it.sPos == newNode.sPos && it.len == newNode.len))
                }

                if (existingNodeIndex != -1) {
                    // 完全に一致する既存ノードが見つかった場合
                    val existingNode = nodes[existingNodeIndex]
                    val replace = if (!dedupKeyV2) {
                        newNode.score < existingNode.score
                    } else {
                        val newRank = sourceRank(newNode.candidateSource)
                        val oldRank = sourceRank(existingNode.candidateSource)
                        when {
                            newRank > oldRank -> true
                            newRank < oldRank -> false
                            else -> newNode.adjustedScore < existingNode.adjustedScore
                        }
                    }
                    if (replace) {
                        // 新しいノードの方がスコアが良い（低い）ので置き換える
                        newNode.provenance = newNode.provenance or existingNode.provenance
                        nodes[existingNodeIndex] = newNode
                        trace?.add(newNode.toTrace(input, endIndex, source, "REPLACED"))
                    } else {
                        existingNode.provenance = existingNode.provenance or newNode.provenance
                        trace?.add(newNode.toTrace(input, endIndex, source, "SKIPPED"))
                    }
                } else {
                    // 新しい単語、または、同じ単語だが品詞が異なる場合は、単純に追加する
                    nodes.add(newNode)
                    trace?.add(newNode.toTrace(input, endIndex, source, "ADDED"))
                }
            }
        }
    }

    /**
     * 画面文脈の語の集合にある表記のノードを安くする（ラティスの中なので 1 位だけでなく 2 位以下・チップ下段・一覧にも効く）。
     * ユーザー辞書・学習辞書（もともと強い）と文脈のカタカナ語ノード（作るときに加点済み）は除く。コストは 0 未満にしない。
     */
    private fun applyContextBonus(node: Node, source: String) {
        val lex = contextLexicon ?: return
        if (source == "USER" || source == "LEARN" || source == CONTEXT_SOURCE) return
        val b = lex.nodeBonus(node.tango)
        if (b <= 0) return
        val s = (node.score - b).coerceAtLeast(0)
        val d = node.score - s
        node.score = s
        node.f -= d
        node.g -= d
        node.adjustedScore = s
        contextBonusApplied = true
        if (contextBonusWords.size < 8 && lex.wordBonus(node.tango) > 0) contextBonusWords.add(node.tango)
    }

    /**
     * 文脈の語は、同じ区間（同じ始まり・同じ読みの長さ）の「文脈にない学習の語」より強くする（2026-11-15）。学習ノードは
     * もともと強く（[applyContextBonus] の対象外）、文脈の加点だけでは学習の語に勝てなかった。いまの入力欄・画面にある語は、
     * 前に別の場面で選んだ同じ読みの語より、いまの意図に近い。学習ノードは位置ごとに辞書より先に入るので、文脈ノードを
     * 入れるときに同じ区間の学習ノードを見る（学習ノードが後から入る場合も同じ区間の文脈ノードを見る）。[addContextInLearnedSlot]。
     *
     * 相手かな表記同調（ContextLexicon.partnerKanaBonus）だけでは学習を上書きしない: 学習済みの自分の表記が
     * ある読みではそれを尊重し、相手かなは通常の加点（applyContextBonus）で候補上位に来るに留める。
     */
    private fun preferContextOverLearned(nodes: MutableList<Node>, newNode: Node, source: String) {
        val lex = contextLexicon ?: return
        if (source == "USER") return
        fun contextWord(tango: String) = lex.wordBonus(tango, includePartnerKana = false) > 0
        if (source == "LEARN") {
            // 学習の語自身が文脈にあれば何もしない
            if (contextWord(newNode.tango)) return
            val ctx = nodes.filter {
                it.sPos == newNode.sPos && it.len == newNode.len && it.tango != newNode.tango &&
                    it.candidateSource != CandidateSource.LEARNED_DICTIONARY && contextWord(it.tango)
            }
            for (c in ctx) addContextInLearnedSlot(nodes, c, newNode)
            return
        }
        if (!contextWord(newNode.tango)) return
        val learned = nodes.filter {
            it.sPos == newNode.sPos && it.len == newNode.len && it.tango != newNode.tango &&
                it.candidateSource == CandidateSource.LEARNED_DICTIONARY && !contextWord(it.tango)
        }
        for (l in learned) addContextInLearnedSlot(nodes, newNode, l)
    }

    /**
     * 文脈の語 [ctx] を、学習の語 [learned] と同じ品詞（左右の連接 ID）・[learned] より [CONTEXT_OVER_LEARNED_MARGIN] 安いコストで
     * もう一つ入れる。コストだけ下げても品詞が違うと連接コスト（文頭・文末・前後の語）で負けた（中野 = 地名、学習の 中の = 名詞）。
     * 同じ区間・同じ文法上の位置で、学習の語の代わりに文脈の語が入る。
     */
    private fun addContextInLearnedSlot(nodes: MutableList<Node>, ctx: Node, learned: Node) {
        val s = (learned.score - CONTEXT_OVER_LEARNED_MARGIN).coerceAtLeast(0)
        val i = nodes.indexOfFirst { it.tango == ctx.tango && it.l == learned.l && it.r == learned.r }
        if (i >= 0) {
            val e = nodes[i]
            if (e.score > s) lowerTo(e, s)
            return
        }
        nodes.add(ctx.copy(l = learned.l, r = learned.r, score = s, f = s, g = s, adjustedScore = s, prev = null, next = null, mozcAttributes = learned.mozcAttributes))
        contextBonusApplied = true
    }

    private fun lowerTo(node: Node, target: Int) {
        val s = target.coerceAtLeast(0)
        if (s >= node.score) return
        val d = node.score - s
        node.score = s
        node.f -= d
        node.g -= d
        node.adjustedScore = s
        contextBonusApplied = true
    }

    private fun Node.toTrace(
        input: String,
        endIndex: Int,
        source: String,
        event: String,
    ): GraphNodeTrace =
        GraphNodeTrace(
            input = input,
            yomiUsed = yomiUsed,
            tango = tango,
            startPos = sPos,
            endPos = endIndex,
            leftId = l.toInt(),
            rightId = r.toInt(),
            wordCost = score,
            source = source,
            event = event,
        )

    suspend fun constructGraph(
        str: String,
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        userDictionaryRepository: UserDictionaryRepository?,
        learnRepository: LearnRepository?,
        wikiYomiTrie: LOUDSWithTermId?,
        wikiTangoTrie: LOUDS?,
        wikiTokenArray: TokenArray?,
        succinctBitVectorLBSWikiYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafWikiYomi: SuccinctBitVector?,
        succinctBitVectorWikiTokenArray: SuccinctBitVector?,
        succinctBitVectorWikiTangoLBS: SuccinctBitVector?,
        webYomiTrie: LOUDSWithTermId?,
        webTangoTrie: LOUDS?,
        webTokenArray: TokenArray?,
        succinctBitVectorLBSwebYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafwebYomi: SuccinctBitVector?,
        succinctBitVectorwebTokenArray: SuccinctBitVector?,
        succinctBitVectorwebTangoLBS: SuccinctBitVector?,
        personYomiTrie: LOUDSWithTermId?,
        personTangoTrie: LOUDS?,
        personTokenArray: TokenArray?,
        succinctBitVectorLBSpersonYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafpersonYomi: SuccinctBitVector?,
        succinctBitVectorpersonTokenArray: SuccinctBitVector?,
        succinctBitVectorpersonTangoLBS: SuccinctBitVector?,
        neologdYomiTrie: LOUDSWithTermId?,
        neologdTangoTrie: LOUDS?,
        neologdTokenArray: TokenArray?,
        succinctBitVectorLBSneologdYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafneologdYomi: SuccinctBitVector?,
        succinctBitVectorneologdTokenArray: SuccinctBitVector?,
        succinctBitVectorneologdTangoLBS: SuccinctBitVector?,
        beamWidth: Int = 20,
        graphNodeDedupMode: GraphNodeDedupMode = GraphNodeDedupMode.EXISTING_BY_TANGO_L_R,
        mozcNodeAttributeTable: MozcNodeAttributeTable? = null,
        graphNodeTrace: MutableList<GraphNodeTrace>? = null,
    ): MutableMap<Int, MutableList<Node>> {
        if (str.isAllHalfWidthAscii()) {
            return mutableMapOf()
        }
        fun mozcAttributesFor(leftId: Short): Int =
            mozcNodeAttributeTable?.attributesFor(leftId.toInt()) ?: MozcNodeAttributes.NONE

        val lexicon = ContextLexicon.current()
        contextLexicon = lexicon
        contextBonusApplied = false
        contextBonusWords.clear()

        val signature = conversionSignature(
            yomiTrie = yomiTrie,
            englishReadingYomiTrie = englishReadingYomiTrie,
            wikiYomiTrie = wikiYomiTrie,
            webYomiTrie = webYomiTrie,
            personYomiTrie = personYomiTrie,
            neologdYomiTrie = neologdYomiTrie,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            beamWidth = beamWidth,
            graphNodeDedupMode = graphNodeDedupMode,
            mozcNodeAttributeTable = mozcNodeAttributeTable,
        ).let { 31 * it + System.identityHashCode(lexicon) }
        val reusable = cachedGraph?.takeIf {
            graphNodeTrace == null &&
                it.signature == signature &&
                str.length == it.input.length + 1 &&
                str.startsWith(it.input) &&
                // Appending within an alphabet token changes every maximal-run node that starts
                // in that token.  The current append cache can only preserve a fully stable
                // prefix, so rebuild this transition instead of publishing a stale short token.
                str.substring((it.input.length - 1).coerceAtLeast(0))
                    .windowed(2)
                    .none { pair -> pair[0].isAsciiAlphabet() && pair[1].isAsciiAlphabet() }
        }
        // 同じ入力・同じ署名の再構築（2 段バーは 1 打鍵で予測・変換・並べ替えプールの 3 回同じ入力を問い合わせる）は
        // 構築済みのグラフの写しを返す（全区間の辞書引きを省く。中身は構築した直後と同じ）。2026-12-11 lean
        val sameInput = cachedGraph?.takeIf {
            sameInputReuseEnabled && graphNodeTrace == null && it.signature == signature && it.input == str
        }
        if (sameInput != null) {
            val copy = IncrementalGraph(str.length, signature).apply {
                buildToken = sameInput
                sameInput.graph.forEach { (endIndex, nodes) ->
                    put(endIndex, nodes.mapTo(mutableListOf()) { it.copyForGraphBuild() })
                }
            }
            contextBonusApplied = sameInput.contextBonusApplied
            contextBonusWords.addAll(sameInput.contextBonusWords)
            val names = sameInput.screenNameMatches
            if (names == null) ScreenNames.forget(str) else ScreenNames.record(str, names)
            return finishGraph(copy, str, lexicon, LearningScorePolicy.clock(), recordToken = sameInput)
        }
        val reusablePrefixLength = reusable?.input?.length ?: -1

        fun prefixSearch(
            trie: LOUDSWithTermId,
            bitVector: SuccinctBitVector,
            start: Int,
        ): List<LOUDSWithTermId.CommonPrefixSearchResult> =
            trie.commonPrefixSearchWithProgress(
                str = str,
                start = start,
                succinctBitVector = bitVector,
            ).results

        val graph: MutableMap<Int, MutableList<Node>> = if (reusable != null) {
            IncrementalGraph(reusablePrefixLength, signature).apply {
                reusable.graph.forEach { (endIndex, nodes) ->
                    if (endIndex != reusablePrefixLength + 1) {
                        put(endIndex, nodes.mapTo(mutableListOf()) { it.copyForGraphBuild() })
                    }
                }
            }
        } else {
            IncrementalGraph(-1, signature).apply { put(0, mutableListOf(BOS)) }
        }

        fun invalidateForwardDpReuseAndRestoreCompletePrefix() {
            val incrementalGraph = graph as? IncrementalGraph ?: return
            if (incrementalGraph.forwardDpReusableThroughEndIndex < 0) return
            incrementalGraph.forwardDpReusableThroughEndIndex = -1
        }

        graph[str.length + 1] = mutableListOf(
            Node(
                l = 0,
                r = 0,
                score = 0,
                f = 0,
                g = 0,
                tango = "EOS",
                yomiUsed = "EOS",
                len = 0,
                sPos = str.length + 1,
                mozcNodeType = MozcNodeType.EOS,
            )
        )
        val learnedCostNow = LearningScorePolicy.clock()
        val dialectActive = KanaDialectNodes.mayApply(str)
        // 方言の活用語尾が始まる位置（語幹はその手前の辞書の動詞活用形、DialectInflectionNodes.kt）
        val dialectSuffixStarts = if (DialectInflectionNodes.mayApply(str)) DialectInflectionNodes.suffixStarts(str) else IntArray(0)
        val dialectSuffixCost = DialectInflectionNodes.suffixCost
        // 五段ワ行のウ音便過去（思うた・こうた・思た、UOnbinPastNodes.kt）の語尾が始まる位置
        val uOnbinStarts = if (UOnbinPastNodes.mayApply(str)) UOnbinPastNodes.endingStarts(str) else IntArray(0)
        val uOnbinCost = UOnbinPastNodes.cost
        val longVowelActive = LongVowelNodes.mayApply(str)
        for (i in str.indices) {
            currentCoroutineContext().ensureActive()
            var subStrCache: String? = null
            fun subStr(): String {
                val cached = subStrCache
                if (cached != null) return cached
                return str.substring(i).also { subStrCache = it }
            }
            var foundInAnyDictionary = false

            // 1. ユーザー辞書
            val userWords = userDictionaryRepository?.let { repository ->
                if (reusable != null && str.length == reusable.input.length + 1) {
                    repository.exactMatchesForConversion(subStr())
                } else {
                    repository.commonPrefixSearchInUserDict(subStr())
                }
            } ?: emptyList()
            if (userWords.isNotEmpty()) foundInAnyDictionary = true
            userWords.forEach { userWord ->
                val endIndex = i + userWord.reading.length
                val contextId = PosMapper.getContextIdForPos(userWord.posIndex)
                val node = Node(
                    l = contextId,
                    r = contextId,
                    score = userWord.posScore,
                    f = userWord.posScore,
                    g = userWord.posScore,
                    tango = userWord.word,
                    yomiUsed = userWord.reading,
                    len = userWord.reading.length.toShort(),
                    sPos = i,
                    mozcAttributes = mozcAttributesFor(contextId),
                    candidateSource = CandidateSource.USER_DICTIONARY,
                )
                addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "USER")
            }

            // 2. 学習辞書
            val untimedOnly = UserHistoryStage.skipTimedLearnedRowsInLattice && LearnRepository.untimedLatticeBucket
            val learnedWords = learnRepository?.let { repository ->
                if (reusable != null && str.length == reusable.input.length + 1) {
                    if (untimedOnly) repository.findExactMatchesUntimed(subStr()) else repository.findExactMatchesForConversion(subStr())
                } else {
                    if (untimedOnly) repository.findCommonPrefixesUntimed(subStr()) else repository.findCommonPrefixes(subStr())
                }
            }?.let { rows ->
                // 確定履歴の後段（learning/history/UserHistoryStage）が有効なら、自動で覚えた行（時間つき）はラティスに入れない。
                // 手で登録した語・取り込み（lastUsedAt = 0）は従来どおり入れる。
                if (UserHistoryStage.skipTimedLearnedRowsInLattice) rows.filter { !LearningScorePolicy.isTimed(it.lastUsedAt) } else rows
            } ?: emptyList()
            if (learnedWords.isNotEmpty()) foundInAnyDictionary = true
            learnedWords.forEach { learnedWord ->
                // 読み 1 字の学習語（は→ハ・か→化・く→苦）は、入力がその 1 字だけのときにしか使わない（2026-12-09 訂正ログ:
                // は→ハ を一度選んだ後、はいります！！ が ハいります！！ になった）。1 字の読みは助詞・語の一部と重なり、文の中では
                // 選んだときの文脈（文節を 1 字ずつ選び直した）と無関係に効いてしまう。
                if (learnedWord.input.length == 1 && str.length > 1 && !LearnedSingleCharPolicy.allowInLongerInput) return@forEach
                val endIndex = i + learnedWord.input.length
                // 学習直後は強く、半減期で弱まる単語コスト（読み出し時に計算、LearningScorePolicy）。
                val learnedCost = LearningScorePolicy.conversionCost(
                    storedScore = learnedWord.score,
                    usageCount = learnedWord.usageCount,
                    lastUsedAt = learnedWord.lastUsedAt,
                    readingLength = learnedWord.input.length,
                    now = learnedCostNow,
                ) ?: return@forEach // 忘れた語（強さが下限未満）はグラフに入れない
                val node = Node(
                    l = learnedWord.leftId ?: 1851.toShort(),
                    r = learnedWord.rightId ?: 1851.toShort(),
                    score = learnedCost,
                    f = learnedCost,
                    g = learnedCost,
                    tango = learnedWord.out,
                    yomiUsed = learnedWord.input,
                    len = learnedWord.input.length.toShort(),
                    sPos = i,
                    mozcAttributes = mozcAttributesFor(learnedWord.leftId ?: 1851.toShort()),
                    candidateSource = CandidateSource.LEARNED_DICTIONARY,
                )
                addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "LEARN")
            }

            // 2b. 文脈のカタカナ語（画面・入力欄・最近の確定にあるカタカナ 3 字以上の語、読み = ひらがな）。一時辞書、期限は文脈と同じ。
            if (lexicon != null) {
                for (w in lexicon.katakanaAt(str, i)) {
                    val endIndex = i + w.reading.length
                    if (endIndex <= reusablePrefixLength) continue
                    val cost = (ContextLexicon.KATAKANA_NODE_COST - ContextLexicon.bonusOf(w.layers)).coerceAtLeast(0)
                    foundInAnyDictionary = true
                    addOrUpdateNode(
                        graph, endIndex,
                        Node(
                            l = ContextLexicon.KATAKANA_NODE_POS,
                            r = ContextLexicon.KATAKANA_NODE_POS,
                            score = cost, f = cost, g = cost,
                            tango = w.surface,
                            yomiUsed = w.reading,
                            len = w.reading.length.toShort(),
                            sPos = i,
                            mozcAttributes = mozcAttributesFor(ContextLexicon.KATAKANA_NODE_POS),
                        ),
                        graphNodeDedupMode, graphNodeTrace, str, CONTEXT_SOURCE,
                    )
                }
            }

            val localSystemUserYomiTrie = systemUserYomiTrie
            val localSystemUserTangoTrie = systemUserTangoTrie
            val localSystemUserTokenArray = systemUserTokenArray
            val localSystemUserLBSYomi = systemUserSuccinctBitVectorLBSYomi
            val localSystemUserIsLeaf = systemUserSuccinctBitVectorIsLeafYomi
            val localSystemUserTokenBitVector = systemUserSuccinctBitVectorTokenArray
            val localSystemUserTangoLBS = systemUserSuccinctBitVectorTangoLBS

            if (
                localSystemUserYomiTrie != null &&
                localSystemUserTangoTrie != null &&
                localSystemUserTokenArray != null &&
                localSystemUserLBSYomi != null &&
                localSystemUserIsLeaf != null &&
                localSystemUserTokenBitVector != null &&
                localSystemUserTangoLBS != null
            ) {
                val systemUserPrefixSearch = prefixSearch(
                    trie = localSystemUserYomiTrie,
                    bitVector = localSystemUserLBSYomi,
                    start = i,
                )
                if (systemUserPrefixSearch.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in systemUserPrefixSearch) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex <= 0) continue
                    val termId = localSystemUserYomiTrie.getTermId(nodeIndex, localSystemUserIsLeaf)
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    localSystemUserTokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        localSystemUserTokenBitVector,
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> localSystemUserTangoTrie.getLetter(
                                tokenNodeId,
                                succinctBitVector = localSystemUserTangoLBS,
                            )
                        }
                        val leftId = localSystemUserTokenArray.leftIds[posTableIndex.toInt()]
                        addOrUpdateNode(
                            graph,
                            endIndex,
                            Node(
                                l = leftId,
                                r = localSystemUserTokenArray.rightIds[posTableIndex.toInt()],
                                score = wordCost.toInt(),
                                f = wordCost.toInt(),
                                g = wordCost.toInt(),
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(
                                    leftId,
                                ),
                            ),
                            graphNodeDedupMode,
                            graphNodeTrace,
                            str,
                            "SYSTEM_USER",
                        )
                    }
                }

            }

            // 3. システム辞書 (通常検索)
            val commonPrefixSearchSystem = prefixSearch(
                trie = yomiTrie,
                bitVector = succinctBitVectorLBSYomi,
                start = i,
            )
            if (commonPrefixSearchSystem.isNotEmpty()) foundInAnyDictionary = true
            for (prefixResult in commonPrefixSearchSystem) {
                val yomiStr = prefixResult.yomi
                val nodeIndex = prefixResult.nodeIndex
                if (nodeIndex > 0) {
                    val termId = yomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafYomi)
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    tokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        succinctBitVectorTokenArray
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> SystemDictionaryErrata.fix(
                                tangoTrie.getLetter(
                                    tokenNodeId,
                                    succinctBitVector = succinctBitVectorTangoLBS
                                )
                            )
                        }
                        if (SystemDictionaryErrata.isDropped(yomiStr, tango)) return@forEachDictionaryByYomiTermId
                        val leftId = tokenArray.leftIds[posTableIndex.toInt()]
                        if (SystemDictionaryErrata.isDroppedEntry(yomiStr, tango, leftId, wordCost.toInt())) return@forEachDictionaryByYomiTermId
                        val oddAdd = SystemDictionaryErrata.oddCost(yomiStr, tango)
                        val cost = SupplementLexicon.adjustCost(yomiStr, tango, leftId, wordCost.toInt()) + VerbInflectionCost.delta(leftId, yomiStr, tango) + oddAdd
                        if (oddAdd > 0 && SystemDictionaryErrata.oddKana > 0) {
                            // 変な読みの名前は、同じ品詞のかな書きを元のコスト近くで置く（毛＝まお → まお）
                            val kc = cost - oddAdd + SystemDictionaryErrata.oddKana
                            addOrUpdateNode(
                                graph, endIndex,
                                Node(
                                    l = leftId, r = tokenArray.rightIds[posTableIndex.toInt()], score = kc, f = kc, g = kc,
                                    tango = yomiStr, yomiUsed = yomiStr, len = yomiStr.length.toShort(), sPos = i,
                                    mozcAttributes = mozcAttributesFor(leftId),
                                ),
                                graphNodeDedupMode, graphNodeTrace, str, "SYSTEM",
                            )
                        }
                        val node = Node(
                            l = leftId,
                            r = tokenArray.rightIds[posTableIndex.toInt()],
                            score = cost,
                            f = cost,
                            g = cost,
                            tango = tango,
                            yomiUsed = yomiStr,
                            len = yomiStr.length.toShort(),
                            sPos = i,
                            mozcAttributes = mozcAttributesFor(leftId),
                        )
                        addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "SYSTEM")
                    }
                }
            }

            // 3.0005 読み込み済み S9 辞書の辺を罰つきで足す（S9DiffLexicon.kt、既定オフ）。
            // 端末辞書と一致する辺は重複統合で罰の分だけ負けて捨てられ、差分辺だけが残る。
            // 誤り表・コスト下限・活用コストはシステム辞書と同じものを掛ける（端末側で落とした語を復活させない）。
            if (S9DiffLexicon.enabled) {
                for (hit in S9DiffLexicon.at(str, i)) {
                    val endIndex = i + hit.yomiLength
                    if (endIndex <= reusablePrefixLength) continue
                    val yomiStr = str.substring(i, endIndex)
                    val e = hit.entry
                    val tango = SystemDictionaryErrata.fix(e.tango)
                    if (SystemDictionaryErrata.isDropped(yomiStr, tango)) continue
                    if (SystemDictionaryErrata.isDroppedEntry(yomiStr, tango, e.l, e.cost)) continue
                    val cost = SupplementLexicon.adjustCost(yomiStr, tango, e.l, e.cost) +
                        VerbInflectionCost.delta(e.l, yomiStr, tango) +
                        SystemDictionaryErrata.oddCost(yomiStr, tango) +
                        S9DiffLexicon.PENALTY
                    foundInAnyDictionary = true
                    addOrUpdateNode(
                        graph, endIndex,
                        Node(
                            l = e.l, r = e.r, score = cost, f = cost, g = cost, tango = tango,
                            yomiUsed = yomiStr, len = hit.yomiLength.toShort(), sPos = i,
                            mozcAttributes = mozcAttributesFor(e.l),
                        ),
                        graphNodeDedupMode, graphNodeTrace, str, "S9DIFF",
                    )
                }
            }

            // 3.001 形容詞のカタカナ語幹（キモい）を同じ読みのひらがな（きもい）の後ろへ（KatakanaStemAdjective.kt、2026-12-13）
            if (KatakanaStemAdjective.enabled) {
                val lex = contextLexicon
                KatakanaStemAdjective.apply(graph, i, minOf(str.length, i + 16)) { t -> lex != null && lex.wordBonus(t) > 0 }
            }

            // 3.002 辞書の語彙の補い（SupplementLexicon.kt）
            for (e in SupplementLexicon.at(str, i)) {
                val endIndex = i + e.yomi.length
                if (endIndex <= reusablePrefixLength) continue
                foundInAnyDictionary = true
                addOrUpdateNode(
                    graph, endIndex,
                    Node(
                        l = e.l, r = e.r, score = e.cost, f = e.cost, g = e.cost, tango = e.tango,
                        yomiUsed = e.yomi, len = e.yomi.length.toShort(), sPos = i,
                        mozcAttributes = mozcAttributesFor(e.l) or (if (e.arabic) MozcNodeAttributes.ARABIC_NUMERAL else MozcNodeAttributes.NONE),
                    ),
                    graphNodeDedupMode, graphNodeTrace, str, "SUPPLEMENT",
                )
            }

            // 3.0 文中の複合数詞（NumberReadingNodes.kt）
            for ((endIndex, value) in NumberReadingNodes.spans(str, i)) {
                if (endIndex <= reusablePrefixLength) continue
                val yomiStr = str.substring(i, endIndex)
                foundInAnyDictionary = true
                for ((tango, id, cost) in listOf(
                    Triple(value.toString(), NumberReadingNodes.ARABIC_ID, NumberReadingNodes.ARABIC_COST),
                    Triple(NumberReadingNodes.toKanji(value), NumberReadingNodes.KANJI_ID, NumberReadingNodes.ARABIC_COST + NumberReadingNodes.KANJI_EXTRA_COST),
                )) {
                    addOrUpdateNode(
                        graph, endIndex,
                        Node(l = id, r = id, score = cost, f = cost, g = cost, tango = tango, yomiUsed = yomiStr, len = yomiStr.length.toShort(), sPos = i),
                        graphNodeDedupMode, graphNodeTrace, str, "NUMBER",
                    )
                }
            }

            // 3.01 数＋助数詞を算用数字で（2代目・200台・5日前、NumberCounterNodes.kt）。辞書・学習・ユーザー辞書の後に置き、
            //      str[i..) から始まる既存ノードを見て、慣用語・数でない語に負けるよう・漢数字の双子より 1 だけ安くする。
            if (NumberCounterNodes.enabled) {
                val made = NumberCounterNodes.build(str, i, nodesStartingAt(graph, str, i))
                for (m in made) {
                    if (m.end <= reusablePrefixLength) continue
                    val yomiStr = str.substring(i, m.end)
                    foundInAnyDictionary = true
                    val arabic = m.tango.firstOrNull()?.let { it in '0'..'9' || it in '０'..'９' } == true
                    addOrUpdateNode(
                        graph, m.end,
                        Node(
                            l = m.l, r = m.r, score = m.cost, f = m.cost, g = m.cost, tango = m.tango,
                            yomiUsed = yomiStr, len = yomiStr.length.toShort(), sPos = i,
                            mozcAttributes = if (arabic) MozcNodeAttributes.ARABIC_NUMERAL else MozcNodeAttributes.NONE,
                        ),
                        graphNodeDedupMode, graphNodeTrace, str, "NUMBER_COUNTER",
                    )
                }
            }

            // 3.052 口語の 動詞連用形＋行く/来る（買い行く、RenyouMotionNodes.kt）。語幹 = str[i, e) の辞書の動詞連用形。
            if (RenyouMotionNodes.enabled) {
                for (e in i + RenyouMotionNodes.MIN_STEM_LEN..minOf(i + RenyouMotionNodes.MAX_STEM_LEN, str.length - RenyouMotionNodes.MIN_MOTION_LEN)) {
                    if (!RenyouMotionNodes.mayStartAt(str, e)) continue
                    // 続き（行く/来る の活用形）: 読み str[e, m)
                    var motions: MutableList<Node>? = null
                    for (m in e + RenyouMotionNodes.MIN_MOTION_LEN..minOf(e + RenyouMotionNodes.MAX_MOTION_LEN, str.length)) {
                        if (m <= reusablePrefixLength) continue
                        val my = str.substring(e, m)
                        val midx = yomiTrie.getNodeIndex(my, succinctBitVectorLBSYomi)
                        if (midx <= 0) continue
                        val mTerm = yomiTrie.getTermId(midx, succinctBitVectorIsLeafYomi)
                        if (mTerm < 0) continue
                        tokenArray.forEachDictionaryByYomiTermId(mTerm, succinctBitVectorTokenArray) { posTableIndex, wordCost, tokenNodeId ->
                            if (tokenNodeId >= 0) {
                                val leftId = tokenArray.leftIds[posTableIndex.toInt()]
                                if (leftId.toInt() in 577..856) {
                                    val t = tangoTrie.getLetter(tokenNodeId, succinctBitVector = succinctBitVectorTangoLBS)
                                    if (RenyouMotionNodes.isMotionVerb(leftId, t)) {
                                        val rightId = tokenArray.rightIds[posTableIndex.toInt()]
                                        (motions ?: ArrayList<Node>(4).also { motions = it }).add(
                                            Node(l = leftId, r = rightId, score = wordCost.toInt(), f = 0, tango = t, yomiUsed = my, len = my.length.toShort(), sPos = e)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    val ms = motions ?: continue
                    val stemYomi = str.substring(i, e)
                    val idx = yomiTrie.getNodeIndex(stemYomi, succinctBitVectorLBSYomi)
                    if (idx <= 0) continue
                    val termId = yomiTrie.getTermId(idx, succinctBitVectorIsLeafYomi)
                    if (termId < 0) continue
                    tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, wordCost, tokenNodeId ->
                        val leftId = tokenArray.leftIds[posTableIndex.toInt()]
                        if (tokenNodeId >= 0 && RenyouMotionNodes.isRenyouStem(leftId)) {
                            val stemTango = tangoTrie.getLetter(tokenNodeId, succinctBitVector = succinctBitVectorTangoLBS)
                            val stemCost = wordCost.toInt() + VerbInflectionCost.delta(leftId, stemYomi, stemTango)
                            for (mv in ms) {
                                val end = e + mv.len
                                val yomi = stemYomi + mv.yomiUsed
                                val c = stemCost + mv.score + RenyouMotionNodes.penalty
                                addOrUpdateNode(
                                    graph, end,
                                    Node(
                                        l = leftId, r = mv.r, score = c, f = c, g = c, tango = stemTango + mv.tango,
                                        yomiUsed = yomi, len = yomi.length.toShort(), sPos = i,
                                        mozcAttributes = mozcAttributesFor(leftId) or MozcNodeAttributes.RENYOU_MOTION,
                                    ),
                                    graphNodeDedupMode, graphNodeTrace, str, "RENYOU_MOTION",
                                )
                            }
                        }
                    }
                }
            }

            // 3.05 方言の活用語尾を動詞語幹に付けた 1 ノード（DialectInflectionNodes.kt）。語幹 = str[i, e) の辞書の動詞活用形。
            // 差分入力で語幹が再利用範囲にあっても、語尾の終わりが新しい範囲なら作る（共通接頭辞検索の結果には頼らない）。
            for (e in dialectSuffixStarts) {
                if (e <= i) continue
                if (e - i > DialectInflectionNodes.MAX_STEM_LEN) break
                val stemYomi = str.substring(i, e)
                val idx = yomiTrie.getNodeIndex(stemYomi, succinctBitVectorLBSYomi)
                if (idx <= 0) continue
                val termId = yomiTrie.getTermId(idx, succinctBitVectorIsLeafYomi)
                if (termId < 0) continue
                tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, wordCost, tokenNodeId ->
                    val leftId = tokenArray.leftIds[posTableIndex.toInt()]
                    val stemClass = DialectInflectionNodes.stemClass(leftId)
                    if (stemClass != 0) {
                        val stemTango = when (tokenNodeId) {
                            -2 -> stemYomi
                            -1 -> stemYomi.hiraToKata()
                            else -> tangoTrie.getLetter(tokenNodeId, succinctBitVector = succinctBitVectorTangoLBS)
                        }
                        val stemCost = wordCost.toInt() + VerbInflectionCost.delta(leftId, stemYomi, stemTango)
                        for (sfx in DialectInflectionNodes.suffixesAt(str, e, stemClass)) {
                            val sfxEnd = e + sfx.reading.length
                            if (sfxEnd <= reusablePrefixLength) continue
                            val yomi = stemYomi + sfx.reading
                            val c = stemCost + dialectSuffixCost + (if (stemClass == DialectInflectionNodes.MIZEN_NU) DialectInflectionNodes.nuExtraCost else 0)
                            addOrUpdateNode(
                                graph, sfxEnd,
                                Node(
                                    l = leftId, r = sfx.r, score = c, f = c, g = c, tango = stemTango + sfx.reading,
                                    yomiUsed = yomi, len = yomi.length.toShort(), sPos = i,
                                    mozcAttributes = mozcAttributesFor(leftId) or MozcNodeAttributes.DIALECT_INFLECTION,
                                ),
                                graphNodeDedupMode, graphNodeTrace, str, "DIALECT_INFLECTION",
                            )
                        }
                    }
                }
            }

            // 3.055 五段ワ行のウ音便過去・て形（UOnbinPastNodes.kt）: 語幹 = str[i, e)、辞書の基本形（読み替え・縮約あり）を引く
            for (e in uOnbinStarts) {
                if (e <= i + 1) continue
                if (e - i > UOnbinPastNodes.MAX_STEM_LEN) break
                val stemYomi = str.substring(i, e)
                for (lk in UOnbinPastNodes.lookups(stemYomi)) {
                    val endings = UOnbinPastNodes.endingsAt(str, e, lk.contracted)
                    if (endings.isEmpty()) continue
                    val idx = yomiTrie.getNodeIndex(lk.dictYomi, succinctBitVectorLBSYomi)
                    if (idx <= 0) continue
                    val termId = yomiTrie.getTermId(idx, succinctBitVectorIsLeafYomi)
                    if (termId < 0) continue
                    tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, wordCost, tokenNodeId ->
                        val baseLeft = tokenArray.leftIds[posTableIndex.toInt()]
                        val taLeft = UOnbinPastNodes.taId(baseLeft)
                        if (taLeft != null) {
                            val baseTango = when (tokenNodeId) {
                                -2 -> lk.dictYomi
                                -1 -> lk.dictYomi.hiraToKata()
                                else -> tangoTrie.getLetter(tokenNodeId, succinctBitVector = succinctBitVectorTangoLBS)
                            }
                            for (en in endings) {
                                val end = e + en.reading.length
                                if (end <= reusablePrefixLength) continue
                                val tango = UOnbinPastNodes.surface(baseTango, stemYomi, lk, en) ?: continue
                                val yomi = stemYomi + en.reading
                                val c = wordCost.toInt() + uOnbinCost + UOnbinPastNodes.extraCost(lk)
                                addOrUpdateNode(
                                    graph, end,
                                    Node(
                                        l = taLeft, r = en.r, score = c, f = c, g = c, tango = tango,
                                        yomiUsed = yomi, len = yomi.length.toShort(), sPos = i,
                                        mozcAttributes = mozcAttributesFor(taLeft) or MozcNodeAttributes.U_ONBIN_PAST,
                                    ),
                                    graphNodeDedupMode, graphNodeTrace, str, "U_ONBIN_PAST",
                                )
                            }
                        }
                    }
                }
            }

            // 3.056 う を落とした形容動詞語幹（かわいそすぎ、DroppedUStemNodes.kt）: 読み str[i, e) ＋ う が 形容動詞語幹なら、ひらがなのノード
            if (DroppedUStemNodes.enabled) {
                for (e in i + DroppedUStemNodes.MIN_LEN..minOf(i + DroppedUStemNodes.MAX_LEN, str.length - 1)) {
                    if (e <= reusablePrefixLength) continue
                    val yomi = str.substring(i, e)
                    if (!DroppedUStemNodes.mayBe(yomi)) continue
                    val idx = yomiTrie.getNodeIndex(yomi + "う", succinctBitVectorLBSYomi)
                    if (idx <= 0) continue
                    val termId = yomiTrie.getTermId(idx, succinctBitVectorIsLeafYomi)
                    if (termId < 0) continue
                    var best = Int.MAX_VALUE
                    tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, wordCost, _ ->
                        if (tokenArray.leftIds[posTableIndex.toInt()] == DroppedUStemNodes.KEIDOU && wordCost < best) best = wordCost.toInt()
                    }
                    if (best == Int.MAX_VALUE) continue
                    val c = best + DroppedUStemNodes.cost
                    val id = DroppedUStemNodes.KEIDOU
                    addOrUpdateNode(
                        graph, e,
                        Node(
                            l = id, r = id, score = c, f = c, g = c, tango = yomi, yomiUsed = yomi,
                            len = yomi.length.toShort(), sPos = i, mozcAttributes = mozcAttributesFor(id),
                        ),
                        graphNodeDedupMode, graphNodeTrace, str, "DROPPED_U_STEM",
                    )
                }
            }

            // 3.057 語末の母音の伸ばし（よくないのおお → の＋おお、ElongationNodes.kt）: かなのまま終助詞のノード
            ElongationNodes.spanAt(str, i)?.let { sp ->
                if (sp.end > reusablePrefixLength) {
                    val yomi = str.substring(i, sp.end)
                    val c = ElongationNodes.cost
                    addOrUpdateNode(
                        graph, sp.end,
                        Node(
                            l = sp.posId, r = sp.posId, score = c, f = c, g = c, tango = yomi, yomiUsed = yomi,
                            len = yomi.length.toShort(), sPos = i, mozcAttributes = mozcAttributesFor(sp.posId),
                        ),
                        graphNodeDedupMode, graphNodeTrace, str, "ELONGATION",
                    )
                }
            }

            // 3.058 ー を母音の伸ばしとして読むひらがなの語（そー・よー）と、母音だけの感動詞（うおお）。LongVowelNodes.kt
            if (longVowelActive) {
                for (e in i + 2..minOf(i + LongVowelNodes.MAX_LEN, str.length)) {
                    if (e <= reusablePrefixLength) continue
                    val yomi = str.substring(i, e)
                    if (yomi[0] == 'ー' || yomi.indexOf('ー') < 0) continue
                    for (alt in LongVowelNodes.variants(yomi)) {
                        val idx = yomiTrie.getNodeIndex(alt, succinctBitVectorLBSYomi)
                        if (idx <= 0) continue
                        val termId = yomiTrie.getTermId(idx, succinctBitVectorIsLeafYomi)
                        if (termId < 0) continue
                        tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, wordCost, tokenNodeId ->
                            val hira = tokenNodeId == -2 || (tokenNodeId >= 0 &&
                                tangoTrie.getLetter(tokenNodeId, succinctBitVector = succinctBitVectorTangoLBS) == alt)
                            if (hira) {
                                val l = tokenArray.leftIds[posTableIndex.toInt()]
                                val r = tokenArray.rightIds[posTableIndex.toInt()]
                                val c = wordCost.toInt() + LongVowelNodes.penalty
                                addOrUpdateNode(
                                    graph, e,
                                    Node(
                                        l = l, r = r, score = c, f = c, g = c, tango = yomi, yomiUsed = yomi,
                                        len = yomi.length.toShort(), sPos = i,
                                        mozcAttributes = mozcAttributesFor(l) or MozcNodeAttributes.LONG_VOWEL,
                                    ),
                                    graphNodeDedupMode, graphNodeTrace, str, "LONG_VOWEL",
                                )
                            }
                        }
                    }
                }
            }
            LongVowelNodes.interjectionEnd(str, i).takeIf { it > reusablePrefixLength }?.let { end ->
                val yomi = str.substring(i, end)
                val c = LongVowelNodes.INTERJECTION_COST
                val id = LongVowelNodes.INTJ
                addOrUpdateNode(
                    graph, end,
                    Node(
                        l = id, r = id, score = c, f = c, g = c, tango = yomi, yomiUsed = yomi,
                        len = yomi.length.toShort(), sPos = i, mozcAttributes = mozcAttributesFor(id),
                    ),
                    graphNodeDedupMode, graphNodeTrace, str, "VOWEL_INTERJECTION",
                )
            }

            // 3.06 方言・口語のかな語（KanaDialectNodes.kt）: 標準形の構成語の品詞 ID・語コストの和＋共通ペナルティ
            if (dialectActive && i < str.length) {
                for (entry in KanaDialectNodes.entriesAt(str, i)) {
                    val endIndex = i + entry.reading.length
                    if (endIndex <= reusablePrefixLength) continue
                    var sum = 0
                    var ok = true
                    for (part in entry.parts) {
                        val idx = yomiTrie.getNodeIndex(part.yomi, succinctBitVectorLBSYomi)
                        val termId = if (idx > 0) yomiTrie.getTermId(idx, succinctBitVectorIsLeafYomi) else -1
                        var best = Int.MAX_VALUE
                        if (termId >= 0) {
                            tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, wordCost, _ ->
                                if (tokenArray.leftIds[posTableIndex.toInt()] == part.posId && wordCost < best) best = wordCost.toInt()
                            }
                        }
                        if (best == Int.MAX_VALUE) { ok = false; break }
                        sum += best
                    }
                    if (!ok) continue
                    val l = entry.parts.first().posId
                    val r = entry.parts.last().posId
                    val cost = sum + KanaDialectNodes.penalty
                    addOrUpdateNode(
                        graph, endIndex,
                        Node(
                            l = l, r = r, score = cost, f = cost, g = cost, tango = entry.reading, yomiUsed = entry.reading,
                            len = entry.reading.length.toShort(), sPos = i, mozcAttributes = mozcAttributesFor(l),
                        ),
                        graphNodeDedupMode, graphNodeTrace, str, "DIALECT",
                    )
                }
            }

            // 3.1 英語読み辞書
            val localEnglishReadingYomiTrie = englishReadingYomiTrie
            val localEnglishReadingTangoTrie = englishReadingTangoTrie
            val localEnglishReadingTokenArray = englishReadingTokenArray
            val localEnglishReadingLBSYomi = englishReadingSuccinctBitVectorLBSYomi
            val localEnglishReadingIsLeafYomi = englishReadingSuccinctBitVectorIsLeafYomi
            val localEnglishReadingTokenBitVector = englishReadingSuccinctBitVectorTokenArray
            val localEnglishReadingTangoLBS = englishReadingSuccinctBitVectorTangoLBS
            if (
                localEnglishReadingYomiTrie != null &&
                localEnglishReadingTangoTrie != null &&
                localEnglishReadingTokenArray != null &&
                localEnglishReadingLBSYomi != null &&
                localEnglishReadingIsLeafYomi != null &&
                localEnglishReadingTokenBitVector != null &&
                localEnglishReadingTangoLBS != null
            ) {
                val commonPrefixSearchEnglishReading = prefixSearch(
                    trie = localEnglishReadingYomiTrie,
                    bitVector = localEnglishReadingLBSYomi,
                    start = i,
                )
                if (commonPrefixSearchEnglishReading.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in commonPrefixSearchEnglishReading) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex <= 0) continue
                    val termId = localEnglishReadingYomiTrie.getTermId(
                        nodeIndex,
                        localEnglishReadingIsLeafYomi,
                    )
                    val endIndex = i + yomiStr.length
                    if (endIndex <= reusablePrefixLength) continue
                    localEnglishReadingTokenArray.forEachDictionaryByYomiTermId(
                        termId,
                        localEnglishReadingTokenBitVector,
                    ) { posTableIndex, wordCost, tokenNodeId ->
                        val tango = when (tokenNodeId) {
                            -2 -> yomiStr
                            -1 -> yomiStr.hiraToKata()
                            else -> localEnglishReadingTangoTrie.getLetter(
                                tokenNodeId,
                                succinctBitVector = localEnglishReadingTangoLBS,
                            )
                        }
                        val leftId = localEnglishReadingTokenArray.leftIds[posTableIndex.toInt()]
                        val cost = wordCost.toInt()
                        addOrUpdateNode(
                            graph,
                            endIndex,
                            Node(
                                l = leftId,
                                r = localEnglishReadingTokenArray.rightIds[posTableIndex.toInt()],
                                score = cost,
                                f = cost,
                                g = cost,
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(leftId),
                            ),
                            graphNodeDedupMode,
                            graphNodeTrace,
                            str,
                            "ENGLISH_READING",
                        )
                    }
                }
            }

            // 5. Wiki辞書
            if (wikiYomiTrie != null && wikiTangoTrie != null && wikiTokenArray != null &&
                succinctBitVectorLBSWikiYomi != null && succinctBitVectorWikiTangoLBS != null &&
                succinctBitVectorWikiTokenArray != null && succinctBitVectorIsLeafWikiYomi != null
            ) {
                val commonPrefixSearchWiki = prefixSearch(
                    trie = wikiYomiTrie,
                    bitVector = succinctBitVectorLBSWikiYomi,
                    start = i,
                )
                if (commonPrefixSearchWiki.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in commonPrefixSearchWiki) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex > 0) {
                        val termId =
                            wikiYomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafWikiYomi)
                        val endIndex = i + yomiStr.length
                        if (endIndex <= reusablePrefixLength) continue
                        wikiTokenArray.forEachDictionaryByYomiTermId(
                            termId,
                            succinctBitVectorWikiTokenArray
                        ) { posTableIndex, wordCost, tokenNodeId ->
                            val tango = when (tokenNodeId) {
                                -2 -> yomiStr
                                -1 -> yomiStr.hiraToKata()
                                else -> wikiTangoTrie.getLetter(
                                    tokenNodeId,
                                    succinctBitVector = succinctBitVectorWikiTangoLBS
                                )
                            }
                            val leftId = wikiTokenArray.leftIds[posTableIndex.toInt()]
                            val node = Node(
                                l = leftId,
                                r = wikiTokenArray.rightIds[posTableIndex.toInt()],
                                score = wordCost.toInt(),
                                f = wordCost.toInt(),
                                g = wordCost.toInt(),
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(leftId),
                            )
                            addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "WIKI")
                        }
                    }
                }
            }

            // 6. Web辞書
            if (webYomiTrie != null && webTangoTrie != null && webTokenArray != null &&
                succinctBitVectorLBSwebYomi != null && succinctBitVectorwebTangoLBS != null &&
                succinctBitVectorwebTokenArray != null && succinctBitVectorIsLeafwebYomi != null
            ) {
                val commonPrefixSearchWeb = prefixSearch(
                    trie = webYomiTrie,
                    bitVector = succinctBitVectorLBSwebYomi,
                    start = i,
                )
                if (commonPrefixSearchWeb.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in commonPrefixSearchWeb) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex > 0) {
                        val termId =
                            webYomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafwebYomi)
                        val endIndex = i + yomiStr.length
                        if (endIndex <= reusablePrefixLength) continue
                        webTokenArray.forEachDictionaryByYomiTermId(
                            termId,
                            succinctBitVectorwebTokenArray
                        ) { posTableIndex, wordCost, tokenNodeId ->
                            val tango = when (tokenNodeId) {
                                -2 -> yomiStr
                                -1 -> yomiStr.hiraToKata()
                                else -> webTangoTrie.getLetter(
                                    tokenNodeId,
                                    succinctBitVector = succinctBitVectorwebTangoLBS
                                )
                            }
                            val leftId = webTokenArray.leftIds[posTableIndex.toInt()]
                            val node = Node(
                                l = leftId,
                                r = webTokenArray.rightIds[posTableIndex.toInt()],
                                score = wordCost.toInt(),
                                f = wordCost.toInt(),
                                g = wordCost.toInt(),
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(leftId),
                            )
                            addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "WEB")
                        }
                    }
                }
            }

            // 7. 人名辞書
            if (personYomiTrie != null && personTangoTrie != null && personTokenArray != null &&
                succinctBitVectorLBSpersonYomi != null && succinctBitVectorpersonTangoLBS != null &&
                succinctBitVectorpersonTokenArray != null && succinctBitVectorIsLeafpersonYomi != null
            ) {
                val commonPrefixSearchPerson = prefixSearch(
                    trie = personYomiTrie,
                    bitVector = succinctBitVectorLBSpersonYomi,
                    start = i,
                )
                if (commonPrefixSearchPerson.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in commonPrefixSearchPerson) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex > 0) {
                        val termId =
                            personYomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafpersonYomi)
                        val endIndex = i + yomiStr.length
                        if (endIndex <= reusablePrefixLength) continue
                        personTokenArray.forEachDictionaryByYomiTermId(
                            termId,
                            succinctBitVectorpersonTokenArray
                        ) { posTableIndex, wordCost, tokenNodeId ->
                            val tango = when (tokenNodeId) {
                                -2 -> yomiStr
                                -1 -> yomiStr.hiraToKata()
                                else -> personTangoTrie.getLetter(
                                    tokenNodeId,
                                    succinctBitVector = succinctBitVectorpersonTangoLBS
                                )
                            }
                            val leftId = personTokenArray.leftIds[posTableIndex.toInt()]
                            val node = Node(
                                l = leftId,
                                r = personTokenArray.rightIds[posTableIndex.toInt()],
                                score = wordCost.toInt(),
                                f = wordCost.toInt(),
                                g = wordCost.toInt(),
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(leftId),
                            )
                            addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "PERSON")
                        }
                    }
                }
            }

            // 8. Neologd辞書
            if (neologdYomiTrie != null && neologdTangoTrie != null && neologdTokenArray != null &&
                succinctBitVectorLBSneologdYomi != null && succinctBitVectorneologdTangoLBS != null &&
                succinctBitVectorneologdTokenArray != null && succinctBitVectorIsLeafneologdYomi != null
            ) {
                val commonPrefixSearchNeologd = prefixSearch(
                    trie = neologdYomiTrie,
                    bitVector = succinctBitVectorLBSneologdYomi,
                    start = i,
                )
                if (commonPrefixSearchNeologd.isNotEmpty()) foundInAnyDictionary = true
                for (prefixResult in commonPrefixSearchNeologd) {
                    val yomiStr = prefixResult.yomi
                    val nodeIndex = prefixResult.nodeIndex
                    if (nodeIndex > 0) {
                        val termId =
                            neologdYomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafneologdYomi)
                        val endIndex = i + yomiStr.length
                        if (endIndex <= reusablePrefixLength) continue
                        neologdTokenArray.forEachDictionaryByYomiTermId(
                            termId,
                            succinctBitVectorneologdTokenArray
                        ) { posTableIndex, wordCost, tokenNodeId ->
                            val tango = when (tokenNodeId) {
                                -2 -> yomiStr
                                -1 -> yomiStr.hiraToKata()
                                else -> neologdTangoTrie.getLetter(
                                    tokenNodeId,
                                    succinctBitVector = succinctBitVectorneologdTangoLBS
                                )
                            }
                            val leftId = neologdTokenArray.leftIds[posTableIndex.toInt()]
                            val node = Node(
                                l = leftId,
                                r = neologdTokenArray.rightIds[posTableIndex.toInt()],
                                score = wordCost.toInt(),
                                f = wordCost.toInt(),
                                g = wordCost.toInt(),
                                tango = tango,
                                yomiUsed = yomiStr,
                                len = yomiStr.length.toShort(),
                                sPos = i,
                                mozcAttributes = mozcAttributesFor(leftId),
                            )
                            addOrUpdateNode(graph, endIndex, node, graphNodeDedupMode, graphNodeTrace, str, "NEOLOGD")
                        }
                    }
                }
            }

            // An append can complete a dictionary word that did not exist in the previous
            // prefix. Remove the now-invalid unknown fallback retained by the incremental graph.
            if (foundInAnyDictionary && reusablePrefixLength >= 0) {
                val fallbackEndIndex = i + 1
                val removesStablePrefixNode =
                    fallbackEndIndex < reusablePrefixLength &&
                        graph[fallbackEndIndex].orEmpty().any {
                            it.candidateSource == CandidateSource.UNKNOWN && it.sPos == i
                        }
                if (removesStablePrefixNode) {
                    // A dictionary match completed by the appended character can invalidate an
                    // older unknown fallback. Restore the complete prefix and deliberately fall
                    // back to full DP for this uncommon transition.
                    invalidateForwardDpReuseAndRestoreCompletePrefix()
                }
                graph[fallbackEndIndex]?.removeAll {
                    it.candidateSource == CandidateSource.UNKNOWN && it.sPos == i
                }
                if (graph[fallbackEndIndex]?.isEmpty() == true) {
                    graph.remove(fallbackEndIndex)
                }
            }

            // 8.5 未知語・かな区間ノード（根幹第2段階、kanaSpanNodes のときだけ）:
            // 読み2〜8字のひらがな/カタカナ表記を名詞一般（1851）で常時並行追加する。
            // 辞書に無い語・相手の表記（学校いった）・タイプミス混じりが候補になれる経路。
            // 同一区間・同一表記のノードが既にあれば重複させない。助詞で始まる/終わる区間は
            // 文節境界をまたぎやすいので加算して抑える。
            if ((kanaSpanNodes || kanaSpanExprOnly) && str[i] in 'ぁ'..'ゖ') {
                val maxLen = minOf(8, str.length - i)
                for (len in 2..maxLen) {
                    val yomi = str.substring(i, i + len)
                    if (yomi.any { it !in 'ぁ'..'ゖ' && it != 'ー' }) break
                    val endIndex = i + len
                    if (endIndex <= reusablePrefixLength) continue
                    var cost = if (kanaSpanExprOnly) kanaSpanExprBase + kanaSpanExprPerChar * len
                        else kanaSpanBase + kanaSpanPerChar * len
                    if (yomi.first() in "はがをへ" || yomi.last() in "はがをへにとものや") {
                        cost += kanaSpanParticlePenalty
                    }
                    for ((surface, extra) in listOf(yomi to 0, yomi.hiraToKata() to kanaSpanKataExtra)) {
                        // 表現バンク限定: 画面・確定にある表記そのものだけ（相手表記・未知語の救済、枠を食わない）
                        if (kanaSpanExprOnly && (lexicon == null || lexicon.wordBonus(surface) <= 0)) continue
                        val exists = graph[endIndex]?.any { it.sPos == i && it.tango == surface } == true
                        if (exists) continue
                        val c = cost + extra
                        addOrUpdateNode(
                            graph, endIndex,
                            Node(
                                l = KANA_SPAN_POS_ID, r = KANA_SPAN_POS_ID,
                                score = c, f = c, g = c,
                                tango = surface, yomiUsed = yomi,
                                len = len.toShort(), sPos = i,
                                mozcAttributes = mozcAttributesFor(KANA_SPAN_POS_ID),
                                candidateSource = CandidateSource.UNKNOWN,
                            ),
                            graphNodeDedupMode, graphNodeTrace, str, "KANA",
                        )
                    }
                }
            }

            // 9. Mozc-style alphabet group node / unknown fallback
            if (i < str.length) {
                val isAsciiAlphabet = str[i].isAsciiAlphabet()
                // Mozc's ImmutableConverter::AddCharacterTypeBasedNodes runs after every
                // dictionary lookup and adds a maximal same-script/form alphabet node in
                // parallel with dictionary nodes.  Our old fallback ran only when no dictionary
                // entry existed, so one-letter entries suppressed the `abc` group and the strict
                // boundary checker severed the path between letters.
                if (!isAsciiAlphabet && foundInAnyDictionary) continue
                val endExclusive = if (isAsciiAlphabet) {
                    var end = i + 1
                    while (end < str.length && str[end].isAsciiAlphabet()) end++
                    end
                } else {
                    i + 1
                }
                val yomiStr = str.substring(i, endExclusive)
                val endIndex = i + yomiStr.length
                if (endIndex <= reusablePrefixLength) continue
                val wordCost = if (isAsciiAlphabet) {
                    if (yomiStr.length > 1) MOZC_MAX_WORD_COST / 2 else MOZC_MAX_WORD_COST
                } else {
                    10000
                }
                val posId = if (isAsciiAlphabet) MOZC_UNKNOWN_POS_ID else 0
                val unknownNode = Node(
                    l = posId,
                    r = posId,
                    score = wordCost,
                    f = wordCost,
                    g = wordCost,
                    tango = yomiStr, // 読みをそのまま単語とする
                    yomiUsed = yomiStr,
                    len = yomiStr.length.toShort(),
                    sPos = i,
                    mozcAttributes = mozcAttributesFor(posId),
                    candidateSource = CandidateSource.UNKNOWN,
                )
                unknownNode.provenance = unknownNode.provenance or NodeProvenance.UNKNOWN
                // 未知語は重複を考慮せずそのまま追加する
                graph.computeIfAbsent(endIndex) { mutableListOf() }.add(unknownNode)
                graphNodeTrace?.add(unknownNode.toTrace(str, endIndex, "UNKNOWN", "ADDED"))
            }
        }
        // 画面の人名・地名（ScreenNames、2026-12-09）: 読める区間を探し、辞書に無い表記ならノードを足す。区間は最終の 1 位の段が使う。
        val screenNameList = if (ScreenNames.enabled) lexicon?.names.orEmpty() else emptyList()
        if (screenNameList.isEmpty()) {
            ScreenNames.forget(str)
        } else {
            val matches = ScreenNames.findMatches(
                input = str,
                names = screenNameList,
                nodesAt = { p ->
                    nodesStartingAt(graph, str, p).filter { it.candidateSource != CandidateSource.UNKNOWN }
                        .map { ScreenNames.Piece(it.tango, it.len.toInt(), it.l) }
                },
                rendakuAt = { p ->
                    val c = ScreenNames.devoice(str[p])
                    if (c == null) emptyList() else {
                        val mod = str.substring(0, p) + c + str.substring(p + 1)
                        val out = ArrayList<ScreenNames.Piece>()
                        val res = yomiTrie.commonPrefixSearchWithProgress(str = mod, start = p, succinctBitVector = succinctBitVectorLBSYomi).results
                        for (r in res) {
                            if (r.nodeIndex <= 0 || r.yomi.length > 4) continue
                            val termId = yomiTrie.getTermId(r.nodeIndex, succinctBitVectorIsLeafYomi)
                            tokenArray.forEachDictionaryByYomiTermId(termId, succinctBitVectorTokenArray) { posTableIndex, _, tokenNodeId ->
                                if (tokenNodeId < 0) return@forEachDictionaryByYomiTermId
                                val tango = tangoTrie.getLetter(tokenNodeId, succinctBitVector = succinctBitVectorTangoLBS)
                                if (tango.length == 1 && ScreenNames.isKanji(tango[0])) {
                                    out += ScreenNames.Piece(tango, r.yomi.length, tokenArray.leftIds[posTableIndex.toInt()])
                                }
                            }
                        }
                        out
                    }
                },
            )
            ScreenNames.record(str, matches)
            for (m in matches) {
                if (m.dictName) continue
                val exists = graph[m.end]?.any { it.sPos == m.start && it.tango == m.surface } == true
                if (exists) continue
                val pos = if (m.kind == ScreenNames.KIND_PLACE) ScreenNames.PLACE_POS else ScreenNames.PERSON_POS
                val yomi = str.substring(m.start, m.end)
                addOrUpdateNode(
                    graph, m.end,
                    Node(
                        l = pos, r = pos, score = ScreenNames.NODE_COST, f = ScreenNames.NODE_COST, g = ScreenNames.NODE_COST,
                        tango = m.surface, yomiUsed = yomi, len = yomi.length.toShort(), sPos = m.start,
                        mozcAttributes = mozcAttributesFor(pos),
                    ),
                    graphNodeDedupMode, graphNodeTrace, str, CONTEXT_SOURCE,
                )
            }
        }
        val updatedCache = CachedGraph(
            input = str,
            signature = signature,
            graph = graph.deepCopyForGraphBuild(),
            screenNameMatches = if (screenNameList.isEmpty()) null else ScreenNames.matchesFor(str),
            contextBonusApplied = contextBonusApplied,
            contextBonusWords = contextBonusWords.toList(),
        )
        cachedGraph = updatedCache
        (graph as? IncrementalGraph)?.buildToken = updatedCache
        return finishGraph(graph, str, lexicon, learnedCostNow, recordToken = updatedCache)
    }

    /** 構築後の共通処理（固有名詞の区間・文脈の状態表示・学習した区切り）。新規構築と同じ入力の写しの両方で通る。 */
    private fun finishGraph(
        graph: MutableMap<Int, MutableList<Node>>,
        str: String,
        lexicon: ContextLexicon?,
        learnedCostNow: Long,
        recordToken: Any? = null,
    ): MutableMap<Int, MutableList<Node>> {
        // 固有名詞だけの語の区間（並べ替えが新しい名前を持ち込むのを止める歯止め用、ProperNounSpans）。
        // 同じ構築の写し（中身は記録したときと同じ）で、最後の記録がこの入力・この構築なら記録し直さない（h1213 S3）。
        val last = lastProperNounRecord
        if (!(skipRepeatedProperNounRecord && recordToken != null && ProperNounSpans.enabled &&
                last != null && last.first == str && last.second === recordToken)
        ) {
            ProperNounSpans.record(str, graph)
            lastProperNounRecord = if (recordToken != null && ProperNounSpans.enabled) str to recordToken else null
        }
        if (lexicon != null) {
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenContextStore.noteLatticeContext(str, contextBonusApplied, contextBonusWords.toList())
        }
        // チップで直した区切りの一般化（LearnedBoundaries）。キャッシュは調整前のまま残し、返すグラフだけに反映する。
        if (LearnedBoundaries.enabled) {
            val leftmost = LearnedBoundaries.shared.applyTo(graph, str, learnedCostNow)
            val incremental = graph as? IncrementalGraph
            if (leftmost >= 0 && incremental != null && incremental.forwardDpReusableThroughEndIndex > leftmost) {
                incremental.forwardDpReusableThroughEndIndex = leftmost
            }
        }
        return graph
    }

    /** str[i..) から始まるノード（終わりの位置ごとの一覧から sPos == i のもの）。 */
    private fun nodesStartingAt(graph: Map<Int, List<Node>>, str: String, i: Int): List<Node> {
        val out = ArrayList<Node>()
        for (end in i + 1..minOf(str.length, i + 24)) {
            graph[end]?.forEach { if (it.sPos == i) out += it }
        }
        return out
    }

    private fun Node.copyForGraphBuild(): Node = copy(
        f = score,
        g = score,
        prev = null,
        next = null,
        adjustedScore = score,
    )

    private fun MutableMap<Int, MutableList<Node>>.deepCopyForGraphBuild(): MutableMap<Int, MutableList<Node>> =
        LinkedHashMap<Int, MutableList<Node>>(size).also { copy ->
            forEach { (endIndex, nodes) ->
                copy[endIndex] = nodes.mapTo(mutableListOf()) { it.copyForGraphBuild() }
            }
        }

    private fun Char.isAsciiAlphabet(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    private fun conversionSignature(
        yomiTrie: LOUDSWithTermId,
        englishReadingYomiTrie: LOUDSWithTermId?,
        wikiYomiTrie: LOUDSWithTermId?,
        webYomiTrie: LOUDSWithTermId?,
        personYomiTrie: LOUDSWithTermId?,
        neologdYomiTrie: LOUDSWithTermId?,
        userDictionaryRepository: UserDictionaryRepository?,
        learnRepository: LearnRepository?,
        beamWidth: Int,
        graphNodeDedupMode: GraphNodeDedupMode,
        mozcNodeAttributeTable: MozcNodeAttributeTable?,
    ): Int {
        var result = System.identityHashCode(yomiTrie)
        result = 31 * result + System.identityHashCode(englishReadingYomiTrie)
        result = 31 * result + System.identityHashCode(wikiYomiTrie)
        result = 31 * result + System.identityHashCode(webYomiTrie)
        result = 31 * result + System.identityHashCode(personYomiTrie)
        result = 31 * result + System.identityHashCode(neologdYomiTrie)
        result = 31 * result + System.identityHashCode(systemUserYomiTrie)
        result = 31 * result + System.identityHashCode(userDictionaryRepository)
        result = 31 * result + (userDictionaryRepository?.conversionRevision?.hashCode() ?: 0)
        result = 31 * result + System.identityHashCode(learnRepository)
        // 時間なしの行だけを入れるとき（h1213 N4）は、その行が変わったときだけ上がる版を使う
        result = 31 * result + (
            if (UserHistoryStage.skipTimedLearnedRowsInLattice && LearnRepository.untimedLatticeBucket) learnRepository?.latticeRevision?.hashCode() ?: 0
            else learnRepository?.conversionRevision?.hashCode() ?: 0
        )
        result = 31 * result + beamWidth
        result = 31 * result + graphNodeDedupMode.hashCode()
        // 根幹第2段階の切り替え（評価で同じプロセス内に条件を変えてもキャッシュを混ぜない）
        result = 31 * result + dedupKeyV2.hashCode()
        result = 31 * result + kanaSpanNodes.hashCode()
        if (kanaSpanNodes) {
            result = 31 * result + kanaSpanBase
            result = 31 * result + kanaSpanPerChar
            result = 31 * result + kanaSpanKataExtra
            result = 31 * result + kanaSpanParticlePenalty
        }
        result = 31 * result + kanaSpanExprOnly.hashCode()
        if (kanaSpanExprOnly) {
            result = 31 * result + kanaSpanExprBase
            result = 31 * result + kanaSpanExprPerChar
        }
        result = 31 * result + System.identityHashCode(mozcNodeAttributeTable)
        // S9 差分辺（既定オフ）のオン/オフ・辞書差し替えで前のグラフを使い回さない
        result = 31 * result + S9DiffLexicon.stateStamp()
        if (signatureIncludesLatticeTables) {
            // 遅れて読まれる表（ラティス LM・odd・entry_drop）が変わったら、前の打鍵のグラフ・前向き DP を使い回さない（h1213 N3）
            result = 31 * result + System.identityHashCode(com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost.table)
            result = 31 * result + SystemDictionaryErrata.stateStamp()
        }
        return result
    }

    companion object {
        /**
         * 根幹第2段階: 重複ノード統合キーに開始位置・読み長・出典保護を入れる。
         * false で従来の（表記, l, r）キー（評価の比較用）。
         */
        @JvmStatic
        @Volatile
        var dedupKeyV2: Boolean = true

        /**
         * 根幹第2段階: 未知語・かな区間ノード（読み2〜8字のひらがな/カタカナ表記、名詞一般）を
         * 全位置に常時追加する。辞書に無い語・相手の表記が候補になれる経路を作る。
         * コスト = kanaSpanBase + kanaSpanPerChar × 読み長（カタカナは +kanaSpanKataExtra）。
         */
        @JvmStatic
        @Volatile
        var kanaSpanNodes: Boolean = false
        @JvmStatic
        @Volatile
        var kanaSpanBase: Int = 20000
        @JvmStatic
        @Volatile
        var kanaSpanPerChar: Int = 2000
        @JvmStatic
        @Volatile
        var kanaSpanKataExtra: Int = 500
        /** 助詞で始まる/終わるかな区間への加算（文節境界をまたぐ区間を抑える）。 */
        @JvmStatic
        @Volatile
        var kanaSpanParticlePenalty: Int = 3000
        /** 表現バンク限定かな区間: 画面・確定の表現そのものと一致する区間だけ安く入れる（既定オフ）。 */
        @JvmStatic @Volatile var kanaSpanExprOnly: Boolean = false
        @JvmStatic @Volatile var kanaSpanExprBase: Int = 9000
        @JvmStatic @Volatile var kanaSpanExprPerChar: Int = 800

        /** 出典の保護順位。ユーザー辞書・学習は安いシステムノードに置き換わらない。 */
        internal fun sourceRank(source: CandidateSource): Int = when (source) {
            CandidateSource.USER_DICTIONARY, CandidateSource.LEARNED_DICTIONARY -> 2
            CandidateSource.SYSTEM -> 1
            CandidateSource.UNKNOWN -> 0
        }

        /** 同じ入力のグラフ再利用（lean-1211）。false で従来どおり毎回全区間を構築する（評価の比較用）。 */
        @JvmStatic
        @Volatile
        var sameInputReuseEnabled: Boolean = true

        /** グラフ・前向き DP のキャッシュの鍵にラティス LM の表と辞書の不良項目表の状態を入れる（h1213 N3）。false で従来の鍵。 */
        @JvmStatic
        @Volatile
        var signatureIncludesLatticeTables: Boolean = true

        /** 同じ構築の写しで固有名詞の区間を記録し直さない（h1213 S3、記録の中身は同じ）。false で毎回記録する。 */
        @JvmStatic
        @Volatile
        var skipRepeatedProperNounRecord: Boolean = true

        /** 最後に [ProperNounSpans.record] した入力と構築（どの GraphBuilder からでも、記録のたびに置き換える）。 */
        @Volatile
        private var lastProperNounRecord: Pair<String, Any>? = null
        // app/src/main/assets/id.def: 名詞,サ変接続,*,*,*,*,*
        const val MOZC_UNKNOWN_POS_ID: Short = 1841
        // app/src/main/assets/id.def: 名詞,一般,*,*,*,*,*（文脈カタカナ語・学習既定と同じ）
        const val KANA_SPAN_POS_ID: Short = 1851
        const val MOZC_MAX_WORD_COST = 32767
        const val CONTEXT_SOURCE = "CONTEXT"
        /** 文脈の語を同じ区間の文脈にない学習の語よりどれだけ安くするか（[preferContextOverLearned]）。 */
        const val CONTEXT_OVER_LEARNED_MARGIN = 1000
    }
}
