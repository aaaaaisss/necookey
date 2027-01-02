package com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm

import com.kazumaproject.core.domain.extensions.isAllFullWidthNumericSymbol
import com.kazumaproject.core.domain.extensions.isAllHalfWidthNumericSymbol
import com.kazumaproject.graph.CandidateSource
import com.kazumaproject.graph.MozcNodeAttributes
import com.kazumaproject.graph.MozcNodeType
import com.kazumaproject.graph.Node
import com.kazumaproject.graph.NodeProvenance
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.Other.BOS
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.graph.IncrementalGraphMetadata
import com.kazumaproject.markdownhelperkeyboard.converter.graph.NumberCounterNodes
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryCheckResult
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryChecker
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryMode
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.EmptySystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.converter.trace.BoundaryTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.CandidateTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ForwardDpTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.PenaltyTrace
import timber.log.Timber
import java.util.PriorityQueue

class FindPath(
    private val ngramRuleScorerProvider: () -> NgramRuleScorer = { defaultNgramRuleScorer },
    private val systemNgramDictionaryProvider: () -> SystemNgramDictionary = { EmptySystemNgramDictionary },
    private var mozcSegmenterProvider: () -> MozcSegmenter? = { null },
    private var mozcBoundaryModeProvider: () -> MozcBoundaryMode = { MozcBoundaryMode.STRICT },
) {

    internal data class ForwardDpCache(
        val inputLength: Int,
        val conversionSignature: Int,
        val connectionMatrixIdentity: Int,
        val beamWidth: Int,
        /** ビーム層化・上限拡大ノブの署名（ノブを変えたら刈り済みリストを使い回さない）。 */
        val beamKnobSignature: Int = 0,
        val nodesBeforePreviousEnd: Map<Int, MutableList<Node>>,
        /** 前向き DP を計算したグラフの構築（[IncrementalGraphMetadata.buildToken]）。もう一方の経路（文節なし）は null。 */
        val buildToken: Any? = null,
    )

    @Volatile
    private var forwardDpCache: ForwardDpCache? = null

    /**
     * 後方探索スクラッチの再利用（打鍵ごとの確保・テーブル成長を避ける）。変換は単一スレッド
     * 実行器＋セッション mutex で直列だが、念のためスレッドごとに分け、再入時は新規を使う。
     * 中身は begin() が毎回初期化するので結果は変わらない。
     */
    private val scratchLocal = ThreadLocal<BackwardSearchScratch>()
    private val scratchInUse = ThreadLocal<Boolean>()

    private fun acquireScratch(): BackwardSearchScratch {
        if (scratchInUse.get() == true) return BackwardSearchScratch()
        scratchInUse.set(true)
        return scratchLocal.get() ?: BackwardSearchScratch().also { scratchLocal.set(it) }
    }

    private fun releaseScratch(scratch: BackwardSearchScratch) {
        if (scratch === scratchLocal.get()) scratchInUse.set(false)
    }

    internal class PathQueueElement {
        lateinit var node: Node
        var priorityCost: Int = 0
        var backwardCost: Int = 0
        var next: PathQueueElement? = null
        var outputPathId: Int = 0
        var sourceMask: Int = 0
        var insertionOrder: Long = 0

        fun set(
            node: Node,
            priorityCost: Int,
            backwardCost: Int,
            next: PathQueueElement?,
            outputPathId: Int,
            sourceMask: Int,
        ): PathQueueElement {
            this.node = node
            this.priorityCost = priorityCost
            this.backwardCost = backwardCost
            this.next = next
            this.outputPathId = outputPathId
            this.sourceMask = sourceMask
            return this
        }
    }

    /** Canonical persistent character paths make equal output text share one integer id. */
    internal class CharPathArena(initialNodeCapacity: Int = 512) {
        private var characters = CharArray(initialNodeCapacity.coerceAtLeast(2))
        private var nextIds = IntArray(characters.size)
        private var lengths = IntArray(characters.size)
        private var containsDigit = BooleanArray(characters.size)
        private var tableIds = IntArray(tableSize(initialNodeCapacity * 2))
        private var nodeCount = 1 // id 0 is the empty path

        fun reset() {
            nodeCount = 1
            tableIds.fill(0)
        }

        fun prepend(segment: String, suffixId: Int): Int {
            var result = suffixId
            for (index in segment.lastIndex downTo 0) {
                result = intern(segment[index], result)
            }
            return result
        }

        fun prependChar(character: Char, suffixId: Int): Int = intern(character, suffixId)

        fun asString(pathId: Int): String = buildString(lengths[pathId]) {
            var current = pathId
            while (current != 0) {
                append(characters[current])
                current = nextIds[current]
            }
        }

        fun asPositions(pathId: Int): List<Int> {
            val result = ArrayList<Int>(lengths[pathId])
            var current = pathId
            while (current != 0) {
                result.add(characters[current].code)
                current = nextIds[current]
            }
            return result
        }

        fun containsDigit(pathId: Int): Boolean = containsDigit[pathId]

        private fun intern(character: Char, nextId: Int): Int {
            if (nodeCount * 10 >= tableIds.size * 6) growTable()
            var slot = hash(character, nextId) and (tableIds.size - 1)
            while (true) {
                val existingId = tableIds[slot]
                if (existingId == 0) break
                if (characters[existingId] == character && nextIds[existingId] == nextId) {
                    return existingId
                }
                slot = (slot + 1) and (tableIds.size - 1)
            }
            if (nodeCount == characters.size) {
                characters = characters.copyOf(characters.size * 2)
                nextIds = nextIds.copyOf(characters.size)
                lengths = lengths.copyOf(characters.size)
                containsDigit = containsDigit.copyOf(characters.size)
            }
            val newId = nodeCount++
            characters[newId] = character
            nextIds[newId] = nextId
            lengths[newId] = lengths[nextId] + 1
            containsDigit[newId] = character.isDigit() || containsDigit[nextId]
            tableIds[slot] = newId
            return newId
        }

        private fun growTable() {
            tableIds = IntArray(tableIds.size * 2)
            for (id in 1 until nodeCount) {
                var slot = hash(characters[id], nextIds[id]) and (tableIds.size - 1)
                while (tableIds[slot] != 0) slot = (slot + 1) and (tableIds.size - 1)
                tableIds[slot] = id
            }
        }

        private companion object {
            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(character: Char, nextId: Int): Int {
                var result = 31 * character.code + nextId
                result = result xor (result ushr 16)
                result *= -2048144789
                return result xor (result ushr 13)
            }
        }
    }

    internal class PathPriorityQueue(initialCapacity: Int = 256) {
        private var elements = arrayOfNulls<PathQueueElement>(initialCapacity.coerceAtLeast(1))
        private var nextInsertionOrder = 0L
        var size: Int = 0
            private set

        fun isNotEmpty(): Boolean = size != 0

        fun clear() {
            for (index in 0 until size) elements[index] = null
            size = 0
            nextInsertionOrder = 0L
        }

        fun add(element: PathQueueElement) {
            element.insertionOrder = nextInsertionOrder++
            if (size == elements.size) elements = elements.copyOf(elements.size * 2)
            var index = size++
            while (index > 0) {
                val parentIndex = (index - 1) ushr 1
                val parent = checkNotNull(elements[parentIndex])
                if (compare(element, parent) >= 0) break
                elements[index] = parent
                index = parentIndex
            }
            elements[index] = element
        }

        fun poll(): PathQueueElement? {
            if (size == 0) return null
            val result = elements[0]
            val lastIndex = --size
            val last = elements[lastIndex]
            elements[lastIndex] = null
            if (lastIndex != 0) {
                var index = 0
                val half = size ushr 1
                while (index < half) {
                    var childIndex = (index shl 1) + 1
                    var child = checkNotNull(elements[childIndex])
                    val rightIndex = childIndex + 1
                    if (rightIndex < size) {
                        val right = checkNotNull(elements[rightIndex])
                        if (compare(right, child) < 0) {
                            childIndex = rightIndex
                            child = right
                        }
                    }
                    if (compare(checkNotNull(last), child) <= 0) break
                    elements[index] = child
                    index = childIndex
                }
                elements[index] = last
            }
            return result
        }

        private fun compare(first: PathQueueElement, second: PathQueueElement): Int {
            var comparison = first.priorityCost.compareTo(second.priorityCost)
            if (comparison == 0) comparison = first.node.sPos.compareTo(second.node.sPos)
            if (comparison == 0) comparison = first.node.len.compareTo(second.node.len)
            if (comparison == 0 && first.node !== second.node) {
                comparison = tiedNodeOrder.compare(first.node, second.node)
            }
            // 同じノードを通る同点の経路は積んだ順（本家 #1389）。
            if (comparison == 0) comparison = first.insertionOrder.compareTo(second.insertionOrder)
            return comparison
        }
    }

    /**
     * Reusable working memory for one conversion session's K-best backward search.
     *
     * The old implementation recreated one queue element, output-path object, state-key object,
     * hash-map entry and priority-queue backing array for practically every explored lattice edge
     * on every key press.  None of those objects escape the query.  A Mozc-style session can own
     * this arena and reuse it after the previous query has completed, while the legacy path still
     * gets an isolated one-shot arena.
     */
    internal class BackwardSearchScratch {
        val queue = PathPriorityQueue()
        private val splitNodeIdByKey = HashMap<SplitNodeSemanticKey, Int>()
        val bestBackwardCostByState = StateCostTable()
        val bestSplitCostsByState = KBestStateCostTable(MAX_BUNSETSU_SPLIT_PATTERNS)

        // enumStateK 影ノブ用（既定0=未使用）。K が変わったら表を作り直す。
        var enumStateCosts: KBestStateCostTable? = null
            private set
        private var enumStateTableK = 0

        fun prepareEnumStateTable() {
            val k = enumStateK
            if (k <= 0) {
                enumStateCosts = null
                enumStateTableK = 0
                return
            }
            if (enumStateCosts == null || enumStateTableK != k) {
                enumStateCosts = KBestStateCostTable(k.coerceAtMost(127))
                enumStateTableK = k
            }
            enumStateCosts?.clear()
        }
        val expansionCache = ExpansionCache()
        val charPathArena = CharPathArena()

        private val queueElementPool = ArrayList<PathQueueElement>(4096)
        private var queueElementCount = 0
        var requiredSuffixNodeCount: Int = 0
            private set
        var stateRejectionCount: Int = 0
            private set
        var expansionCacheHitCount: Int = 0
        var expansionCacheMissCount: Int = 0

        fun begin(
            graph: MutableMap<Int, MutableList<Node>>,
            preserveNodeIds: Boolean,
            connectionMatrix: ConnectionMatrix.CostTable,
            ngramRuleScorer: NgramRuleScorer,
            mozcSegmenter: MozcSegmenter?,
            boundaryMode: MozcBoundaryMode?,
        ) {
            queue.clear()
            bestBackwardCostByState.clear()
            bestSplitCostsByState.clear()
            prepareEnumStateTable()
            charPathArena.reset()
            queueElementCount = 0
            stateRejectionCount = 0
            expansionCacheHitCount = 0
            expansionCacheMissCount = 0
            if (!preserveNodeIds) {
                expansionCache.reset()
                // queueElementPool は保持する: 要素は set() で全フィールド上書きされ、
                // insertionOrder も add() で振り直されるため、再利用しても結果は変わらない。
            } else {
                // Expansion keys include the predecessor-list identity. A one-character append
                // replaces the restored frontier list, while older pruned lists retain their
                // identity, so only the changed frontier and new suffix miss the cache.
                expansionCache.prepareForIncrementalQuery()
            }
            expansionCache.configure(
                connectionMatrix = connectionMatrix,
                ngramRuleScorer = ngramRuleScorer,
                mozcSegmenter = mozcSegmenter,
                boundaryMode = boundaryMode,
            )
            requiredSuffixNodeCount = ngramRuleScorer.requiredSuffixNodeCount
            // ID はノード自体に持たせる（IdentityHashMap 引きをホットパスから外す）。
            // 割り当て順は従来（BOS 先頭、グラフ走査順）と同じなので ID の値も同じ。
            var nextId = 0
            BOS.searchId = nextId++
            graph.values.forEach { nodes ->
                nodes.forEach { node ->
                    if (node !== BOS) node.searchId = nextId++
                }
            }
        }

        fun reset() {
            queue.clear()
            bestBackwardCostByState.clear()
            bestSplitCostsByState.clear()
            expansionCache.reset()
            queueElementPool.clear()
            charPathArena.reset()
            queueElementCount = 0
            stateRejectionCount = 0
            expansionCacheHitCount = 0
            expansionCacheMissCount = 0
        }

        fun discardInFlightWork() {
            queue.clear()
            bestBackwardCostByState.clear()
            bestSplitCostsByState.clear()
            charPathArena.reset()
            queueElementCount = 0
            stateRejectionCount = 0
            expansionCacheHitCount = 0
            expansionCacheMissCount = 0
        }

        fun queueElementCount(): Int = queueElementCount

        fun recordStateRejection() {
            stateRejectionCount++
        }

        fun queueElement(
            node: Node,
            priorityCost: Int,
            backwardCost: Int,
            next: PathQueueElement?,
            outputPathId: Int,
            sourceMask: Int,
        ): PathQueueElement {
            val element = if (queueElementCount < queueElementPool.size) {
                queueElementPool[queueElementCount]
            } else {
                PathQueueElement().also(queueElementPool::add)
            }
            queueElementCount++
            return element.set(node, priorityCost, backwardCost, next, outputPathId, sourceMask)
        }

        fun prependOutput(segment: String, suffixId: Int): Int =
            charPathArena.prepend(segment, suffixId)

        fun outputString(pathId: Int): String = charPathArena.asString(pathId)

        fun outputContainsDigit(pathId: Int): Boolean = charPathArena.containsDigit(pathId)

        fun prependSplitPosition(position: Int, suffixId: Int): Int =
            charPathArena.prependChar(position.toChar(), suffixId)

        fun splitPositions(pathId: Int): List<Int> = charPathArena.asPositions(pathId)

        fun prepareSplitNodeIds(
            graph: MutableMap<Int, MutableList<Node>>,
            ngramRuleScorer: NgramRuleScorer,
        ) {
            splitNodeIdByKey.clear()
            fun register(node: Node) {
                val firstYomi = node.yomiUsed.firstOrNull()
                val key = SplitNodeSemanticKey(
                    startPosition = node.sPos,
                    leftId = node.l,
                    adjustedScore = node.adjustedScore,
                    forwardCost = node.f,
                    mozcNodeType = node.mozcNodeType.ordinal,
                    ngramWordClass = ngramRuleScorer.wordClass(node),
                    ngramLeftIdClass = ngramRuleScorer.leftIdClass(node),
                    ngramRightIdClass = ngramRuleScorer.rightIdClass(node),
                    startsWithAsciiAlphabet = firstYomi != null &&
                        (firstYomi in 'a'..'z' || firstYomi in 'A'..'Z'),
                )
                node.searchSplitId = splitNodeIdByKey.getOrPut(key) { splitNodeIdByKey.size }
            }
            register(BOS)
            graph.values.forEach { nodes -> nodes.forEach(::register) }
        }
    }

    internal data class SplitNodeSemanticKey(
        val startPosition: Int,
        val leftId: Short,
        val adjustedScore: Int,
        val forwardCost: Int,
        val mozcNodeType: Int,
        val ngramWordClass: Int,
        val ngramLeftIdClass: Int,
        val ngramRightIdClass: Int,
        val startsWithAsciiAlphabet: Boolean,
    )

    internal class ExpansionList(
        val previousNodes: Array<Node?>,
        val localCosts: IntArray,
        val size: Int,
    )

    /**
     * Memoizes the immutable part of a backward expansion.  For an appended input, most lattice
     * nodes and their following 3-node n-gram context are identical to the previous key press.
     * Boundary validation, matrix lookup and n-gram scoring for those states therefore need to be
     * performed only once per session.
     */
    internal class ExpansionCache(initialCapacity: Int = 256) {
        private var currentNode = IntArray(tableSize(initialCapacity))
        private var nextNode1 = IntArray(currentNode.size)
        private var nextNode2 = IntArray(currentNode.size)
        private var nextNode3 = IntArray(currentNode.size)
        private var adjustedScore = IntArray(currentNode.size)
        private var predecessorLists = arrayOfNulls<List<Node>>(currentNode.size)
        private var values = arrayOfNulls<ExpansionList>(currentNode.size)
        private var stamps = IntArray(currentNode.size)
        private var generation = 1
        private var entryCount = 0
        private var configured = false
        private var configuredConnectionMatrix: ConnectionMatrix.CostTable? = null
        private var configuredNgramRuleScorer: NgramRuleScorer? = null
        private var configuredMozcSegmenter: MozcSegmenter? = null
        private var configuredBoundaryMode: MozcBoundaryMode? = null

        fun configure(
            connectionMatrix: ConnectionMatrix.CostTable,
            ngramRuleScorer: NgramRuleScorer,
            mozcSegmenter: MozcSegmenter?,
            boundaryMode: MozcBoundaryMode?,
        ) {
            if (
                !configured ||
                configuredConnectionMatrix !== connectionMatrix ||
                configuredNgramRuleScorer !== ngramRuleScorer ||
                configuredMozcSegmenter !== mozcSegmenter ||
                configuredBoundaryMode != boundaryMode
            ) {
                reset()
                configured = true
                configuredConnectionMatrix = connectionMatrix
                configuredNgramRuleScorer = ngramRuleScorer
                configuredMozcSegmenter = mozcSegmenter
                configuredBoundaryMode = boundaryMode
            }
        }

        fun clear() {
            entryCount = 0
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun reset() {
            clear()
            predecessorLists.fill(null)
            values.fill(null)
            configured = false
            configuredConnectionMatrix = null
            configuredNgramRuleScorer = null
            configuredMozcSegmenter = null
            configuredBoundaryMode = null
        }

        fun prepareForIncrementalQuery() {
            if (entryCount < MAX_RETAINED_ENTRY_COUNT) return
            clear()
            predecessorLists.fill(null)
            values.fill(null)
        }

        fun get(
            currentNode: Int,
            nextNode1: Int,
            nextNode2: Int,
            nextNode3: Int,
            adjustedScore: Int,
            predecessorList: List<Node>,
        ): ExpansionList? {
            var slot = hash(
                currentNode,
                nextNode1,
                nextNode2,
                nextNode3,
                adjustedScore,
                predecessorList,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.currentNode[slot] == currentNode &&
                    this.nextNode1[slot] == nextNode1 &&
                    this.nextNode2[slot] == nextNode2 &&
                    this.nextNode3[slot] == nextNode3 &&
                    this.adjustedScore[slot] == adjustedScore &&
                    this.predecessorLists[slot] === predecessorList
                ) return values[slot]
                slot = (slot + 1) and (stamps.size - 1)
            }
            return null
        }

        fun put(
            currentNode: Int,
            nextNode1: Int,
            nextNode2: Int,
            nextNode3: Int,
            adjustedScore: Int,
            predecessorList: List<Node>,
            value: ExpansionList,
        ) {
            if ((entryCount + 1) * 10 >= stamps.size * 6) grow()
            var slot = hash(
                currentNode,
                nextNode1,
                nextNode2,
                nextNode3,
                adjustedScore,
                predecessorList,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.currentNode[slot] == currentNode &&
                    this.nextNode1[slot] == nextNode1 &&
                    this.nextNode2[slot] == nextNode2 &&
                    this.nextNode3[slot] == nextNode3 &&
                    this.adjustedScore[slot] == adjustedScore &&
                    this.predecessorLists[slot] === predecessorList
                ) {
                    values[slot] = value
                    return
                }
                slot = (slot + 1) and (stamps.size - 1)
            }
            stamps[slot] = generation
            this.currentNode[slot] = currentNode
            this.nextNode1[slot] = nextNode1
            this.nextNode2[slot] = nextNode2
            this.nextNode3[slot] = nextNode3
            this.adjustedScore[slot] = adjustedScore
            this.predecessorLists[slot] = predecessorList
            values[slot] = value
            entryCount++
        }

        private fun grow() {
            val oldCurrentNode = currentNode
            val oldNextNode1 = nextNode1
            val oldNextNode2 = nextNode2
            val oldNextNode3 = nextNode3
            val oldAdjustedScore = adjustedScore
            val oldPredecessorLists = predecessorLists
            val oldValues = values
            val oldStamps = stamps
            val oldGeneration = generation

            currentNode = IntArray(oldCurrentNode.size * 2)
            nextNode1 = IntArray(currentNode.size)
            nextNode2 = IntArray(currentNode.size)
            nextNode3 = IntArray(currentNode.size)
            adjustedScore = IntArray(currentNode.size)
            predecessorLists = arrayOfNulls(currentNode.size)
            values = arrayOfNulls(currentNode.size)
            stamps = IntArray(currentNode.size)
            generation = 1
            entryCount = 0
            oldStamps.indices.forEach { slot ->
                if (oldStamps[slot] == oldGeneration) {
                    put(
                        currentNode = oldCurrentNode[slot],
                        nextNode1 = oldNextNode1[slot],
                        nextNode2 = oldNextNode2[slot],
                        nextNode3 = oldNextNode3[slot],
                        adjustedScore = oldAdjustedScore[slot],
                        predecessorList = checkNotNull(oldPredecessorLists[slot]),
                        value = checkNotNull(oldValues[slot]),
                    )
                }
            }
        }

        private companion object {
            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(
                currentNode: Int,
                nextNode1: Int,
                nextNode2: Int,
                nextNode3: Int,
                adjustedScore: Int,
                predecessorList: List<Node>,
            ): Int {
                var result = currentNode
                result = 31 * result + nextNode1
                result = 31 * result + nextNode2
                result = 31 * result + nextNode3
                result = 31 * result + adjustedScore
                result = 31 * result + System.identityHashCode(predecessorList)
                return result xor (result ushr 16)
            }

            const val MAX_RETAINED_ENTRY_COUNT = 32_768
        }
    }

    /** Open-addressed state table; clearing it retains capacity and allocates no entry objects. */
    internal class StateCostTable(initialCapacity: Int = 256) {
        private var nodeIdentity = IntArray(tableSize(initialCapacity))
        private var nextIdentity1 = IntArray(nodeIdentity.size)
        private var nextIdentity2 = IntArray(nodeIdentity.size)
        private var nextIdentity3 = IntArray(nodeIdentity.size)
        private var outputPathId = IntArray(nodeIdentity.size)
        private var sourceMask = IntArray(nodeIdentity.size)
        private var costs = IntArray(nodeIdentity.size)
        private var stamps = IntArray(nodeIdentity.size)
        private var generation = 1
        private var entryCount = 0

        fun clear() {
            entryCount = 0
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun putIfLower(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            outputPathId: Int,
            sourceMask: Int,
            cost: Int,
        ): Boolean {
            if ((entryCount + 1) * 10 >= stamps.size * 6) grow()
            var slot = hash(
                nodeIdentity,
                nextIdentity1,
                nextIdentity2,
                nextIdentity3,
                outputPathId,
                sourceMask,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.nodeIdentity[slot] == nodeIdentity &&
                    this.nextIdentity1[slot] == nextIdentity1 &&
                    this.nextIdentity2[slot] == nextIdentity2 &&
                    this.nextIdentity3[slot] == nextIdentity3 &&
                    this.sourceMask[slot] == sourceMask &&
                    this.outputPathId[slot] == outputPathId
                ) {
                    if (cost >= costs[slot]) return false
                    costs[slot] = cost
                    return true
                }
                slot = (slot + 1) and (stamps.size - 1)
            }
            // 状態表の上限（2026-12-30 実機 OOM: 英字混じりの読みで表が 800 万枠まで育った）。超えたら新しい状態は積まない。
            if (entryCount >= MAX_STATE_ENTRIES) return false
            stamps[slot] = generation
            this.nodeIdentity[slot] = nodeIdentity
            this.nextIdentity1[slot] = nextIdentity1
            this.nextIdentity2[slot] = nextIdentity2
            this.nextIdentity3[slot] = nextIdentity3
            this.outputPathId[slot] = outputPathId
            this.sourceMask[slot] = sourceMask
            costs[slot] = cost
            entryCount++
            return true
        }

        fun containsExactCost(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            outputPathId: Int,
            sourceMask: Int,
            cost: Int,
        ): Boolean {
            var slot = hash(
                nodeIdentity,
                nextIdentity1,
                nextIdentity2,
                nextIdentity3,
                outputPathId,
                sourceMask,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.nodeIdentity[slot] == nodeIdentity &&
                    this.nextIdentity1[slot] == nextIdentity1 &&
                    this.nextIdentity2[slot] == nextIdentity2 &&
                    this.nextIdentity3[slot] == nextIdentity3 &&
                    this.sourceMask[slot] == sourceMask &&
                    this.outputPathId[slot] == outputPathId
                ) return costs[slot] == cost
                slot = (slot + 1) and (stamps.size - 1)
            }
            return false
        }

        private fun grow() {
            val oldNodeIdentity = nodeIdentity
            val oldNextIdentity1 = nextIdentity1
            val oldNextIdentity2 = nextIdentity2
            val oldNextIdentity3 = nextIdentity3
            val oldOutputPathId = outputPathId
            val oldSourceMask = sourceMask
            val oldCosts = costs
            val oldStamps = stamps
            val oldGeneration = generation

            nodeIdentity = IntArray(oldNodeIdentity.size * 2)
            nextIdentity1 = IntArray(nodeIdentity.size)
            nextIdentity2 = IntArray(nodeIdentity.size)
            nextIdentity3 = IntArray(nodeIdentity.size)
            outputPathId = IntArray(nodeIdentity.size)
            sourceMask = IntArray(nodeIdentity.size)
            costs = IntArray(nodeIdentity.size)
            stamps = IntArray(nodeIdentity.size)
            generation = 1
            entryCount = 0
            oldStamps.indices.forEach { slot ->
                if (oldStamps[slot] == oldGeneration) {
                    putIfLower(
                        nodeIdentity = oldNodeIdentity[slot],
                        nextIdentity1 = oldNextIdentity1[slot],
                        nextIdentity2 = oldNextIdentity2[slot],
                        nextIdentity3 = oldNextIdentity3[slot],
                        outputPathId = oldOutputPathId[slot],
                        sourceMask = oldSourceMask[slot],
                        cost = oldCosts[slot],
                    )
                }
            }
        }

        private companion object {
            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(
                nodeIdentity: Int,
                nextIdentity1: Int,
                nextIdentity2: Int,
                nextIdentity3: Int,
                outputPathId: Int,
                sourceMask: Int,
            ): Int {
                var result = nodeIdentity
                result = 31 * result + nextIdentity1
                result = 31 * result + nextIdentity2
                result = 31 * result + nextIdentity3
                result = 31 * result + outputPathId
                result = 31 * result + sourceMask
                return result xor (result ushr 16)
            }
        }
    }

    /** Primitive open-addressed table retaining the exact K best suffixes per lattice context. */
    internal class KBestStateCostTable(
        private val k: Int,
        initialCapacity: Int = 256,
    ) {
        private var nodeIdentity = IntArray(tableSize(initialCapacity))
        private var nextIdentity1 = IntArray(nodeIdentity.size)
        private var nextIdentity2 = IntArray(nodeIdentity.size)
        private var nextIdentity3 = IntArray(nodeIdentity.size)
        private var pathIds = IntArray(nodeIdentity.size * k)
        private var costs = IntArray(nodeIdentity.size * k)
        private var counts = ByteArray(nodeIdentity.size)
        private var stamps = IntArray(nodeIdentity.size)
        private var generation = 1
        private var entryCount = 0

        fun clear() {
            entryCount = 0
            generation++
            if (generation == 0) {
                stamps.fill(0)
                generation = 1
            }
        }

        fun putIfAmongLowest(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            pathId: Int,
            cost: Int,
        ): Boolean {
            if ((entryCount + 1) * 10 >= stamps.size * 6) grow()
            val slot = findSlot(nodeIdentity, nextIdentity1, nextIdentity2, nextIdentity3)
            if (stamps[slot] != generation) {
                stamps[slot] = generation
                this.nodeIdentity[slot] = nodeIdentity
                this.nextIdentity1[slot] = nextIdentity1
                this.nextIdentity2[slot] = nextIdentity2
                this.nextIdentity3[slot] = nextIdentity3
                counts[slot] = 1
                pathIds[slot * k] = pathId
                costs[slot * k] = cost
                entryCount++
                return true
            }

            val base = slot * k
            val count = counts[slot].toInt()
            for (index in 0 until count) {
                if (pathIds[base + index] == pathId) {
                    if (cost >= costs[base + index]) return false
                    costs[base + index] = cost
                    return true
                }
            }
            if (count < k) {
                pathIds[base + count] = pathId
                costs[base + count] = cost
                counts[slot] = (count + 1).toByte()
                return true
            }
            var worstIndex = 0
            for (index in 1 until k) {
                if (costs[base + index] > costs[base + worstIndex]) worstIndex = index
            }
            if (cost >= costs[base + worstIndex]) return false
            pathIds[base + worstIndex] = pathId
            costs[base + worstIndex] = cost
            return true
        }

        fun contains(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
            pathId: Int,
            cost: Int,
        ): Boolean {
            val slot = findSlot(nodeIdentity, nextIdentity1, nextIdentity2, nextIdentity3)
            if (stamps[slot] != generation) return false
            val base = slot * k
            for (index in 0 until counts[slot].toInt()) {
                if (pathIds[base + index] == pathId && costs[base + index] == cost) return true
            }
            return false
        }

        private fun findSlot(
            nodeIdentity: Int,
            nextIdentity1: Int,
            nextIdentity2: Int,
            nextIdentity3: Int,
        ): Int {
            var slot = hash(
                nodeIdentity,
                nextIdentity1,
                nextIdentity2,
                nextIdentity3,
            ) and (stamps.size - 1)
            while (stamps[slot] == generation) {
                if (
                    this.nodeIdentity[slot] == nodeIdentity &&
                    this.nextIdentity1[slot] == nextIdentity1 &&
                    this.nextIdentity2[slot] == nextIdentity2 &&
                    this.nextIdentity3[slot] == nextIdentity3
                ) return slot
                slot = (slot + 1) and (stamps.size - 1)
            }
            return slot
        }

        private fun grow() {
            val oldNodeIdentity = nodeIdentity
            val oldNextIdentity1 = nextIdentity1
            val oldNextIdentity2 = nextIdentity2
            val oldNextIdentity3 = nextIdentity3
            val oldPathIds = pathIds
            val oldCosts = costs
            val oldCounts = counts
            val oldStamps = stamps
            val oldGeneration = generation

            nodeIdentity = IntArray(oldNodeIdentity.size * 2)
            nextIdentity1 = IntArray(nodeIdentity.size)
            nextIdentity2 = IntArray(nodeIdentity.size)
            nextIdentity3 = IntArray(nodeIdentity.size)
            pathIds = IntArray(nodeIdentity.size * k)
            costs = IntArray(nodeIdentity.size * k)
            counts = ByteArray(nodeIdentity.size)
            stamps = IntArray(nodeIdentity.size)
            generation = 1
            entryCount = 0
            oldStamps.indices.forEach { slot ->
                if (oldStamps[slot] == oldGeneration) {
                    val oldBase = slot * k
                    for (index in 0 until oldCounts[slot].toInt()) {
                        putIfAmongLowest(
                            nodeIdentity = oldNodeIdentity[slot],
                            nextIdentity1 = oldNextIdentity1[slot],
                            nextIdentity2 = oldNextIdentity2[slot],
                            nextIdentity3 = oldNextIdentity3[slot],
                            pathId = oldPathIds[oldBase + index],
                            cost = oldCosts[oldBase + index],
                        )
                    }
                }
            }
        }

        private companion object {
            fun tableSize(requested: Int): Int {
                var result = 1
                while (result < requested.coerceAtLeast(16)) result = result shl 1
                return result
            }

            fun hash(
                nodeIdentity: Int,
                nextIdentity1: Int,
                nextIdentity2: Int,
                nextIdentity3: Int,
            ): Int {
                var result = nodeIdentity
                result = 31 * result + nextIdentity1
                result = 31 * result + nextIdentity2
                result = 31 * result + nextIdentity3
                // ノードIDはグラフ走査順で相関が強く、そのままでは線形探索が偏る
                // （enumStateK 影測定で pool500 が8分超になった）。finalizer で散らす。
                result = result xor (result ushr 16)
                result *= -2048144789
                result = result xor (result ushr 13)
                result *= -1028477387
                return result xor (result ushr 16)
            }
        }
    }

    /** 複数ノードの候補の右 ID は末尾の実ノードの r（本家 #1435）。先頭ノードの r だと学習語・句の後ろの接続がずれる。 */
    private fun lastRealNodeFromPath(path: PathQueueElement): Node? {
        var lastReal: Node? = null
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") lastReal = node
            current = current.next
        }
        return lastReal
    }

    private fun lastRealNodeFromNode(start: Node): Node? {
        var lastReal: Node? = null
        var current: Node? = start
        while (current != null) {
            if (current.tango != "BOS" && current.tango != "EOS") lastReal = current
            current = current.next
        }
        return lastReal
    }

    companion object {
        /** 同じ構築の写しで前向き DP を再利用する（lean-1211）。false で毎回最初から計算する（比較用）。 */
        @JvmStatic
        @Volatile
        var sameBuildForwardDpReuseEnabled: Boolean = true

        /** 探索コスト・位置・長さが同じときだけ使う順序（本家 #1389。identityHashCode だと実行ごとに順が変わる）。 */
        private val tiedNodeOrder = compareBy<Node> { it.yomiUsed }
            .thenBy { it.tango }
            .thenBy { it.l }
            .thenBy { it.r }
            .thenBy { it.score }
            .thenBy { it.candidateSource }
            .thenBy { it.mozcNodeType }
            .thenBy { it.mozcAttributes }

        private val defaultNgramRuleScorer: NgramRuleScorer = NgramRuleScorer.createDefault()
        private val bosNodes: List<Node> = listOf(BOS)
        private const val MAX_BUNSETSU_SPLIT_PATTERNS = 8
        /** 後ろ向き A* の取り出し回数の上限（普段の文は数千回で終わる）。 */
        private const val MAX_BACKWARD_POPS = 30_000
        private const val MAX_BACKWARD_MS = 250L
        private const val SOFT_BACKWARD_MS = 80L

        /** 後ろ向き探索の状態表の上限（配列 8 本 × 100 万枠ほどで止まる）。 */
        internal const val MAX_STATE_ENTRIES = 150_000

        /** 上限で打ち切った回数（診断・テスト用）。 */
        @Volatile
        @JvmStatic
        var backwardPopCapHits: Int = 0

        /** 文節チップ: 元の区切り規則に戻す（NK_CHIP_V0=1）。 */
        @Volatile
        @JvmStatic
        var chipV0: Boolean = System.getenv("NK_CHIP_V0") == "1"
        private val CHIP_PUNCT = Regex("[、。，．！？!?…・「」『』（）()\\[\\]〜~ー―\\s,.:;：；]+")

        /** 算用数字の候補を漢数字の同じ候補より前に出すときの、許すスコア差の上限。 */
        private const val ARABIC_PREFERENCE_MAX_GAP = 6000
        private const val DIGIT_OUTPUT_PENALTY = 2000

        /** 数＋助数詞の数字は +2000 を免除（2026-12-06、ContextRules と同じ評価）。 */
        @Volatile
        @JvmStatic
        var digitCounterLicense: Boolean = true

        /**
         * 内部列挙の上限（根幹第3段階の計測用ノブ、既定64=現行）。
         * system ngram が効く文では n=50 でも n=200 でも内部列挙はこの値で頭打ちになる。
         * enum_cut の救済上限を測るためだけに上げる。既定は変えない。
         */
        @Volatile
        @JvmStatic
        var enumCap: Int = 64

        /**
         * enum_cut 側 pool 列挙/順位付けの影ノブ（2026-12-28、既定は現行と同一）。
         * pool200/enumcap256/beamcap40 で enum_cut 134件（うち高い誤り65件）は全件
         * 「goldCost > 深掘り最悪コスト＝真の順位200超・diffSpans>=2 の組合せ埋没」だった。
         * 列挙は状態キーに全文表記を含むため損失のない K-best で、打ち切りは
         * (a) 内部列挙上限 [enumCap]、(b) system ngram 一致が1件でも出たら n 件で止める
         * 早期打ち切り、(c) 一致候補をコスト差によらず全て前へ出す順位付け、の3点だけ。
         * - [enumNoEarlyStop]: (b) を切り、内部列挙上限まで常に列挙してから順位付けする。
         *   [enumCap] を上げても (b) があると一致済みの文では窓が広がらないため分離して測る。
         * - [enumRankMode]: 0=現行（一致を全て前）/ 1=コスト順のみ（一致を順位付けに使わない）/
         *   2=一致に [enumRankBonus] のコスト割引だけ与える（窓の外の一致が無条件に
         *   窓内の候補を押し出さない）。既定化は big/最小対の直し/壊し（壊し2倍）・
         *   高い誤り・全部かな・速度を測ってから。
         */
        @Volatile @JvmStatic var enumNoEarlyStop: Boolean = false
        @Volatile @JvmStatic var enumRankMode: Int = 0
        @Volatile @JvmStatic var enumRankBonus: Int = 3000

        /**
         * 状態K上限の影ノブ（2026-12-28、既定0=現行の厳密K-best）。
         * 現行の状態支配キーは全文表記（outputPathId）を含むため、同じ局所文脈
         * （ノード＋後続3ノード）でも接尾表記が違う状態は無制限にキューへ積まれ、
         * pool500 の列挙が非線形に重くなる（big1000: pool200 106秒→enum800相当253秒）。
         * [enumStateK] > 0 なら局所文脈ごとに接尾表記を安い順K件までしか保持しない
         * 近似列挙になり、深い列挙（pool500/div500）を安くできる可能性がある代わり、
         * 組合せで埋まる正解（enum_cut の全件が diffSpans>=2）を落とす危険がある。
         * [enumStateKey] 0=(ノード,後続1,2,3) / 1=(ノード,後続1) / 2=(ノードのみ)。
         * BOS（完成候補そのもの）は上限の対象外。既定化は oracle/高い/速度で測ってから。
         * 実測（2026-12-28 big1000 pool500）: key0/K8 と key1/K4 は特定文で追い出し・
         * 再投入の循環により列挙が爆発し8分超で未完。key2 は速い（K8で105秒）が
         * oracle 959→888 と組合せ候補を落として壊れる。現状は使わないこと。
         */
        @Volatile @JvmStatic var enumStateK: Int = 0
        @Volatile @JvmStatic var enumStateKey: Int = 0

        /**
         * ビーム層化・上限拡大の影ノブ（既定オフ＝現行の「終了位置ごとに f 順一括 beamWidth 本」）。
         * beam 落ち（pool200 で 42 件、うち高い誤り 26 件）の救済上限を測るためだけのもの。
         * 既定化する場合は big/最小対の最終 1 位で直し/壊し（壊し 2 倍）・高い誤り・速度を測ってから。
         *
         * - [beamCapOverride]: 0 でオフ。>0 なら上限を max(beamWidth, この値) に広げる（一律拡大）。
         *   深掘り（beam100）を縮めないよう max を取る。
         * - [beamStratifyMode]: 0 オフ / 1 層別最低保証の追加枠（上位 beamWidth 本はそのまま残し、
         *   層ごとに最低 [beamStratifyQuota] 本になるまで、最大 [beamStratifyMaxExtra] 本を f 順に追加）/
         *   2 同枠内予約（総数は上限のまま、上位 (上限-[beamStratifyReserve]) 本＋層の代表を予約枠で拾う）。
         *   層化は既定ビーム（beamWidth<=20）のときだけ効く（深掘り beam100 の分類を混ぜないため）。
         * - [beamStratifyKey]: 層の切り方。0=(長さ,右ID大分類,出典) / 1=(長さ) / 2=(長さ,右ID大分類) /
         *   3=(右ID大分類,出典) / 4=(長さ,出典)。終了位置が固定なので開始位置と長さは同じ軸。
         *   右 ID を使うのは、次ノードへの連接が prev.r で決まるため（未来の選択肢の多様性）。
         *   出典は candidateSource＋合成ノード（NodeProvenance.SYNTHETIC_MASK）かどうか。
         */
        @Volatile @JvmStatic var beamCapOverride: Int = 0
        @Volatile @JvmStatic var beamStratifyMode: Int = 0
        @Volatile @JvmStatic var beamStratifyQuota: Int = 1
        @Volatile @JvmStatic var beamStratifyMaxExtra: Int = 20
        @Volatile @JvmStatic var beamStratifyReserve: Int = 8
        @Volatile @JvmStatic var beamStratifyKey: Int = 0

        @JvmStatic
        fun beamKnobSignature(): Int {
            var result = beamCapOverride
            result = 31 * result + beamStratifyMode
            result = 31 * result + beamStratifyQuota
            result = 31 * result + beamStratifyMaxExtra
            result = 31 * result + beamStratifyReserve
            result = 31 * result + beamStratifyKey
            return result
        }

        @JvmStatic
        fun beamKnobActive(beamWidth: Int): Boolean =
            beamCapOverride > beamWidth || (beamStratifyMode != 0 && beamWidth <= 20)

        /** 右 ID の大分類（assets/id.def の品詞大分類の範囲）。 */
        private fun posBucket(rightId: Int): Int = when (rightId) {
            0 -> 0
            1 -> 1
            in 2..11 -> 2
            in 12..28 -> 3
            in 29..267 -> 4
            in 268..433 -> 5
            in 434..1840 -> 6
            in 1841..2195 -> 7
            in 2196..2590 -> 8
            in 2591..2592 -> 9
            in 2593..2595 -> 10
            in 2596..2642 -> 11
            in 2643..2658 -> 12
            in 2659..2671 -> 13
            else -> 14
        }

        private fun beamStratumKey(node: Node): Int {
            val len = node.len.toInt().coerceIn(0, 127)
            val pos = posBucket(node.r.toInt())
            val source = node.candidateSource.ordinal +
                if (node.provenance and NodeProvenance.SYNTHETIC_MASK != 0) 8 else 0
            return when (beamStratifyKey) {
                1 -> len
                2 -> len * 16 + pos
                3 -> pos * 16 + source
                4 -> len * 16 + source
                else -> (len * 16 + pos) * 16 + source
            }
        }

        /**
         * 終了位置 1 つ分のビーム選択。ノブがオフなら現行どおり cost 順の上位 [beamWidth] 本。
         * 返り値は cost 順（現行の sortBy { f } 後の並びと揃える）。診断（RootMeasureTest の
         * 生存判定）も同じ選択を使うため公開する。
         */
        @JvmStatic
        fun selectBeamNodes(
            nodes: List<Node>,
            beamWidth: Int,
            cost: (Node) -> Int = { it.f },
        ): List<Node> {
            val sorted = nodes.sortedBy(cost)
            val cap = maxOf(beamWidth, beamCapOverride)
            if (sorted.size <= cap && beamStratifyMode == 0) return sorted
            if (beamStratifyMode == 0 || beamWidth > 20) return sorted.take(cap)
            val quota = beamStratifyQuota.coerceAtLeast(1)
            return when (beamStratifyMode) {
                1 -> {
                    // 上位 cap 本は無条件に残し、層の最低保証に足りない分だけ追加する。
                    val kept = ArrayList<Node>(cap + beamStratifyMaxExtra.coerceAtLeast(0))
                    val counts = HashMap<Int, Int>()
                    for (node in sorted.take(cap)) {
                        kept += node
                        val key = beamStratumKey(node)
                        counts[key] = (counts[key] ?: 0) + 1
                    }
                    var extra = 0
                    val maxExtra = beamStratifyMaxExtra.coerceAtLeast(0)
                    for (node in sorted.drop(cap)) {
                        if (extra >= maxExtra) break
                        val key = beamStratumKey(node)
                        val count = counts[key] ?: 0
                        if (count < quota) {
                            kept += node
                            counts[key] = count + 1
                            extra++
                        }
                    }
                    kept.sortedBy(cost)
                }
                2 -> {
                    // 総数は cap のまま。核（上位）＋予約枠（未代表の層を優先）で埋める。
                    val reserve = beamStratifyReserve.coerceIn(0, (cap - 1).coerceAtLeast(0))
                    val kept = ArrayList<Node>(cap)
                    val keptSet = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Node, Boolean>())
                    val counts = HashMap<Int, Int>()
                    fun add(node: Node) {
                        kept += node
                        keptSet += node
                        val key = beamStratumKey(node)
                        counts[key] = (counts[key] ?: 0) + 1
                    }
                    for (node in sorted.take(cap - reserve)) add(node)
                    var level = 1
                    while (kept.size < cap && level <= quota + 1) {
                        for (node in sorted) {
                            if (kept.size >= cap) break
                            if (node in keptSet) continue
                            if ((counts[beamStratumKey(node)] ?: 0) < level) add(node)
                        }
                        level++
                    }
                    for (node in sorted) {
                        if (kept.size >= cap) break
                        if (node !in keptSet) add(node)
                    }
                    kept.sortedBy(cost)
                }
                else -> sorted.take(cap)
            }
        }

        /** コスト校正の小実験用（既定は現行と同一）。倍率は permille。 */
        @Volatile @JvmStatic var connScalePermille: Int = 1000
        @Volatile @JvmStatic var wordScalePermille: Int = 1000
        @Volatile @JvmStatic var unknownOffset: Int = 0
        @Volatile @JvmStatic var systemOffset: Int = 0

        /**
         * 品詞・口語形校正の本番接続口（既定オフ）: 出自ビット（NodeProvenance）ごとの
         * 語コストオフセット。空の間は挙動不変。教師つき校正（pos_calib.py）の
         * オフセットを入れる場合は、big/最小対の最終1位で直し/壊し（壊し2倍）・
         * 高い誤り・全部かな化を測ってから既定化する。複数ビットが立つノードは
         * 合流した出自のうち最小のオフセットだけを効かせる（二重計上を避ける）。
         */
        @Volatile @JvmStatic var provenanceOffsets: Map<Int, Int> = emptyMap()

        @JvmStatic
        fun provenanceOffset(node: Node): Int {
            val table = provenanceOffsets
            if (table.isEmpty() || node.provenance == 0) return 0
            var best: Int? = null
            var mask = node.provenance
            while (mask != 0) {
                val bit = mask and -mask
                table[bit]?.let { if (best == null || it < best!!) best = it }
                mask = mask xor bit
            }
            return best ?: 0
        }

        @JvmStatic
        fun calibratedWordCost(node: Node): Int {
            val prov = provenanceOffset(node)
            if (wordScalePermille == 1000 && unknownOffset == 0 && systemOffset == 0) {
                return node.adjustedScore + prov
            }
            val off = when (node.candidateSource) {
                CandidateSource.UNKNOWN -> unknownOffset
                CandidateSource.SYSTEM -> systemOffset
                else -> 0
            }
            return (node.adjustedScore.toLong() * wordScalePermille / 1000).toInt() + off + prov
        }

        @JvmStatic
        fun calibratedConnCost(raw: Int): Int =
            if (connScalePermille == 1000) raw else (raw.toLong() * connScalePermille / 1000).toInt()

        /** 診断用（既定 null、評価テストだけが使う）: 前向き DP の直前（刈る前）のラティスの写しと連接表を渡す。 */
        @Volatile
        @JvmStatic
        var latticeProbe: ((Map<Int, List<Node>>, Int, ConnectionMatrix.CostTable) -> Unit)? = null

        /** 診断用: 前向き DP と同じ辺コスト。 */
        @JvmStatic
        fun probeEdgeCost(prev: Node, node: Node, connectionMatrix: ConnectionMatrix.CostTable): Int =
            if (LearnedCost.table != null) LearnedCost.edgeCost(prev, node, connectionMatrix) else
            ParticleDropConnection.cost(prev, node, connectionMatrix, calibratedConnCost(connectionMatrix.cost(prev.r.toInt(), node.l.toInt()))) +
                PosPairPenalty.cost(prev, node) + ContextRules.cost(prev, node) + LatticeLmCost.correction(prev, node) + LatticeRules.cost(prev, node)

        @JvmStatic
        fun probeBos(): Node = bosNodes[0]
    }

    private var forwardDpTraceSink: MutableList<ForwardDpTrace>? = null

    fun configureMozcParityProviders(
        mozcSegmenterProvider: () -> MozcSegmenter?,
        mozcBoundaryModeProvider: () -> MozcBoundaryMode = { MozcBoundaryMode.STRICT },
    ) {
        this.mozcSegmenterProvider = mozcSegmenterProvider
        this.mozcBoundaryModeProvider = mozcBoundaryModeProvider
    }

    fun backwardAStar(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionIds: ShortArray,
        connectionMatrixSize: Int,
        n: Int,
        beamWidth: Int = 20,
        cancellationCheck: () -> Unit = {},
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): MutableList<Candidate> = backwardAStar(
        graph = graph,
        length = length,
        connectionMatrix = ConnectionMatrix.fromShortArray(connectionIds, connectionMatrixSize),
        n = n,
        beamWidth = beamWidth,
        cancellationCheck = cancellationCheck,
        candidateSegmentCollector = candidateSegmentCollector,
    )

    fun backwardAStar(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        n: Int,
        beamWidth: Int = 20,
        cancellationCheck: () -> Unit = {},
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): MutableList<Candidate> {
        cancellationCheck()
        val effectiveBeamWidth = beamWidth.coerceAtLeast(1)
        val incrementalMetadata = graph as? IncrementalGraphMetadata
        val reusableForwardDp = forwardDpCache?.takeIf { cached ->
            incrementalMetadata != null &&
                incrementalMetadata.forwardDpReusableThroughEndIndex == cached.inputLength &&
                incrementalMetadata.conversionSignature == cached.conversionSignature &&
                length == cached.inputLength + 1 &&
                cached.connectionMatrixIdentity == System.identityHashCode(connectionMatrix) &&
                cached.beamWidth == effectiveBeamWidth &&
                cached.beamKnobSignature == beamKnobSignature()
        }
        val forwardDpStartPosition = if (reusableForwardDp != null) {
            reusableForwardDp.nodesBeforePreviousEnd.forEach { (position, nodes) ->
                graph[position] = nodes
            }
            reusableForwardDp.inputLength
        } else {
            1
        }
        forwardDp(
            graph = graph,
            length = length,
            connectionMatrix = connectionMatrix,
            beamWidth = effectiveBeamWidth,
            startPosition = forwardDpStartPosition,
            cancellationCheck = cancellationCheck,
        )
        val updatedCache = incrementalMetadata?.let {
            ForwardDpCache(
                inputLength = length,
                conversionSignature = it.conversionSignature,
                connectionMatrixIdentity = System.identityHashCode(connectionMatrix),
                beamWidth = effectiveBeamWidth,
                beamKnobSignature = beamKnobSignature(),
                nodesBeforePreviousEnd = (0 until length).associateWithTo(LinkedHashMap()) { position ->
                    graph[position]?.toMutableList() ?: mutableListOf()
                },
            )
        }
        forwardDpCache = updatedCache

        val resultFinal = mutableListOf<Candidate>()
        val foundStrings = HashSet<String>()
        val ngramRuleScorer = ngramRuleScorerProvider()

        val searchScratch = acquireScratch()
        try {
        searchScratch.begin(
            graph = graph,
            preserveNodeIds = false,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            mozcSegmenter = null,
            boundaryMode = null,
        )
        val pQueue = searchScratch.queue

        graph[length + 1]?.get(0)?.let { eos ->
            pQueue.add(
                searchScratch.queueElement(
                    node = eos,
                    priorityCost = 0,
                    backwardCost = 0,
                    next = null,
                    outputPathId = 0,
                    sourceMask = 0,
                )
            )
        } ?: return resultFinal

        var cancellationPollCounter = 0
        val searchStartedAt = System.nanoTime()
        while (pQueue.isNotEmpty()) {
            if (cancellationPollCounter++ and 0x3f == 0) {
                cancellationCheck()
                // 2026-12-30 実機「dddさすがにききき…」で 1 打鍵ごとに数秒: 時間でも打ち切る（候補が出ていれば早めに）。
                val elapsedMs = (System.nanoTime() - searchStartedAt) / 1_000_000
                if (elapsedMs > MAX_BACKWARD_MS || (elapsedMs > SOFT_BACKWARD_MS && resultFinal.isNotEmpty())) {
                    backwardPopCapHits++
                    break
                }
            }
            // 2026-12-30 実機「abc愛上陸」で後ろ向き探索の状態表が際限なく育って OutOfMemoryError（英字・数字の後に固まる正体）。
            // 取り出し回数の上限で打ち切り、それまでに見つかった候補で返す。
            if (cancellationPollCounter > MAX_BACKWARD_POPS) { backwardPopCapHits++; break }
            val element = pQueue.poll() ?: break
            val currentNode = element.node
            if (!isCurrentBestBackwardState(element, searchScratch)) continue

            if (currentNode.tango == "BOS") {
                val stringFromNode = searchScratch.outputString(element.outputPathId)
                val yomiUsedFromNode = getYomiUsedFromPath(element)

                if (foundStrings.add(stringFromNode)) {
                    candidateSegmentCollector?.set(
                        stringFromNode,
                        getConversionSegmentsFromPath(element),
                    )
                    val candidate = Candidate(
                        string = stringFromNode,
                        type = resolveCandidateType(
                            string = stringFromNode,
                            sources = candidateSourcesFromMask(element.sourceMask),
                        ),
                        yomi = yomiUsedFromNode,
                        length = length.toUByte(),
                        score = element.priorityCost,
                        leftId = element.next?.node?.l,
                        rightId = lastRealNodeFromPath(element)?.r ?: element.next?.node?.r,
                    )
                    resultFinal.add(candidate)
                }

                if (resultFinal.size >= n) {
                    return resultFinal
                }
            } else {
                val prevNodes = getPrevNodes2(
                    graph = graph,
                    node = currentNode,
                    startPosition = currentNode.sPos,
                )
                for (prevNode in prevNodes) {
                    val localCost = getEdgeCost(
                        prev = prevNode,
                        node = currentNode,
                        connectionMatrix = connectionMatrix,
                    ) + calibratedWordCost(currentNode) + ngramRuleScorer.score(
                        prevNode = prevNode,
                        currentNode = currentNode,
                        nextNode1 = element.next?.node,
                        nextNode2 = element.next?.next?.node,
                        nextNode3 = element.next?.next?.next?.node,
                    )
                    enqueueBackwardExpansion(prevNode, localCost, element, searchScratch)
                }
            }
        }

        return resultFinal
        } finally {
            releaseScratch(searchScratch)
        }
    }

    private fun forwardDp(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        beamWidth: Int = 20,
        startPosition: Int = 1,
        cancellationCheck: () -> Unit = {},
    ) {
        for (i in startPosition..length + 1) {
            cancellationCheck()
            val nodes = graph[i] ?: continue

            for (node in nodes) {
                val nodeScore = calibratedWordCost(node)
                var score = Int.MAX_VALUE
                var bestPrev: Node? = null
                val prevNodes = getPrevNodes(graph, node, i)

                for (prev in prevNodes) {
                    // 根本原因（2026-12-30、英字・数字の後に固まる/OOM）: 前に繋がるノードが無いノードの f は Int.MAX_VALUE。
                    // それを足すと桁あふれで大きな負の値になり、たどり着けないノードが「一番安い」扱いになって、
                    // 後ろ向き探索がそこから際限なく広がっていた。たどり着けない前ノードは使わない。
                    if (prev.f == Int.MAX_VALUE) continue
                    val edgeCost = getEdgeCost(
                        prev = prev,
                        node = node,
                        connectionMatrix = connectionMatrix,
                    )
                    val tempCost = prev.f + nodeScore + edgeCost
                    if (tempCost < score) {
                        score = tempCost
                        bestPrev = prev
                    }
                }

                node.prev = bestPrev
                node.f = score
            }

            val traceSink = forwardDpTraceSink
            val beforePruning = traceSink?.let { nodes.toList() }
            if (i <= length && nodes.size > beamWidth) {
                if (!beamKnobActive(beamWidth)) {
                    nodes.sortBy { it.f }
                    nodes.subList(beamWidth, nodes.size).clear()
                } else {
                    val kept = selectBeamNodes(nodes, beamWidth)
                    nodes.clear()
                    nodes.addAll(kept)
                }
            }
            traceSink?.add(
                ForwardDpTrace(
                    position = i,
                    nodeCountBeforePruning = beforePruning?.size ?: nodes.size,
                    nodeCountAfterPruning = graph[i]?.size ?: nodes.size,
                    keptNodes = (graph[i] ?: nodes).map { it.tango },
                    droppedNodes = if (beforePruning != null && i <= length && beforePruning.size > beamWidth) {
                        if (!beamKnobActive(beamWidth)) {
                            beforePruning.sortedBy { it.f }.drop(beamWidth).map { it.tango }
                        } else {
                            val keptSet = java.util.Collections.newSetFromMap(
                                java.util.IdentityHashMap<Node, Boolean>(),
                            )
                            keptSet.addAll(nodes)
                            beforePruning.filter { it !in keptSet }.sortedBy { it.f }.map { it.tango }
                        }
                    } else {
                        emptyList()
                    },
                ),
            )
        }
    }

    private fun forwardDpWithLog(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        beamWidth: Int = 20,
    ) {
        for (i in 1..length + 1) {
            val nodes = graph[i] ?: continue

            for (node in nodes) {
                val nodeScore = calibratedWordCost(node)
                var score = Int.MAX_VALUE
                var bestPrev: Node? = null
                val prevNodes = getPrevNodes(graph, node, i)

                for (prev in prevNodes) {
                    // 根本原因（2026-12-30、英字・数字の後に固まる/OOM）: 前に繋がるノードが無いノードの f は Int.MAX_VALUE。
                    // それを足すと桁あふれで大きな負の値になり、たどり着けないノードが「一番安い」扱いになって、
                    // 後ろ向き探索がそこから際限なく広がっていた。たどり着けない前ノードは使わない。
                    if (prev.f == Int.MAX_VALUE) continue
                    val edgeCost = getEdgeCost(
                        prev = prev,
                        node = node,
                        connectionMatrix = connectionMatrix,
                    )
                    val tempCost = prev.f + nodeScore + edgeCost
                    if (tempCost < score) {
                        score = tempCost
                        bestPrev = prev
                    }
                }

                node.prev = bestPrev
                node.f = score
            }

            if (i <= length && nodes.size > beamWidth) {
                val originalNodeCount = nodes.size
                val prunedNodes = if (!beamKnobActive(beamWidth)) {
                    nodes.sortBy { it.f }
                    nodes.take(beamWidth).toMutableList()
                } else {
                    selectBeamNodes(nodes, beamWidth).toMutableList()
                }
                graph[i] = prunedNodes
                Timber.d("    - forwardDp 枝刈り @位置$i: $originalNodeCount -> ${prunedNodes.size} ノード")
            }
        }
    }

    private fun getPrevNodes(
        graph: MutableMap<Int, MutableList<Node>>,
        node: Node,
        startPosition: Int,
    ): List<Node> {
        val index =
            if (node.tango == "EOS") {
                startPosition - 1
            } else {
                startPosition - node.len
            }

        if ((startPosition - node.len) == 0) return bosNodes
        if (index < 0) return emptyList()
        return graph[index] ?: emptyList()
    }

    private fun getPrevNodes2(
        graph: MutableMap<Int, MutableList<Node>>,
        node: Node,
        startPosition: Int,
    ): List<Node> {
        val index =
            if (node.tango == "EOS") {
                startPosition - 1
            } else {
                startPosition
            }

        if (startPosition == 0) return bosNodes
        if (index < 0) return emptyList()
        return graph[index] ?: emptyList()
    }

    private fun cachedBackwardExpansions(
        graph: MutableMap<Int, MutableList<Node>>,
        element: PathQueueElement,
        connectionMatrix: ConnectionMatrix.CostTable,
        ngramRuleScorer: NgramRuleScorer,
        boundaryChecker: MozcBoundaryChecker?,
        scratch: BackwardSearchScratch,
    ): ExpansionList {
        val currentNode = element.node
        val currentNodeId = currentNode.searchId
        val suffixCount = scratch.requiredSuffixNodeCount
        val nextNode1Id = if (suffixCount >= 1) {
            element.next?.node?.searchId ?: -1
        } else {
            -1
        }
        val nextNode2Id = if (suffixCount >= 2) {
            element.next?.next?.node?.searchId ?: -1
        } else {
            -1
        }
        val nextNode3Id = if (suffixCount >= 3) {
            element.next?.next?.next?.node?.searchId ?: -1
        } else {
            -1
        }
        val previousNodes = getPrevNodes2(
            graph = graph,
            node = currentNode,
            startPosition = currentNode.sPos,
        )
        scratch.expansionCache.get(
            currentNode = currentNodeId,
            nextNode1 = nextNode1Id,
            nextNode2 = nextNode2Id,
            nextNode3 = nextNode3Id,
            adjustedScore = currentNode.adjustedScore,
            predecessorList = previousNodes,
        )?.let {
            scratch.expansionCacheHitCount++
            return it
        }
        scratch.expansionCacheMissCount++

        val cachedNodes = arrayOfNulls<Node>(previousNodes.size)
        val localCosts = IntArray(previousNodes.size)
        var count = 0
        previousNodes.forEach { previousNode ->
            if (boundaryChecker != null) {
                val isEdge = previousNode.mozcNodeType == MozcNodeType.BOS ||
                    currentNode.mozcNodeType == MozcNodeType.EOS
                if (
                    boundaryChecker.check(previousNode, currentNode, isEdge) ==
                    MozcBoundaryCheckResult.INVALID
                ) return@forEach
            }
            cachedNodes[count] = previousNode
            localCosts[count] = getEdgeCost(
                prev = previousNode,
                node = currentNode,
                connectionMatrix = connectionMatrix,
            ) + calibratedWordCost(currentNode) + ngramRuleScorer.score(
                prevNode = previousNode,
                currentNode = currentNode,
                nextNode1 = element.next?.node,
                nextNode2 = element.next?.next?.node,
                nextNode3 = element.next?.next?.next?.node,
            )
            count++
        }
        return ExpansionList(cachedNodes, localCosts, count).also { result ->
            scratch.expansionCache.put(
                currentNode = currentNodeId,
                nextNode1 = nextNode1Id,
                nextNode2 = nextNode2Id,
                nextNode3 = nextNode3Id,
                adjustedScore = currentNode.adjustedScore,
                predecessorList = previousNodes,
                value = result,
            )
        }
    }

    private fun enqueueBackwardExpansion(
        previousNode: Node,
        localCost: Int,
        element: PathQueueElement,
        scratch: BackwardSearchScratch,
    ) {
        // BOS からたどり着けないノード（f が Int.MAX_VALUE）は積まない（足すと桁あふれで最優先になる）。
        if (previousNode.f == Int.MAX_VALUE) return
        val outputPathId = if (previousNode.tango == "BOS") {
            element.outputPathId
        } else {
            scratch.prependOutput(previousNode.tango, element.outputPathId)
        }
        // 数字の候補の +2000（下の priorityCost）を、数＋助数詞（2層・2時）では打ち消す: 右から見て最初の数字のノードの
        // 直後が助数詞（名詞,接尾,助数詞 2011..2018）か、そのノード自身が数＋助数詞の合成（NumberCounterNodes・SupplementLexicon の
        // 算用数字の語、ARABIC_NUMERAL）なら backwardCost から 2000 引く（候補の点は数字なしと同じ扱い）。
        val digitLicense = if (
            digitCounterLicense && LearnedCost.table == null &&
            previousNode.tango != "BOS" &&
            (element.node.l.toInt() in 2011..2018 || (previousNode.mozcAttributes and MozcNodeAttributes.ARABIC_NUMERAL) != 0) &&
            !scratch.outputContainsDigit(element.outputPathId) &&
            scratch.outputContainsDigit(outputPathId)
        ) DIGIT_OUTPUT_PENALTY else 0
        val backwardCost = element.backwardCost + localCost - digitLicense
        val sourceMask = element.sourceMask or previousNode.candidateSource.toMask()
        // enumStateK 影ノブ（既定0で無効）: 局所文脈ごとの接尾表記をK件まで。
        val enumStateTable = scratch.enumStateCosts
        if (enumStateTable != null && previousNode.tango != "BOS") {
            val key = enumStateKeyIds(element)
            if (!enumStateTable.putIfAmongLowest(
                    nodeIdentity = previousNode.searchId,
                    nextIdentity1 = key.first,
                    nextIdentity2 = key.second,
                    nextIdentity3 = key.third,
                    pathId = outputPathId,
                    cost = backwardCost,
                )
            ) {
                scratch.recordStateRejection()
                return
            }
        }
        if (
            !scratch.bestBackwardCostByState.putIfLower(
                nodeIdentity = previousNode.searchId,
                nextIdentity1 = element.node.searchId,
                nextIdentity2 = element.next?.node?.searchId ?: -1,
                nextIdentity3 = element.next?.next?.node?.searchId ?: -1,
                outputPathId = outputPathId,
                sourceMask = sourceMask,
                cost = backwardCost,
            )
        ) {
            scratch.recordStateRejection()
            return
        }
        scratch.queue.add(
            scratch.queueElement(
                node = previousNode,
                priorityCost = backwardCost + previousNode.f +
                    if (LearnedCost.table == null && scratch.outputContainsDigit(outputPathId)) DIGIT_OUTPUT_PENALTY else 0,
                backwardCost = backwardCost,
                next = element,
                outputPathId = outputPathId,
                sourceMask = sourceMask,
            ),
        )
    }

    /** enumStateKey に応じた状態キーの後続ID（使わない軸は -2 で潰す）。 */
    private fun enumStateKeyIds(element: PathQueueElement): Triple<Int, Int, Int> = when (enumStateKey) {
        1 -> Triple(element.node.searchId, -2, -2)
        2 -> Triple(-2, -2, -2)
        else -> Triple(
            element.node.searchId,
            element.next?.node?.searchId ?: -1,
            element.next?.next?.node?.searchId ?: -1,
        )
    }

    private fun isCurrentBestBackwardState(
        element: PathQueueElement,
        scratch: BackwardSearchScratch,
    ): Boolean {
        val next = element.next ?: return true // The initial EOS element is not in the state table.
        // enumStateK で追い出された状態はキューに残っていても展開しない（既定0で無効）。
        val enumStateTable = scratch.enumStateCosts
        if (enumStateTable != null && element.node.tango != "BOS") {
            val key = enumStateKeyIds(next)
            if (!enumStateTable.contains(
                    nodeIdentity = element.node.searchId,
                    nextIdentity1 = key.first,
                    nextIdentity2 = key.second,
                    nextIdentity3 = key.third,
                    pathId = element.outputPathId,
                    cost = element.backwardCost,
                )
            ) return false
        }
        return scratch.bestBackwardCostByState.containsExactCost(
            nodeIdentity = element.node.searchId,
            nextIdentity1 = next.node.searchId,
            nextIdentity2 = next.next?.node?.searchId ?: -1,
            nextIdentity3 = next.next?.next?.node?.searchId ?: -1,
            outputPathId = element.outputPathId,
            sourceMask = element.sourceMask,
            cost = element.backwardCost,
        )
    }

    private fun getEdgeCost(
        prev: Node,
        node: Node,
        connectionMatrix: ConnectionMatrix.CostTable,
    ): Int {
        if (LearnedCost.table != null) return LearnedCost.edgeCost(prev, node, connectionMatrix)
        return ParticleDropConnection.cost(prev, node, connectionMatrix, calibratedConnCost(connectionMatrix.cost(prev.r.toInt(), node.l.toInt()))) +
            PosPairPenalty.cost(prev, node) +
            ContextRules.cost(prev, node) +
            LatticeLmCost.correction(prev, node) + // 案2（表が null なら 0）
            LatticeRules.cost(prev, node)
    }

    private fun getStringFromNode(node: Node): String {
        var tempNode = node
        val result = mutableListOf<String>()

        while (tempNode.tango != "EOS") {
            tempNode.next?.let {
                result.add(it.tango)
                tempNode = it
            }
        }

        return result.dropLast(1).joinToString("")
    }

    private fun candidateSourcesFromNode(node: Node): Sequence<CandidateSource> = sequence {
        var current = node.next
        while (current != null && current.tango != "EOS") {
            yield(current.candidateSource)
            current = current.next
        }
    }

    private fun CandidateSource.toMask(): Int = when (this) {
        CandidateSource.LEARNED_DICTIONARY -> 1
        CandidateSource.USER_DICTIONARY -> 2
        CandidateSource.SYSTEM, CandidateSource.UNKNOWN -> 0
    }

    private fun candidateSourcesFromMask(mask: Int): Sequence<CandidateSource> = sequence {
        if (mask and 1 != 0) yield(CandidateSource.LEARNED_DICTIONARY)
        if (mask and 2 != 0) yield(CandidateSource.USER_DICTIONARY)
    }

    private fun resolveCandidateType(
        string: String,
        sources: Sequence<CandidateSource>,
    ): Byte {
        var containsUserDictionary = false
        for (source in sources) {
            when (source) {
                CandidateSource.LEARNED_DICTIONARY ->
                    return CANDIDATE_TYPE_LEARNED_DICTIONARY

                CandidateSource.USER_DICTIONARY -> containsUserDictionary = true
                CandidateSource.SYSTEM, CandidateSource.UNKNOWN -> Unit
            }
        }
        if (containsUserDictionary) return CANDIDATE_TYPE_USER_DICTIONARY
        return when {
            string.isAllFullWidthNumericSymbol() -> 30.toByte()
            string.isAllHalfWidthNumericSymbol() -> 31.toByte()
            else -> 1.toByte()
        }
    }

    private fun getYomiUsedFromNode(node: Node): String {
        var tempNode = node
        val result = mutableListOf<String>()

        while (tempNode.tango != "EOS") {
            tempNode.next?.let {
                result.add(it.yomiUsed)
                tempNode = it
            }
        }

        return result.dropLast(1).joinToString("")
    }

    fun backwardAStarWithBunsetsu(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionIds: ShortArray,
        connectionMatrixSize: Int,
        n: Int,
        beamWidth: Int = 20,
        penaltyTrace: MutableList<PenaltyTrace>? = null,
        forwardDpTrace: MutableList<ForwardDpTrace>? = null,
        boundaryTrace: MutableList<BoundaryTrace>? = null,
        candidateTrace: MutableList<CandidateTrace>? = null,
        cancellationCheck: () -> Unit = {},
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): BunsetsuCandidateResult = backwardAStarWithBunsetsu(
        graph = graph,
        length = length,
        connectionMatrix = ConnectionMatrix.fromShortArray(connectionIds, connectionMatrixSize),
        n = n,
        beamWidth = beamWidth,
        penaltyTrace = penaltyTrace,
        forwardDpTrace = forwardDpTrace,
        boundaryTrace = boundaryTrace,
        candidateTrace = candidateTrace,
        cancellationCheck = cancellationCheck,
        candidateSegmentCollector = candidateSegmentCollector,
    )

    fun backwardAStarWithBunsetsu(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        n: Int,
        beamWidth: Int = 20,
        penaltyTrace: MutableList<PenaltyTrace>? = null,
        forwardDpTrace: MutableList<ForwardDpTrace>? = null,
        boundaryTrace: MutableList<BoundaryTrace>? = null,
        candidateTrace: MutableList<CandidateTrace>? = null,
        cancellationCheck: () -> Unit = {},
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): BunsetsuCandidateResult {
        cancellationCheck()
        val incrementalMetadata = graph as? IncrementalGraphMetadata
        val mozcSegmenter = mozcSegmenterProvider()
        if (mozcSegmenter != null) {
            applyMozcPrefixSuffixPenalty(
                graph = graph,
                length = length,
                segmenter = mozcSegmenter,
                trace = penaltyTrace,
            )
        }

        val effectiveBeamWidth = beamWidth.coerceAtLeast(1)
        val reusableForwardDp = forwardDpCache?.takeIf { cached ->
            forwardDpTrace == null &&
                incrementalMetadata != null &&
                incrementalMetadata.conversionSignature == cached.conversionSignature &&
                (
                    (
                        incrementalMetadata.forwardDpReusableThroughEndIndex == cached.inputLength &&
                            length == cached.inputLength + 1
                    ) || (
                        // 同じ構築の写し（同じ入力の 2 回目以降の問い合わせ、lean-1211）: 最後の位置だけ計算し直す
                        sameBuildForwardDpReuseEnabled &&
                            cached.buildToken != null &&
                            cached.buildToken === incrementalMetadata.buildToken &&
                            incrementalMetadata.forwardDpReusableThroughEndIndex == length &&
                            length == cached.inputLength
                    )
                ) &&
                cached.connectionMatrixIdentity == System.identityHashCode(connectionMatrix) &&
                cached.beamWidth == effectiveBeamWidth &&
                cached.beamKnobSignature == beamKnobSignature()
        }
        val forwardDpStartPosition = if (reusableForwardDp != null) {
            reusableForwardDp.nodesBeforePreviousEnd.forEach { (position, nodes) ->
                if (position < length) graph[position] = nodes
            }
            if (length == reusableForwardDp.inputLength) length else reusableForwardDp.inputLength
        } else {
            1
        }

        latticeProbe?.let { probe ->
            if (forwardDpStartPosition == 1) probe(graph.mapValues { it.value.toList() }, length, connectionMatrix)
        }
        forwardDpTraceSink = forwardDpTrace
        try {
            forwardDp(
                graph = graph,
                length = length,
                connectionMatrix = connectionMatrix,
                beamWidth = effectiveBeamWidth,
                startPosition = forwardDpStartPosition,
                cancellationCheck = cancellationCheck,
            )
        } finally {
            forwardDpTraceSink = null
        }

        val updatedCache = if (incrementalMetadata != null) {
            ForwardDpCache(
                inputLength = length,
                conversionSignature = incrementalMetadata.conversionSignature,
                connectionMatrixIdentity = System.identityHashCode(connectionMatrix),
                beamWidth = effectiveBeamWidth,
                beamKnobSignature = beamKnobSignature(),
                nodesBeforePreviousEnd = (0 until length).associateWithTo(LinkedHashMap()) { position ->
                    graph[position]?.toMutableList() ?: mutableListOf()
                },
                buildToken = incrementalMetadata.buildToken,
            )
        } else {
            null
        }
        forwardDpCache = updatedCache
        val boundaryMode = mozcBoundaryModeProvider()
        val boundaryChecker = mozcSegmenter?.let {
            MozcBoundaryChecker(
                segmenter = it,
                mode = boundaryMode,
            )
        }

        val resultFinal = mutableListOf<Candidate>()
        val splitPatterns = mutableListOf<List<Int>>()
        val splitPatternByCandidateString = linkedMapOf<String, List<Int>>()
        val foundStrings = HashSet<String>()
        // ツギハギ抑制（TsugihagiKanaRepair、既定は修復候補を 1 位）: 最初に見つかった経路（1 位）の語の並び
        var kanaRepairBestString: String? = null
        var kanaRepairBestPath: List<Node>? = null
        fun withKanaRepair(ranked: List<Candidate>): List<Candidate> {
            if (kanaRepairBestPath == null) return ranked
            val out = TsugihagiKanaRepair.apply(ranked, kanaRepairBestString, kanaRepairBestPath, candidateSegmentCollector)
            if (out !== ranked) {
                val top = ranked[0].string
                splitPatternByCandidateString[top]?.let { pattern ->
                    for (c in out) if (c.string !in splitPatternByCandidateString) splitPatternByCandidateString[c.string] = pattern
                }
            }
            return out
        }
        val ngramRuleScorer = ngramRuleScorerProvider()
        val systemNgramDictionary = systemNgramDictionaryProvider()
        val systemNgramMatchedCandidates = SmallSystemNgramMatchSet()
        // 数＋助数詞を算用数字にしたノード（NumberCounterNodes）を通る候補（漢数字の同じ候補より前に出す）
        var arabicNumeralCandidates: HashSet<String>? = null
        val systemNgramMayAffectCandidates =
            systemNgramDictionary.ruleCount != 0 &&
                latticeMayContainSystemNgram(
                    graph = graph,
                    length = length,
                    dictionary = systemNgramDictionary,
                )
        val systemNgramSafetyCandidateCount = if (systemNgramDictionary.ruleCount == 0) {
            n
        } else {
            maxOf(n * 4, 32).coerceAtMost(enumCap)
        }
        val internalCandidateCount = if (!systemNgramMayAffectCandidates) {
            n
        } else {
            systemNgramSafetyCandidateCount
        }

        val searchScratch = acquireScratch()
        try {
        searchScratch.begin(
            graph = graph,
            preserveNodeIds = false,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            mozcSegmenter = mozcSegmenter,
            boundaryMode = boundaryMode,
        )
        val pQueue = searchScratch.queue

        graph[length + 1]?.get(0)?.let {
            pQueue.add(
                searchScratch.queueElement(
                    node = it,
                    priorityCost = 0,
                    backwardCost = 0,
                    next = null,
                    outputPathId = 0,
                    sourceMask = 0,
                ),
            )
        }
            ?: return BunsetsuCandidateResult(emptyList(), emptyList()).also {
            }

        var cancellationPollCounter = 0
        val searchStartedAt = System.nanoTime()
        while (pQueue.isNotEmpty()) {
            if (cancellationPollCounter++ and 0x3f == 0) {
                cancellationCheck()
                // 2026-12-30 実機「dddさすがにききき…」で 1 打鍵ごとに数秒: 時間でも打ち切る（候補が出ていれば早めに）。
                val elapsedMs = (System.nanoTime() - searchStartedAt) / 1_000_000
                if (elapsedMs > MAX_BACKWARD_MS || (elapsedMs > SOFT_BACKWARD_MS && resultFinal.isNotEmpty())) {
                    backwardPopCapHits++
                    break
                }
            }
            // 2026-12-30 実機「abc愛上陸」で後ろ向き探索の状態表が際限なく育って OutOfMemoryError（英字・数字の後に固まる正体）。
            // 取り出し回数の上限で打ち切り、それまでに見つかった候補で返す。
            if (cancellationPollCounter > MAX_BACKWARD_POPS) { backwardPopCapHits++; break }
            val element = pQueue.poll() ?: break
            val currentNode = element.node
            if (!isCurrentBestBackwardState(element, searchScratch)) continue

            if (currentNode.tango == "BOS") {
                val stringFromNode = searchScratch.outputString(element.outputPathId)
                val yomiUsedFromNode = getYomiUsedFromPath(element)
                val totalCost = element.priorityCost
                candidateTrace?.add(
                    CandidateTrace(
                        candidate = stringFromNode,
                        yomi = yomiUsedFromNode,
                        totalCost = totalCost,
                        path = getPathStringsFromPath(element),
                    ),
                )

                if (foundStrings.add(stringFromNode)) {
                    if (resultFinal.isEmpty() && TsugihagiKanaRepair.position > 0) {
                        kanaRepairBestString = stringFromNode
                        kanaRepairBestPath = getNodesFromPath(element)
                    }
                    candidateSegmentCollector?.set(
                        stringFromNode,
                        getConversionSegmentsFromPath(element),
                    )
                    if (pathMatchesSystemNgram(element, systemNgramDictionary)) {
                        systemNgramMatchedCandidates.add(stringFromNode)
                    }
                    if (pathHasArabicNumeral(element)) {
                        (arabicNumeralCandidates ?: HashSet<String>().also { arabicNumeralCandidates = it }).add(stringFromNode)
                    }
                    val bunsetsuPositions = getBunsetsuPositionsFromPath(element)
                    if (
                        splitPatterns.none { it == bunsetsuPositions } &&
                        splitPatterns.size < MAX_BUNSETSU_SPLIT_PATTERNS
                    ) {
                        splitPatterns.add(bunsetsuPositions)
                    }
                    splitPatternByCandidateString[stringFromNode] = bunsetsuPositions

                    val candidate = Candidate(
                        string = stringFromNode,
                        type = resolveCandidateType(
                            string = stringFromNode,
                            sources = candidateSourcesFromMask(element.sourceMask),
                        ),
                        length = length.toUByte(),
                        yomi = yomiUsedFromNode,
                        score = totalCost,
                        leftId = element.next?.node?.l,
                        rightId = lastRealNodeFromPath(element)?.r ?: element.next?.node?.r,
                    )
                    resultFinal.add(candidate)
                }

                val enoughCandidates = resultFinal.size >= n
                val systemRuleAlreadyMatched = systemNgramMatchedCandidates.isNotEmpty()
                if (
                    systemNgramDictionary.ruleCount != 0 && !systemNgramMayAffectCandidates
                ) {
                    if (enoughCandidates) {
                        val preservedSplitPatterns = collectBunsetsuSplitPatterns(
                            graph = graph,
                            length = length,
                            initialPatterns = splitPatterns,
                            connectionMatrix = connectionMatrix,
                            ngramRuleScorer = ngramRuleScorer,
                            boundaryChecker = boundaryChecker,
                            mozcSegmenter = mozcSegmenter,
                            boundaryMode = boundaryMode,
                            scratch = searchScratch,
                            cancellationCheck = cancellationCheck,
                        )
                        val ranked = rankSystemNgramCandidates(
                            resultFinal,
                            systemNgramMatchedCandidates,
                            n,
                            arabicNumeralCandidates,
                        )
                        return BunsetsuCandidateResult(
                            candidates = withKanaRepair(ranked),
                            splitPatterns = preservedSplitPatterns,
                            splitPatternByCandidateString = splitPatternByCandidateString,
                            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
                        )
                    }
                } else if (
                    resultFinal.size >= internalCandidateCount ||
                        (enoughCandidates && systemRuleAlreadyMatched && !enumNoEarlyStop)
                ) {
                    val ranked = rankSystemNgramCandidates(resultFinal, systemNgramMatchedCandidates, n, arabicNumeralCandidates)
                    return BunsetsuCandidateResult(
                        candidates = withKanaRepair(ranked),
                        splitPatterns = splitPatterns,
                        splitPatternByCandidateString = splitPatternByCandidateString,
                        systemNgramMatchedCandidates = systemNgramMatchedCandidates,
                    )
                }
            } else {
                val prevNodes = getPrevNodes2(
                    graph = graph,
                    node = currentNode,
                    startPosition = currentNode.sPos,
                )
                for (prevNode in prevNodes) {
                    if (boundaryChecker != null) {
                        val isEdge = prevNode.mozcNodeType == MozcNodeType.BOS ||
                            currentNode.mozcNodeType == MozcNodeType.EOS
                        val result = boundaryChecker.check(prevNode, currentNode, isEdge)
                        boundaryTrace?.add(
                            BoundaryTrace(
                                leftTango = prevNode.tango,
                                rightTango = currentNode.tango,
                                leftRid = prevNode.r.toInt(),
                                rightLid = currentNode.l.toInt(),
                                isEdge = isEdge,
                                isSingleSegment = boundaryMode == MozcBoundaryMode.ONLY_EDGE,
                                result = result.name,
                            ),
                        )
                        if (result == MozcBoundaryCheckResult.INVALID) continue
                    }
                    val localCost = getEdgeCost(
                        prev = prevNode,
                        node = currentNode,
                        connectionMatrix = connectionMatrix,
                    ) + calibratedWordCost(currentNode) + ngramRuleScorer.score(
                        prevNode = prevNode,
                        currentNode = currentNode,
                        nextNode1 = element.next?.node,
                        nextNode2 = element.next?.next?.node,
                        nextNode3 = element.next?.next?.next?.node,
                    )
                    enqueueBackwardExpansion(prevNode, localCost, element, searchScratch)
                }
            }
        }

        val ranked = rankSystemNgramCandidates(resultFinal, systemNgramMatchedCandidates, n, arabicNumeralCandidates)
        return BunsetsuCandidateResult(
            candidates = withKanaRepair(ranked),
            splitPatterns = splitPatterns,
            splitPatternByCandidateString = splitPatternByCandidateString,
            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
        )
        } finally {
            releaseScratch(searchScratch)
        }
    }

    fun backwardAStarWithBunsetsuWithLog(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionIds: ShortArray,
        connectionMatrixSize: Int,
        n: Int,
        beamWidth: Int = 20,
    ): Pair<List<Candidate>, List<Int>> = backwardAStarWithBunsetsuWithLog(
        graph = graph,
        length = length,
        connectionMatrix = ConnectionMatrix.fromShortArray(connectionIds, connectionMatrixSize),
        n = n,
        beamWidth = beamWidth,
    )

    fun backwardAStarWithBunsetsuWithLog(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        connectionMatrix: ConnectionMatrix.CostTable,
        n: Int,
        beamWidth: Int = 20,
    ): Pair<List<Candidate>, List<Int>> {
        val totalStartTime = System.currentTimeMillis()
        Timber.d("▼ backwardAStarWithBunsetsu 開始 (入力長: $length)")

        val forwardDpStartTime = System.currentTimeMillis()

        forwardDpWithLog(
            graph = graph,
            length = length,
            connectionMatrix = connectionMatrix,
            beamWidth = beamWidth.coerceAtLeast(1),
        )

        val forwardDpTime = System.currentTimeMillis() - forwardDpStartTime
        Timber.d("  ├─ forwardDp 処理時間: ${forwardDpTime}ms")

        val backwardAStarStartTime = System.currentTimeMillis()

        val resultFinal = mutableListOf<Candidate>()
        var bestBunsetsuPositions: List<Int> = emptyList()
        val foundStrings = HashSet<String>()
        val ngramRuleScorer = ngramRuleScorerProvider()

        val pQueue: PriorityQueue<Pair<Node, Int>> =
            PriorityQueue(
                compareBy<Pair<Node, Int>> { it.second }
                    .thenBy { it.first.sPos }
                    .thenBy { it.first.len }
                    .thenBy(tiedNodeOrder) { it.first },
            )

        graph[length + 1]?.get(0)?.let { pQueue.add(Pair(it, 0)) }
            ?: return Pair(emptyList(), emptyList())

        var loopCount = 0
        var maxQueueSize = 0

        while (pQueue.isNotEmpty()) {
            loopCount++
            maxQueueSize = maxOf(maxQueueSize, pQueue.size)

            val node = pQueue.poll() ?: break

            if (node.first.tango == "BOS") {
                val stringFromNode = getStringFromNode(node.first)
                val yomiUsedFromNode = getYomiUsedFromNode(node.first)
                val bunsetsuPositions = getBunsetsuPositions(node.first)

                if (foundStrings.add(stringFromNode)) {
                    if (resultFinal.isEmpty()) {
                        bestBunsetsuPositions = bunsetsuPositions
                    }

                    val candidate = Candidate(
                        string = stringFromNode,
                        type = resolveCandidateType(
                            string = stringFromNode,
                            sources = candidateSourcesFromNode(node.first),
                        ),
                        yomi = yomiUsedFromNode,
                        length = length.toUByte(),
                        score = if (stringFromNode.any { it.isDigit() }) {
                            node.second + 2000
                        } else {
                            node.second
                        },
                        leftId = node.first.next?.l,
                        rightId = lastRealNodeFromNode(node.first)?.r ?: node.first.next?.r,
                    )
                    resultFinal.add(candidate)
                }

                if (resultFinal.size >= n) {
                    val backwardAStarTime = System.currentTimeMillis() - backwardAStarStartTime
                    val totalTime = System.currentTimeMillis() - totalStartTime
                    Timber.d("  ├─ 後方A*探索 処理時間: ${backwardAStarTime}ms (早期リターン)")
                    Timber.d("  │  ├─ ループ回数: $loopCount 回")
                    Timber.d("  │  └─ pQueue最大サイズ: $maxQueueSize")
                    Timber.d("▼ backwardAStarWithBunsetsu 完了 (全体: ${totalTime}ms)")
                    return Pair(resultFinal, bestBunsetsuPositions)
                }
            } else {
                val prevNodes = getPrevNodes2(
                    graph = graph,
                    node = node.first,
                    startPosition = node.first.sPos,
                )

                for (prevNode in prevNodes) {
                    // 桁あふれ監査（2026-12-30）: 到達不能ノード（f=Int.MAX_VALUE）を
                    // g+f に入れると負にあふれて最優先になる。本経路と同じく使わない。
                    if (prevNode.f == Int.MAX_VALUE) continue
                    val edgeScore = getEdgeCost(
                        prev = prevNode,
                        node = node.first,
                        connectionMatrix = connectionMatrix,
                    )

                    val ngramAdjustment = ngramRuleScorer.score(
                        prevNode = prevNode,
                        currentNode = node.first,
                        nextNode1 = node.first.next,
                        nextNode2 = node.first.next?.next,
                        nextNode3 = node.first.next?.next?.next,
                    )

                    prevNode.g = node.first.g + edgeScore + node.first.adjustedScore + ngramAdjustment
                    prevNode.next = node.first

                    val result2 = Pair(prevNode, prevNode.g + prevNode.f)
                    pQueue.add(result2)
                }
            }
        }

        val backwardAStarTime = System.currentTimeMillis() - backwardAStarStartTime
        val totalTime = System.currentTimeMillis() - totalStartTime
        Timber.d("  ├─ 後方A*探索 処理時間: ${backwardAStarTime}ms")
        Timber.d("  │  ├─ ループ回数: $loopCount 回")
        Timber.d("  │  └─ pQueue最大サイズ: $maxQueueSize")
        Timber.d("▼ backwardAStarWithBunsetsu 完了 (全体: ${totalTime}ms)")

        return Pair(resultFinal.sortedBy { it.score }, bestBunsetsuPositions)
    }

    private fun applyMozcPrefixSuffixPenalty(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        segmenter: MozcSegmenter,
        trace: MutableList<PenaltyTrace>?,
    ) {
        graph.values.forEach { nodes ->
            applyMozcPrefixSuffixPenaltyToNodes(nodes, length, segmenter, trace)
        }
    }

    private fun applyMozcPrefixSuffixPenaltyToNodes(
        nodes: List<Node>,
        length: Int,
        segmenter: MozcSegmenter,
        trace: MutableList<PenaltyTrace>?,
    ) {
        nodes.forEach nodeLoop@{ node ->
            if (node.mozcNodeType != MozcNodeType.NOR) {
                node.adjustedScore = node.score
                return@nodeLoop
            }

            val prefixPenalty = when {
                node.sPos != 0 -> 0
                ExactInputPenaltyPolicy.shouldZeroPrefixPenalty(node, length) -> 0
                else -> segmenter.getPrefixPenalty(node.l.toInt())
            }
            val suffixPenalty = if (node.sPos + node.len.toInt() == length) {
                segmenter.getSuffixPenalty(node.r.toInt())
            } else {
                0
            }

            node.adjustedScore = node.score + prefixPenalty + suffixPenalty
            if (prefixPenalty != 0 || suffixPenalty != 0) {
                trace?.add(
                    PenaltyTrace(
                        tango = node.tango,
                        yomiUsed = node.yomiUsed,
                        startPos = node.sPos,
                        endPos = node.sPos + node.len.toInt(),
                        leftId = node.l.toInt(),
                        rightId = node.r.toInt(),
                        baseCost = node.score,
                        prefixPenalty = prefixPenalty,
                        suffixPenalty = suffixPenalty,
                        adjustedCost = node.adjustedScore,
                    ),
                )
            }
        }
    }

    private fun rankSystemNgramCandidates(
        candidates: List<Candidate>,
        matched: MutableSet<String>,
        requested: Int,
        arabicNumeral: Set<String>? = null,
    ): List<Candidate> {
        val pool = preferArabicNumerals(candidates, matched, arabicNumeral)
        // enumRankMode は影ノブ（既定0=現行）。1/2 は enum_cut 側の順位付け実験用。
        val ranked = when (enumRankMode) {
            1 -> pool.sortedBy { it.score }
            2 -> pool.sortedBy { it.score - if (it.string in matched) enumRankBonus else 0 }
            else -> pool.sortedWith(
                compareByDescending<Candidate> { it.string in matched }.thenBy { it.score },
            )
        }
        return ranked.take(requested)
    }

    /**
     * 数は基本算用数字（2026-11-14）: 算用数字のノードを通る候補 A と、その数字を漢数字にしただけの候補 K（二代目・五日前）が
     * 両方あるとき、A を K の直前に置く（スコアを K − 1 に、K が n-gram に合っていれば A も合ったことにする）。
     * A は慣用語（一度・一番 等）からは作られない（NumberCounterNodes）ので、K が慣用語なら A は無い。
     */
    private fun preferArabicNumerals(
        candidates: List<Candidate>,
        matched: MutableSet<String>,
        arabicNumeral: Set<String>?,
    ): List<Candidate> {
        if (arabicNumeral.isNullOrEmpty()) return candidates
        val byString = HashMap<String, Candidate>(candidates.size * 2)
        for (c in candidates) byString.putIfAbsent(c.string, c)
        var out: MutableList<Candidate>? = null
        candidates.forEachIndexed { index, c ->
            if (c.string !in arabicNumeral) return@forEachIndexed
            val kanji = byString[NumberCounterNodes.kanjiForm(c.string)] ?: return@forEachIndexed
            if (kanji.string == c.string || c.score - kanji.score > ARABIC_PREFERENCE_MAX_GAP) return@forEachIndexed
            if (kanji.string in matched) matched.add(c.string)
            if (c.score >= kanji.score) {
                val list = out ?: candidates.toMutableList().also { out = it }
                list[index] = c.copy(score = kanji.score - 1)
            }
        }
        return out ?: candidates
    }

    /** 経路に算用数字のノード（[MozcNodeAttributes.ARABIC_NUMERAL]）があるか。 */
    private fun pathHasArabicNumeral(path: PathQueueElement): Boolean {
        var e = path.next
        while (e != null) {
            if ((e.node.mozcAttributes and MozcNodeAttributes.ARABIC_NUMERAL) != 0) return true
            e = e.next
        }
        return false
    }

    private fun pathMatchesSystemNgram(
        path: PathQueueElement,
        dictionary: SystemNgramDictionary,
    ): Boolean {
        if (dictionary.ruleCount == 0) return false
        var start = path.next
        while (start != null && start.node.tango != "EOS") {
            if (dictionary.matchesSingleNode(start.node)) return true
            val second = start.next
            if (second == null || second.node.tango == "EOS") return false
            if (
                dictionary.matches(
                    node0 = start.node,
                    node1 = second.node,
                    node2 = second.next?.node,
                    node3 = second.next?.next?.node,
                    node4 = second.next?.next?.next?.node,
                )
            ) return true
            start = start.next
        }
        return false
    }

    /**
     * Proves that no packed system n-gram can occur in the pruned lattice before requesting the
     * old 32–64 candidate safety window.  Every candidate path consists of nodes whose reading
     * ranges are adjacent, so every matching rule must have a first node or first pair represented
     * by this lattice.  The packed dictionary's prefix index may return a conservative false
     * positive but never a false negative; unknown dictionary implementations keep the old search
     * path.
     */
    private fun latticeMayContainSystemNgram(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        dictionary: SystemNgramDictionary,
    ): Boolean {
        for (leftEnd in 1 until length) {
            val leftNodes = graph[leftEnd] ?: continue
            for (leftNode in leftNodes) {
                if (leftNode.sPos + leftNode.len.toInt() != leftEnd) continue
                if (dictionary.mayMatchFirstNode(leftNode)) return true
                for (rightEnd in leftEnd + 1..length) {
                    val rightNodes = graph[rightEnd] ?: continue
                    for (rightNode in rightNodes) {
                        if (
                            rightNode.sPos == leftEnd &&
                            dictionary.mayMatchFirstPair(leftNode, rightNode)
                        ) return true
                    }
                }
            }
        }
        return false
    }

    /**
     * Finds the four lowest-cost distinct bunsetsu boundary patterns without enumerating output
     * strings.  Paths with identical node context and boundary suffix have identical remaining
     * costs, so homophones can share one state while candidate search remains fully unchanged.
     */
    private fun collectBunsetsuSplitPatterns(
        graph: MutableMap<Int, MutableList<Node>>,
        length: Int,
        initialPatterns: List<List<Int>>,
        connectionMatrix: ConnectionMatrix.CostTable,
        ngramRuleScorer: NgramRuleScorer,
        boundaryChecker: MozcBoundaryChecker?,
        mozcSegmenter: MozcSegmenter?,
        boundaryMode: MozcBoundaryMode,
        scratch: BackwardSearchScratch,
        cancellationCheck: () -> Unit,
    ): List<List<Int>> {
        scratch.begin(
            graph = graph,
            preserveNodeIds = true,
            connectionMatrix = connectionMatrix,
            ngramRuleScorer = ngramRuleScorer,
            mozcSegmenter = mozcSegmenter,
            boundaryMode = boundaryMode,
        )
        scratch.prepareSplitNodeIds(graph, ngramRuleScorer)
        val queue = scratch.queue
        val eos = graph[length + 1]?.firstOrNull() ?: return emptyList()
        queue.add(
            scratch.queueElement(
                node = eos,
                priorityCost = 0,
                backwardCost = 0,
                next = null,
                outputPathId = 0,
                sourceMask = 0,
            ),
        )
        val result = ArrayList<List<Int>>(MAX_BUNSETSU_SPLIT_PATTERNS).apply {
            addAll(initialPatterns.take(MAX_BUNSETSU_SPLIT_PATTERNS))
        }
        if (result.size == MAX_BUNSETSU_SPLIT_PATTERNS) return result
        if (result.size >= 2) {
            val first = result[0]
            val second = result[1]
            if (!first.containsAll(second) && !second.containsAll(first)) {
                val combined = (first + second).distinct().sorted()
                if (result.none { it == combined }) result.add(combined)
            }
        }
        val examinedPatterns = ArrayList<List<Int>>(MAX_BUNSETSU_SPLIT_PATTERNS)
        var cancellationPollCounter = 0
        while (
            queue.isNotEmpty() &&
            result.size < MAX_BUNSETSU_SPLIT_PATTERNS &&
            examinedPatterns.size < MAX_BUNSETSU_SPLIT_PATTERNS &&
            !(result.size >= 3 && result.any { it.isEmpty() })
        ) {
            if (cancellationPollCounter++ and 0x3f == 0) cancellationCheck()
            val element = queue.poll() ?: break
            val currentNode = element.node
            if (currentNode.tango != "EOS") {
                val suffixCount = scratch.requiredSuffixNodeCount
                if (
                    !scratch.bestSplitCostsByState.contains(
                        nodeIdentity = currentNode.searchSplitId,
                        nextIdentity1 = if (suffixCount >= 1) {
                            element.next?.node?.searchId ?: -1
                        } else {
                            -1
                        },
                        nextIdentity2 = if (suffixCount >= 2) {
                            element.next?.next?.node?.searchId ?: -1
                        } else {
                            -1
                        },
                        nextIdentity3 = if (suffixCount >= 3) {
                            element.next?.next?.next?.node?.searchId ?: -1
                        } else {
                            -1
                        },
                        pathId = element.outputPathId,
                        cost = element.backwardCost,
                    )
                ) continue
            }
            if (currentNode.tango == "BOS") {
                val rawPositions = scratch.splitPositions(element.outputPathId)
                if (examinedPatterns.none { it == rawPositions }) {
                    examinedPatterns.add(rawPositions)
                    if (result.none { it == rawPositions } && result.size < 2) {
                        result.add(rawPositions)
                    } else {
                        shiftRefinedSplitPattern(rawPositions, result)?.let { shifted ->
                            if (result.none { it == shifted }) result.add(shifted)
                        }
                    }
                    if (result.size >= 2) {
                        val first = result[0]
                        val second = result[1]
                        if (!first.containsAll(second) && !second.containsAll(first)) {
                            val combined = (first + second).distinct().sorted()
                            if (result.none { it == combined }) result.add(combined)
                            return result
                        }
                    }
                }
                continue
            }
            val expansions = cachedBackwardExpansions(
                graph = graph,
                element = element,
                connectionMatrix = connectionMatrix,
                ngramRuleScorer = ngramRuleScorer,
                boundaryChecker = boundaryChecker,
                scratch = scratch,
            )
            for (index in 0 until expansions.size) {
                enqueueBunsetsuSplitExpansion(
                    previousNode = checkNotNull(expansions.previousNodes[index]),
                    localCost = expansions.localCosts[index],
                    element = element,
                    scratch = scratch,
                )
            }
        }
        return result
    }

    /**
     * A boundary-only search can encounter a refinement of an already returned segmentation
     * before it encounters the equivalent output-distinct path used by the normal candidate
     * search.  The old output-string de-duplication suppresses that refinement: the new boundary
     * moves the preceding split instead of retaining both adjacent splits.  Canonicalizing the
     * refinement here reproduces that observable split-pattern order without enumerating the 32
     * output strings that used to be searched solely for the system n-gram safety window.
     */
    private fun shiftRefinedSplitPattern(
        positions: List<Int>,
        earlierPatterns: List<List<Int>>,
    ): List<Int>? {
        if (earlierPatterns.any { it == positions }) return null
        // When the unsplit reading is already an explicit alternative, retaining both boundaries
        // is itself an observable refinement (rather than a duplicate boundary move).
        if (earlierPatterns.any { it.isEmpty() }) return positions
        val refinedFrom = earlierPatterns.firstOrNull { earlier ->
            positions.size > earlier.size && positions.containsAll(earlier)
        } ?: return null
        val addedBoundary = positions.firstOrNull { it !in refinedFrom } ?: return null
        val precedingBoundary = refinedFrom.lastOrNull { it < addedBoundary } ?: return null
        return positions.filterNot { it == precedingBoundary }
    }

    private fun enqueueBunsetsuSplitExpansion(
        previousNode: Node,
        localCost: Int,
        element: PathQueueElement,
        scratch: BackwardSearchScratch,
    ) {
        if (previousNode.f == Int.MAX_VALUE) return
        val backwardCost = element.backwardCost + localCost
        val currentNode = element.node
        val splitPathId = if (
            currentNode.tango != "EOS" &&
            currentNode.sPos > 0 &&
            isChipBoundary(previousNode, currentNode)
        ) {
            scratch.prependSplitPosition(currentNode.sPos, element.outputPathId)
        } else {
            element.outputPathId
        }
        val suffixCount = scratch.requiredSuffixNodeCount
        if (
            !scratch.bestSplitCostsByState.putIfAmongLowest(
                nodeIdentity = previousNode.searchSplitId,
                nextIdentity1 = if (suffixCount >= 1) currentNode.searchSplitId else -1,
                nextIdentity2 = if (suffixCount >= 2) {
                    element.next?.node?.searchId ?: -1
                } else {
                    -1
                },
                nextIdentity3 = if (suffixCount >= 3) {
                    element.next?.next?.node?.searchId ?: -1
                } else {
                    -1
                },
                pathId = splitPathId,
                cost = backwardCost,
            )
        ) {
            scratch.recordStateRejection()
            return
        }
        scratch.queue.add(
            scratch.queueElement(
                node = previousNode,
                priorityCost = backwardCost + previousNode.f,
                backwardCost = backwardCost,
                next = element,
                outputPathId = splitPathId,
                sourceMask = 0,
            ),
        )
    }

    /** Avoids allocating a hash table for the common one-match conversion path. */
    private class SmallSystemNgramMatchSet : AbstractMutableSet<String>() {
        private var first: String? = null
        private var second: String? = null
        private var third: String? = null
        private var fourth: String? = null
        private var overflow: LinkedHashSet<String>? = null

        override val size: Int
            get() = inlineSize() + (overflow?.size ?: 0)

        override fun contains(element: String): Boolean =
            first == element || second == element || third == element || fourth == element ||
                overflow?.contains(element) == true

        override fun add(element: String): Boolean {
            if (contains(element)) return false
            when (inlineSize()) {
                0 -> first = element
                1 -> second = element
                2 -> third = element
                3 -> fourth = element
                else -> return overflowSet().add(element)
            }
            return true
        }

        override fun iterator(): MutableIterator<String> = object : MutableIterator<String> {
            private var index = 0
            private val overflowIterator by lazy(LazyThreadSafetyMode.NONE) {
                overflow?.iterator() ?: emptyList<String>().iterator()
            }

            override fun hasNext(): Boolean = index < inlineSize() || overflowIterator.hasNext()

            override fun next(): String {
                if (index < inlineSize()) {
                    return when (index++) {
                        0 -> checkNotNull(first)
                        1 -> checkNotNull(second)
                        2 -> checkNotNull(third)
                        else -> checkNotNull(fourth)
                    }
                }
                return overflowIterator.next()
            }

            override fun remove(): Unit = throw UnsupportedOperationException()
        }

        private fun inlineSize(): Int = when {
            fourth != null -> 4
            third != null -> 3
            second != null -> 2
            first != null -> 1
            else -> 0
        }

        private fun overflowSet(): LinkedHashSet<String> = overflow ?: LinkedHashSet<String>().also {
            overflow = it
        }
    }

    private fun getYomiUsedFromPath(path: PathQueueElement): String {
        val result = StringBuilder()
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                result.append(node.yomiUsed)
            }
            current = current.next
        }
        return result.toString()
    }

    private fun getPathStringsFromPath(path: PathQueueElement): List<String> {
        val result = mutableListOf<String>()
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                result.add(node.tango)
            }
            current = current.next
        }
        return result
    }

    /** 経路の語（BOS/EOS を除く、先頭から）。 */
    private fun getNodesFromPath(path: PathQueueElement): List<Node> {
        val result = ArrayList<Node>()
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") result.add(node)
            current = current.next
        }
        return result
    }

    private fun getConversionSegmentsFromPath(
        path: PathQueueElement,
    ): List<CandidateConversionSegment> {
        val result = mutableListOf<CandidateConversionSegment>()
        var currentPosition = 0
        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                val nextPosition = currentPosition + node.len.toInt()
                result.add(
                    CandidateConversionSegment(
                        inputStart = currentPosition,
                        inputEnd = nextPosition,
                        output = node.tango,
                        leftId = node.l.toInt(),
                        rightId = node.r.toInt(),
                    ),
                )
                currentPosition = nextPosition
            }
            current = current.next
        }
        return result
    }

    private fun getBunsetsuPositionsFromPath(
        path: PathQueueElement,
    ): List<Int> {
        val positions = mutableListOf<Int>()
        var currentPosition = 0
        var prevNode: Node? = null

        var current: PathQueueElement? = path
        while (current != null) {
            val node = current.node
            if (node.tango != "BOS" && node.tango != "EOS") {
                if (currentPosition > 0) {
                    // Mozc's boundary table constrains conversion paths; it does not represent
                    // the split points used by the IME's sequential bunsetsu conversion UI.
                    // Keep display splitting on the original POS-based rule.
                    val isBoundary = isChipBoundary(prevNode, node)
                    if (isBoundary) {
                        positions.add(currentPosition)
                    }
                }
                currentPosition += node.len.toInt()
                prevNode = node
            }
            current = current.next
        }

        return positions
    }

    private fun getBunsetsuPositions(
        bosNode: Node,
    ): List<Int> {
        val positions = mutableListOf<Int>()
        var currentPosition = 0
        var tempNode = bosNode.next

        var prevNode: Node? = null
        while (tempNode != null && tempNode.tango != "EOS") {
            if (currentPosition > 0) {
                val isBoundary = isChipBoundary(prevNode, tempNode)
                if (isBoundary) {
                    positions.add(currentPosition)
                }
            }
            currentPosition += tempNode.len.toInt()
            prevNode = tempNode
            tempNode = tempNode.next
        }

        return positions
    }

    /**
     * 文節チップの区切り（表示だけ。変換結果は変わらない）。2026-12-15（h1215 audit/b4 の V1、ok 行のチップ＝文節 28%→43%）:
     * サ変名詞（1841）も自立語。句読点・記号は左のチップに付ける。接頭詞（2596..2642）の次の語は接頭詞と同じチップ。
     * NK_CHIP_V0=1 で元の規則（[isIndependentWord] だけ）。
     */
    private fun isChipBoundary(prev: Node?, node: Node): Boolean {
        if (chipV0) return isIndependentWord(node.l)
        if (!isIndependentWord(node.l) && node.l.toInt() != 1841) return false
        if (CHIP_PUNCT.matches(node.tango)) return false
        if (prev != null && prev.l.toInt() in 2596..2642) return false
        return true
    }

    private fun isIndependentWord(id: Short): Boolean {
        return when (val idInt = id.toInt()) {
            in 12..28, in 2590..2670 -> true
            in 577..856 -> true
            in 2390..2471 -> true
            in 1842..2195 -> idInt !in 1937..2040
            else -> false
        }
    }
}
