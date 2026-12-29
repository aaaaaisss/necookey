package com.kazumaproject.markdownhelperkeyboard.converter.engine

import android.content.Context
import android.os.Build
import com.kazumaproject.Louds.LOUDS
import com.kazumaproject.Louds.with_term_id.LOUDSWithTermId
import com.kazumaproject.convertFullWidthToHalfWidth
import com.kazumaproject.core.domain.extensions.toHankakuAlphabet
import com.kazumaproject.core.domain.extensions.toHankakuKatakana
import com.kazumaproject.data.emoji.Emoji
import com.kazumaproject.data.emoticon.Emoticon
import com.kazumaproject.data.symbol.Symbol
import com.kazumaproject.dictionary.TokenArray
import com.kazumaproject.domain.categorizeEmoji
import com.kazumaproject.domain.sortByEmojiCategory
import com.kazumaproject.domain.toEmoticonCategory
import com.kazumaproject.domain.toSymbolCategory
import com.kazumaproject.hiraToKata
import com.kazumaproject.markdownhelperkeyboard.converter.ConnectionMatrix
import com.kazumaproject.markdownhelperkeyboard.converter.bitset.SuccinctBitVector
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TIME
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.KanaCandidateOrder
import com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphBuilder
import com.kazumaproject.markdownhelperkeyboard.converter.graph.GraphNodeDedupMode
import com.kazumaproject.markdownhelperkeyboard.converter.graph.S9DiffLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.graph.SystemDictionaryErrata
import com.kazumaproject.graph.Node
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcBoundaryMode
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcNodeAttributeTable
import com.kazumaproject.markdownhelperkeyboard.converter.mozc.MozcSegmenter
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.FindPath
import com.kazumaproject.markdownhelperkeyboard.converter.trace.BoundaryTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.CandidateTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ConversionTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.ForwardDpTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.GraphNodeTrace
import com.kazumaproject.markdownhelperkeyboard.converter.trace.PenaltyTrace
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategoryLoadState
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileRole
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileSpecs
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.addCommasToNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.containsDigit
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.containsFullWidthNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.convertFullWidthAlnumToHalfWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.convertFullWidthNumbersToHalfWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.convertToKanjiNotation
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.createValueBasedSymbolCandidates
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllEnglishLetters
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllFullWidthAscii
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHalfWidthAscii
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.replaceJapaneseCharactersForEnglish
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toFullWidth
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toKanji
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toNumber
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toNumberExponent
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toSubscriptDigits
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.toSuperscriptDigits
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.toFullWidthDigitsEfficient
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.ObjectInputStream
import java.util.Calendar
import java.util.Locale

internal const val POS_ID_COUNTER_GENERIC: Short = 2011
internal const val POS_ID_COUNTER_TIME: Short = 2015
internal const val POS_ID_NUMBER_ARABIC: Short = 2044
internal const val POS_ID_NUMBER_SEPARATED: Short = 2045
internal const val POS_ID_NUMBER_KANJI: Short = 2046
private const val ENGLISH_READING_CAPITALIZED_SCORE_OFFSET = 1_500
private const val ENGLISH_READING_UPPERCASE_SCORE_OFFSET = 3_000
/** 画面文脈のカタカナ語の前方一致（[ContextLexicon]）: 読み 3 字から、コスト 3000 ＋ 足りない 1 字 300 − 層の加点の半分、最大 3 件。 */
private const val CONTEXT_COMPLETION_MIN_INPUT = 3
private const val CONTEXT_COMPLETION_COST = 3_000
private const val CONTEXT_COMPLETION_PER_CHAR = 300
private const val CONTEXT_COMPLETION_LIMIT = 3

internal fun shouldIncludeSymbolEmojiReading(
    inputLength: Int,
    readingLength: Int,
    predictionConfig: PredictionConfig,
): Boolean = readingLength == inputLength || (
    predictionConfig.japanesePredictionEnabled &&
        predictionConfig.symbolEmojiEnabled &&
        predictionConfig.acceptsJapaneseReading(inputLength, readingLength)
    )

internal fun createJapaneseNumberValueBasedCandidates(
    input: String,
    showSymbolCandidates: Boolean = true,
): List<Candidate> {
    if (!showSymbolCandidates) return emptyList()
    val numberValue = input.toNumber()?.second?.toLongOrNull() ?: return emptyList()
    return createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
}

class KanaKanjiEngine {

    private lateinit var graphBuilder: GraphBuilder
    private lateinit var findPath: FindPath
    private var dictionaryBinaryReader: DictionaryBinaryReader? = null

    @Volatile
    private var initialOptionalDictionaryStateLoaded: Boolean = false

    private lateinit var connectionMatrix: ConnectionMatrix.CostTable

    private lateinit var systemYomiTrie: LOUDSWithTermId
    private lateinit var systemTangoTrie: LOUDS
    private lateinit var systemTokenArray: TokenArray

    private lateinit var systemSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var systemSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var systemSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var systemSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var singleKanjiYomiTrie: LOUDSWithTermId
    private lateinit var singleKanjiTangoTrie: LOUDS
    private lateinit var singleKanjiTokenArray: TokenArray

    private lateinit var singleKanjiSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var singleKanjiSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var singleKanjiSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var singleKanjiSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var emojiYomiTrie: LOUDSWithTermId
    private lateinit var emojiTangoTrie: LOUDS
    private lateinit var emojiTokenArray: TokenArray

    private lateinit var emojiSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var emojiSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var emojiSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var emojiSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var emoticonYomiTrie: LOUDSWithTermId
    private lateinit var emoticonTangoTrie: LOUDS
    private lateinit var emoticonTokenArray: TokenArray

    private lateinit var emoticonSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var emoticonSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var emoticonSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var emoticonSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var symbolYomiTrie: LOUDSWithTermId
    private lateinit var symbolTangoTrie: LOUDS
    private lateinit var symbolTokenArray: TokenArray

    private lateinit var symbolSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var symbolSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var symbolSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var symbolSuccinctBitVectorTangoLBS: SuccinctBitVector

    private lateinit var readingCorrectionYomiTrie: LOUDSWithTermId
    private lateinit var readingCorrectionTangoTrie: LOUDS
    private lateinit var readingCorrectionTokenArray: TokenArray

    private lateinit var readingCorrectionSuccinctBitVectorLBSYomi: SuccinctBitVector
    private lateinit var readingCorrectionSuccinctBitVectorIsLeafYomi: SuccinctBitVector
    private lateinit var readingCorrectionSuccinctBitVectorTokenArray: SuccinctBitVector
    private lateinit var readingCorrectionSuccinctBitVectorTangoLBS: SuccinctBitVector

    @Volatile
    private var readingCorrectionDictionaryEnabled: Boolean = true

    @Volatile
    private var englishReadingDictionary: TripleDictionaryData? = null

    private var personYomiTrie: LOUDSWithTermId? = null
    private var personTangoTrie: LOUDS? = null
    private var personTokenArray: TokenArray? = null

    private var personSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var personSuccinctBitVectorIsLeaf: SuccinctBitVector? = null
    private var personSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var personSuccinctBitVectorLBSTango: SuccinctBitVector? = null

    private var placesYomiTrie: LOUDSWithTermId? = null
    private var placesTangoTrie: LOUDS? = null
    private var placesTokenArray: TokenArray? = null

    private var placesSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var placesSuccinctBitVectorIsLeaf: SuccinctBitVector? = null
    private var placesSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var placesSuccinctBitVectorLBSTango: SuccinctBitVector? = null

    private var wikiYomiTrie: LOUDSWithTermId? = null
    private var wikiTangoTrie: LOUDS? = null
    private var wikiTokenArray: TokenArray? = null

    private var wikiSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var wikiSuccinctBitVectorIsLeaf: SuccinctBitVector? = null
    private var wikiSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var wikiSuccinctBitVectorLBSTango: SuccinctBitVector? = null

    private var neologdYomiTrie: LOUDSWithTermId? = null
    private var neologdTangoTrie: LOUDS? = null
    private var neologdTokenArray: TokenArray? = null

    private var neologdSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var neologdSuccinctBitVectorIsLeaf: SuccinctBitVector? = null
    private var neologdSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var neologdSuccinctBitVectorLBSTango: SuccinctBitVector? = null

    private var webYomiTrie: LOUDSWithTermId? = null
    private var webTangoTrie: LOUDS? = null
    private var webTokenArray: TokenArray? = null

    private var webSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var webSuccinctBitVectorIsLeaf: SuccinctBitVector? = null
    private var webSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var webSuccinctBitVectorLBSTango: SuccinctBitVector? = null

    private var systemUserYomiTrie: LOUDSWithTermId? = null
    private var systemUserTangoTrie: LOUDS? = null
    private var systemUserTokenArray: TokenArray? = null
    private var systemUserSuccinctBitVectorLBSYomi: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorIsLeaf: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorTokenArray: SuccinctBitVector? = null
    private var systemUserSuccinctBitVectorLBSTango: SuccinctBitVector? = null

    private lateinit var englishEngine: EnglishEngine
    private var mozcSegmenter: MozcSegmenter? = null
    private var mozcNodeAttributeTable: MozcNodeAttributeTable? = null

    @Volatile
    private var mozcDictionaryActive: Boolean = false

    private fun isMozcParityEnabled(): Boolean =
        mozcDictionaryActive && mozcSegmenter != null && mozcNodeAttributeTable != null

    private fun graphNodeDedupModeForCurrentDictionary(): GraphNodeDedupMode =
        if (isMozcParityEnabled()) {
            GraphNodeDedupMode.MOZC_KEEP_ALL
        } else {
            GraphNodeDedupMode.EXISTING_BY_TANGO_L_R
        }

    private fun mozcNodeAttributeTableForCurrentDictionary(): MozcNodeAttributeTable? =
        if (isMozcParityEnabled()) mozcNodeAttributeTable else null

    fun setDictionaryBinaryReader(reader: DictionaryBinaryReader) {
        dictionaryBinaryReader = reader
    }

    private fun dictionaryReader(context: Context): DictionaryBinaryReader {
        dictionaryBinaryReader?.let { return it }
        val appContext = context.applicationContext
        val store = DictionaryOverrideStore(appContext, DictionaryOverrideValidator())
        return DictionaryBinaryReader(DictionarySourceResolver(appContext, store), store)
    }

    private fun readerCategoryState(
        context: Context,
        category: DictionaryCategory,
    ): DictionaryCategoryLoadState {
        val appContext = context.applicationContext
        val store = DictionaryOverrideStore(appContext, DictionaryOverrideValidator())
        return DictionarySourceResolver(appContext, store).resolveCategoryLoadState(category)
    }

    private val loadableOptionalStates = setOf(
        DictionaryCategoryLoadState.Bundled,
        DictionaryCategoryLoadState.User,
    )

    private data class TripleDictionaryData(
        val tangoTrie: LOUDS,
        val yomiTrie: LOUDSWithTermId,
        val tokenArray: TokenArray,
        val succinctBitVectorLBSYomi: SuccinctBitVector,
        val succinctBitVectorIsLeafYomi: SuccinctBitVector,
        val succinctBitVectorTokenArray: SuccinctBitVector,
        val succinctBitVectorTangoLBS: SuccinctBitVector,
    )

    private data class ConnectionMatrixSnapshot(
        val costTable: ConnectionMatrix.CostTable,
    )

    private fun connectionMatrixSnapshot(): ConnectionMatrixSnapshot {
        // 辞書共通化: 接続行列は読み込み済み S9 辞書内の行列。設定で読み込んだ直後（エンジン再構築前）でも
        // 使えるよう、毎回 S9 側を優先する。未読み込みの間は初期化時の表（一定コスト）で変換を続ける。
        S9DiffLexicon.connectionMatrix()?.let { return ConnectionMatrixSnapshot(it) }
        return synchronized(this) {
            ConnectionMatrixSnapshot(
                costTable = if (::connectionMatrix.isInitialized) {
                    connectionMatrix
                } else {
                    S9DiffLexicon.connectionMatrixOrDummy()
                },
            )
        }
    }

    fun convertWithTrace(input: String): ConversionTrace = runBlocking {
        val graphNodeTrace = mutableListOf<GraphNodeTrace>()
        val penaltyTrace = mutableListOf<PenaltyTrace>()
        val forwardDpTrace = mutableListOf<ForwardDpTrace>()
        val boundaryTrace = mutableListOf<BoundaryTrace>()
        val candidateTrace = mutableListOf<CandidateTrace>()

        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = null,
            learnRepository = null,
            wikiYomiTrie = wikiYomiTrie,
            wikiTangoTrie = wikiTangoTrie,
            wikiTokenArray = wikiTokenArray,
            succinctBitVectorLBSWikiYomi = wikiSuccinctBitVectorLBSYomi,
            succinctBitVectorWikiTangoLBS = wikiSuccinctBitVectorLBSTango,
            succinctBitVectorWikiTokenArray = wikiSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafWikiYomi = wikiSuccinctBitVectorIsLeaf,
            webYomiTrie = webYomiTrie,
            webTangoTrie = webTangoTrie,
            webTokenArray = webTokenArray,
            succinctBitVectorLBSwebYomi = webSuccinctBitVectorLBSYomi,
            succinctBitVectorwebTangoLBS = webSuccinctBitVectorLBSTango,
            succinctBitVectorwebTokenArray = webSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafwebYomi = webSuccinctBitVectorIsLeaf,
            personYomiTrie = personYomiTrie,
            personTangoTrie = personTangoTrie,
            personTokenArray = personTokenArray,
            succinctBitVectorLBSpersonYomi = personSuccinctBitVectorLBSYomi,
            succinctBitVectorpersonTangoLBS = personSuccinctBitVectorLBSTango,
            succinctBitVectorpersonTokenArray = personSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafpersonYomi = personSuccinctBitVectorIsLeaf,
            neologdYomiTrie = neologdYomiTrie,
            neologdTangoTrie = neologdTangoTrie,
            neologdTokenArray = neologdTokenArray,
            succinctBitVectorLBSneologdYomi = neologdSuccinctBitVectorLBSYomi,
            succinctBitVectorneologdTangoLBS = neologdSuccinctBitVectorLBSTango,
            succinctBitVectorneologdTokenArray = neologdSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafneologdYomi = neologdSuccinctBitVectorIsLeaf,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            graphNodeTrace = graphNodeTrace,
        )

        if (graph.isNotEmpty()) {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStarWithBunsetsu(
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = 1000,
                penaltyTrace = penaltyTrace,
                forwardDpTrace = forwardDpTrace,
                boundaryTrace = boundaryTrace,
                candidateTrace = candidateTrace,
            )
        }

        ConversionTrace(
            input = input,
            graphNodes = graphNodeTrace,
            penaltyEvents = penaltyTrace,
            forwardDpEvents = forwardDpTrace,
            boundaryEvents = boundaryTrace,
            finalCandidates = candidateTrace,
        )
    }

    fun applyDictionaryOverrideState(context: Context) {
        val reader = dictionaryReader(context)
        val appContext = context.applicationContext
        // 主辞書（S9DiffLexicon）: 読み込み済み S9 辞書の状態を合わせる。
        // 設定画面から戻った直後の反映はキーボード表示時の refresh 呼び出しが別途要る。
        S9DiffLexicon.refresh(appContext)
        // Only bundled dictionaries are loaded (external overrides were removed), so the
        // former cross-file compatibility check (which read the raw bundled sources) is gone.
        val newConnectionMatrix = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val newSystem = loadTripleDictionary(reader, DictionaryCategory.SYSTEM)
        val newSingleKanji = loadTripleDictionary(reader, DictionaryCategory.SINGLE_KANJI)
        val newEmoji = loadTripleDictionary(reader, DictionaryCategory.EMOJI)
        val newEmoticon = loadTripleDictionary(reader, DictionaryCategory.EMOTICON)
        val newSymbol = loadTripleDictionary(reader, DictionaryCategory.SYMBOL)
        val newEnglishReading = loadEnglishReadingDictionary(reader)

        val readingCorrectionState =
            reader.resolveCategoryLoadState(DictionaryCategory.READING_CORRECTION)
        val newReadingCorrection = if (readingCorrectionState in loadableOptionalStates) {
            loadTripleDictionary(reader, DictionaryCategory.READING_CORRECTION)
        } else {
            null
        }

        val newPerson = loadOptionalTripleDictionary(reader, DictionaryCategory.PERSON_NAME)
        // 地名辞書は予測の地名候補（設定 mozc_ut_places、既定オフ）でしか使わないので、オフなら読まない（lean-1211）
        val newPlaces = if (placesDictionaryWanted) loadOptionalTripleDictionary(reader, DictionaryCategory.PLACES) else null
        val newWiki = loadOptionalTripleDictionary(reader, DictionaryCategory.WIKI)
        val newNeologd = loadOptionalTripleDictionary(reader, DictionaryCategory.NEOLOGD)
        val newWeb = loadOptionalTripleDictionary(reader, DictionaryCategory.WEB)
        // Mozc 境界・属性表は品詞 ID 体系が同じ S9 辞書が主辞書のときもそのまま使える。
        val newMozcDictionaryActive = S9DiffLexicon.isReady

        synchronized(this) {
            connectionMatrix = newConnectionMatrix
            assignSystemDictionary(newSystem)
            assignSingleKanjiDictionary(newSingleKanji)
            assignEmojiDictionary(newEmoji)
            assignEmoticonDictionary(newEmoticon)
            assignSymbolDictionary(newSymbol)
            assignEnglishReadingDictionary(newEnglishReading)

            if (newReadingCorrection != null) {
                assignReadingCorrectionDictionary(newReadingCorrection)
                readingCorrectionDictionaryEnabled = true
            } else {
                readingCorrectionDictionaryEnabled = false
            }

            assignPersonDictionary(newPerson)
            assignPlacesDictionary(newPlaces)
            assignWikiDictionary(newWiki)
            assignNeologdDictionary(newNeologd)
            assignWebDictionary(newWeb)
            mozcDictionaryActive = newMozcDictionaryActive
            initialOptionalDictionaryStateLoaded = true
        }
    }

    /**
     * Completes the dictionary state that is not supplied by the Hilt graph without rebuilding
     * the already-loaded core dictionaries. The IME starts this once in the background instead
     * of racing the first input against a redundant full dictionary reload.
     */
    fun initializeOptionalDictionaryStateFromCurrentSources() {
        val reader = checkNotNull(dictionaryBinaryReader) {
            "DictionaryBinaryReader must be configured before optional dictionaries"
        }
        val newPerson = loadOptionalTripleDictionary(reader, DictionaryCategory.PERSON_NAME)
        // 地名辞書は予測の地名候補（設定 mozc_ut_places、既定オフ）でしか使わないので、オフなら読まない（lean-1211）
        val newPlaces = if (placesDictionaryWanted) loadOptionalTripleDictionary(reader, DictionaryCategory.PLACES) else null
        val newWiki = loadOptionalTripleDictionary(reader, DictionaryCategory.WIKI)
        val newNeologd = loadOptionalTripleDictionary(reader, DictionaryCategory.NEOLOGD)
        val newWeb = loadOptionalTripleDictionary(reader, DictionaryCategory.WEB)
        val newEnglishReading = loadEnglishReadingDictionary(reader)
        synchronized(this) {
            assignEnglishReadingDictionary(newEnglishReading)
            assignPersonDictionary(newPerson)
            assignPlacesDictionary(newPlaces)
            assignWikiDictionary(newWiki)
            assignNeologdDictionary(newNeologd)
            assignWebDictionary(newWeb)
            initialOptionalDictionaryStateLoaded = true
        }
    }

    fun isInitialOptionalDictionaryStateLoaded(): Boolean =
        initialOptionalDictionaryStateLoaded

    private fun loadOptionalTripleDictionary(
        reader: DictionaryBinaryReader,
        category: DictionaryCategory,
    ): TripleDictionaryData? =
        if (reader.resolveCategoryLoadState(category) in loadableOptionalStates) {
            loadTripleDictionary(reader, category)
        } else {
            null
        }

    private fun loadEnglishReadingDictionary(
        reader: DictionaryBinaryReader,
    ): TripleDictionaryData? =
        if (reader.resolveCategoryLoadState(DictionaryCategory.ENGLISH_READING) ==
            DictionaryCategoryLoadState.Disabled
        ) {
            null
        } else {
            loadTripleDictionary(reader, DictionaryCategory.ENGLISH_READING)
        }

    private fun loadTripleDictionary(
        reader: DictionaryBinaryReader,
        category: DictionaryCategory,
    ): TripleDictionaryData {
        val specs = DictionaryFileSpecs.forCategory(category)
        val tangoKey = specs.first { it.role == DictionaryFileRole.TANGO }.key
        val yomiKey = specs.first { it.role == DictionaryFileRole.YOMI }.key
        val tokenKey = specs.first { it.role == DictionaryFileRole.TOKEN }.key
        val tangoTrie = reader.loadLouds(tangoKey)
        val yomiTrie = reader.loadLoudsWithTermId(yomiKey)
        val tokenArray = reader.loadTokenArray(tokenKey)
        return TripleDictionaryData(
            tangoTrie = tangoTrie,
            yomiTrie = yomiTrie,
            tokenArray = tokenArray,
            succinctBitVectorLBSYomi = reader.loadYomiLbsIndex(yomiKey, yomiTrie),
            succinctBitVectorIsLeafYomi = reader.loadYomiLeafIndex(yomiKey, yomiTrie),
            succinctBitVectorTokenArray = reader.loadTokenIndex(tokenKey, tokenArray),
            succinctBitVectorTangoLBS = reader.loadTangoLbsIndex(tangoKey, tangoTrie),
        )
    }

    fun buildEngine(
        graphBuilder: GraphBuilder,
        findPath: FindPath,
        connectionMatrix: ConnectionMatrix.CostTable,

        systemTangoTrie: LOUDS,
        systemYomiTrie: LOUDSWithTermId,
        systemTokenArray: TokenArray,
        systemSuccinctBitVectorLBSYomi: SuccinctBitVector,
        systemSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        systemSuccinctBitVectorTokenArray: SuccinctBitVector,
        systemSuccinctBitVectorTangoLBS: SuccinctBitVector,

        singleKanjiTangoTrie: LOUDS,
        singleKanjiYomiTrie: LOUDSWithTermId,
        singleKanjiTokenArray: TokenArray,
        singleKanjiSuccinctBitVectorLBSYomi: SuccinctBitVector,
        singleKanjiSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        singleKanjiSuccinctBitVectorTokenArray: SuccinctBitVector,
        singleKanjiSuccinctBitVectorTangoLBS: SuccinctBitVector,

        emojiTangoTrie: LOUDS,
        emojiYomiTrie: LOUDSWithTermId,
        emojiTokenArray: TokenArray,
        emojiSuccinctBitVectorLBSYomi: SuccinctBitVector,
        emojiSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        emojiSuccinctBitVectorTokenArray: SuccinctBitVector,
        emojiSuccinctBitVectorTangoLBS: SuccinctBitVector,

        emoticonTangoTrie: LOUDS,
        emoticonYomiTrie: LOUDSWithTermId,
        emoticonTokenArray: TokenArray,
        emoticonSuccinctBitVectorLBSYomi: SuccinctBitVector,
        emoticonSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        emoticonSuccinctBitVectorTokenArray: SuccinctBitVector,
        emoticonSuccinctBitVectorTangoLBS: SuccinctBitVector,

        symbolTangoTrie: LOUDS,
        symbolYomiTrie: LOUDSWithTermId,
        symbolTokenArray: TokenArray,
        symbolSuccinctBitVectorLBSYomi: SuccinctBitVector,
        symbolSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        symbolSuccinctBitVectorTokenArray: SuccinctBitVector,
        symbolSuccinctBitVectorTangoLBS: SuccinctBitVector,

        readingCorrectionTangoTrie: LOUDS,
        readingCorrectionYomiTrie: LOUDSWithTermId,
        readingCorrectionTokenArray: TokenArray,
        readingCorrectionSuccinctBitVectorLBSYomi: SuccinctBitVector,
        readingCorrectionSuccinctBitVectorIsLeafYomi: SuccinctBitVector,
        readingCorrectionSuccinctBitVectorTokenArray: SuccinctBitVector,
        readingCorrectionSuccinctBitVectorTangoLBS: SuccinctBitVector,

        engineEngine: EnglishEngine,
        mozcSegmenter: MozcSegmenter? = null,
        mozcNodeAttributeTable: MozcNodeAttributeTable? = null,
        mozcDictionaryActive: Boolean = false,
    ) {
        this@KanaKanjiEngine.graphBuilder = graphBuilder
        this@KanaKanjiEngine.findPath = findPath
        this@KanaKanjiEngine.mozcSegmenter = mozcSegmenter
        this@KanaKanjiEngine.mozcNodeAttributeTable = mozcNodeAttributeTable
        this@KanaKanjiEngine.mozcDictionaryActive = mozcDictionaryActive
        this@KanaKanjiEngine.findPath.configureMozcParityProviders(
            mozcSegmenterProvider = {
                if (this@KanaKanjiEngine.isMozcParityEnabled()) {
                    this@KanaKanjiEngine.mozcSegmenter
                } else {
                    null
                }
            },
            mozcBoundaryModeProvider = { MozcBoundaryMode.ONLY_EDGE },
        )

        // System
        this@KanaKanjiEngine.connectionMatrix = connectionMatrix
        this@KanaKanjiEngine.systemTangoTrie = systemTangoTrie
        this@KanaKanjiEngine.systemTokenArray = systemTokenArray
        this@KanaKanjiEngine.systemYomiTrie = systemYomiTrie
        this@KanaKanjiEngine.systemSuccinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.systemSuccinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.systemSuccinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.systemSuccinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS
        // 点数表（NkScore）の未知語・接続コストの口（2026-12-17）。表が無ければ使われない。
        com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScoreStage.dict = nkScoreDict()


        // Single Kanji
        this@KanaKanjiEngine.singleKanjiTangoTrie = singleKanjiTangoTrie
        this@KanaKanjiEngine.singleKanjiTokenArray = singleKanjiTokenArray
        this@KanaKanjiEngine.singleKanjiYomiTrie = singleKanjiYomiTrie
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorLBSYomi =
            singleKanjiSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorIsLeafYomi =
            singleKanjiSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorTokenArray =
            singleKanjiSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.singleKanjiSuccinctBitVectorTangoLBS =
            singleKanjiSuccinctBitVectorTangoLBS

        // Emoji
        this@KanaKanjiEngine.emojiTangoTrie = emojiTangoTrie
        this@KanaKanjiEngine.emojiTokenArray = emojiTokenArray
        this@KanaKanjiEngine.emojiYomiTrie = emojiYomiTrie
        this@KanaKanjiEngine.emojiSuccinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.emojiSuccinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.emojiSuccinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.emojiSuccinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS

        /** Emoticon **/
        this@KanaKanjiEngine.emoticonTangoTrie = emoticonTangoTrie
        this@KanaKanjiEngine.emoticonTokenArray = emoticonTokenArray
        this@KanaKanjiEngine.emoticonYomiTrie = emoticonYomiTrie
        this@KanaKanjiEngine.emoticonSuccinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.emoticonSuccinctBitVectorIsLeafYomi =
            emoticonSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.emoticonSuccinctBitVectorTokenArray =
            emoticonSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.emoticonSuccinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS

        /** Symbol **/
        this@KanaKanjiEngine.symbolTangoTrie = symbolTangoTrie
        this@KanaKanjiEngine.symbolTokenArray = symbolTokenArray
        this@KanaKanjiEngine.symbolYomiTrie = symbolYomiTrie
        this@KanaKanjiEngine.symbolSuccinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.symbolSuccinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.symbolSuccinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.symbolSuccinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS

        /** Reading Correction **/
        this@KanaKanjiEngine.readingCorrectionTangoTrie = readingCorrectionTangoTrie
        this@KanaKanjiEngine.readingCorrectionTokenArray = readingCorrectionTokenArray
        this@KanaKanjiEngine.readingCorrectionYomiTrie = readingCorrectionYomiTrie
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorLBSYomi =
            readingCorrectionSuccinctBitVectorLBSYomi
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorIsLeafYomi =
            readingCorrectionSuccinctBitVectorIsLeafYomi
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorTokenArray =
            readingCorrectionSuccinctBitVectorTokenArray
        this@KanaKanjiEngine.readingCorrectionSuccinctBitVectorTangoLBS =
            readingCorrectionSuccinctBitVectorTangoLBS


        this@KanaKanjiEngine.graphBuilder.updateSystemUserDictionary(
            yomiTrie = null,
            tangoTrie = null,
            tokenArray = null,
            succinctBitVectorLBSYomi = null,
            succinctBitVectorIsLeafYomi = null,
            succinctBitVectorTokenArray = null,
            succinctBitVectorTangoLBS = null,
        )
        this.englishEngine = engineEngine
    }

    private fun assignSystemDictionary(data: TripleDictionaryData) {
        systemTangoTrie = data.tangoTrie
        systemYomiTrie = data.yomiTrie
        systemTokenArray = data.tokenArray
        systemSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        systemSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        systemSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        systemSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignSingleKanjiDictionary(data: TripleDictionaryData) {
        singleKanjiTangoTrie = data.tangoTrie
        singleKanjiYomiTrie = data.yomiTrie
        singleKanjiTokenArray = data.tokenArray
        singleKanjiSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        singleKanjiSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        singleKanjiSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        singleKanjiSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignEmojiDictionary(data: TripleDictionaryData) {
        emojiTangoTrie = data.tangoTrie
        emojiYomiTrie = data.yomiTrie
        emojiTokenArray = data.tokenArray
        emojiSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        emojiSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        emojiSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        emojiSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignEmoticonDictionary(data: TripleDictionaryData) {
        emoticonTangoTrie = data.tangoTrie
        emoticonYomiTrie = data.yomiTrie
        emoticonTokenArray = data.tokenArray
        emoticonSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        emoticonSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        emoticonSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        emoticonSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignSymbolDictionary(data: TripleDictionaryData) {
        symbolTangoTrie = data.tangoTrie
        symbolYomiTrie = data.yomiTrie
        symbolTokenArray = data.tokenArray
        symbolSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        symbolSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        symbolSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        symbolSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignReadingCorrectionDictionary(data: TripleDictionaryData) {
        readingCorrectionTangoTrie = data.tangoTrie
        readingCorrectionYomiTrie = data.yomiTrie
        readingCorrectionTokenArray = data.tokenArray
        readingCorrectionSuccinctBitVectorLBSYomi = data.succinctBitVectorLBSYomi
        readingCorrectionSuccinctBitVectorIsLeafYomi = data.succinctBitVectorIsLeafYomi
        readingCorrectionSuccinctBitVectorTokenArray = data.succinctBitVectorTokenArray
        readingCorrectionSuccinctBitVectorTangoLBS = data.succinctBitVectorTangoLBS
    }

    private fun assignEnglishReadingDictionary(data: TripleDictionaryData?) {
        englishReadingDictionary = data
        if (!::graphBuilder.isInitialized) return
        graphBuilder.updateEnglishReadingDictionary(
            yomiTrie = data?.yomiTrie,
            tangoTrie = data?.tangoTrie,
            tokenArray = data?.tokenArray,
            succinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = data?.succinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = data?.succinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = data?.succinctBitVectorTangoLBS,
        )
    }

    private fun assignPersonDictionary(data: TripleDictionaryData?) {
        personTangoTrie = data?.tangoTrie
        personYomiTrie = data?.yomiTrie
        personTokenArray = data?.tokenArray
        personSuccinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi
        personSuccinctBitVectorIsLeaf = data?.succinctBitVectorIsLeafYomi
        personSuccinctBitVectorTokenArray = data?.succinctBitVectorTokenArray
        personSuccinctBitVectorLBSTango = data?.succinctBitVectorTangoLBS
    }

    private fun assignPlacesDictionary(data: TripleDictionaryData?) {
        placesTangoTrie = data?.tangoTrie
        placesYomiTrie = data?.yomiTrie
        placesTokenArray = data?.tokenArray
        placesSuccinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi
        placesSuccinctBitVectorIsLeaf = data?.succinctBitVectorIsLeafYomi
        placesSuccinctBitVectorTokenArray = data?.succinctBitVectorTokenArray
        placesSuccinctBitVectorLBSTango = data?.succinctBitVectorTangoLBS
    }

    private fun assignWikiDictionary(data: TripleDictionaryData?) {
        wikiTangoTrie = data?.tangoTrie
        wikiYomiTrie = data?.yomiTrie
        wikiTokenArray = data?.tokenArray
        wikiSuccinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi
        wikiSuccinctBitVectorIsLeaf = data?.succinctBitVectorIsLeafYomi
        wikiSuccinctBitVectorTokenArray = data?.succinctBitVectorTokenArray
        wikiSuccinctBitVectorLBSTango = data?.succinctBitVectorTangoLBS
    }

    private fun assignNeologdDictionary(data: TripleDictionaryData?) {
        neologdTangoTrie = data?.tangoTrie
        neologdYomiTrie = data?.yomiTrie
        neologdTokenArray = data?.tokenArray
        neologdSuccinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi
        neologdSuccinctBitVectorIsLeaf = data?.succinctBitVectorIsLeafYomi
        neologdSuccinctBitVectorTokenArray = data?.succinctBitVectorTokenArray
        neologdSuccinctBitVectorLBSTango = data?.succinctBitVectorTangoLBS
    }

    private fun assignWebDictionary(data: TripleDictionaryData?) {
        webTangoTrie = data?.tangoTrie
        webYomiTrie = data?.yomiTrie
        webTokenArray = data?.tokenArray
        webSuccinctBitVectorLBSYomi = data?.succinctBitVectorLBSYomi
        webSuccinctBitVectorIsLeaf = data?.succinctBitVectorIsLeafYomi
        webSuccinctBitVectorTokenArray = data?.succinctBitVectorTokenArray
        webSuccinctBitVectorLBSTango = data?.succinctBitVectorTangoLBS
    }

    fun loadSystemUserDictionaryFromFiles(context: Context) {
        val baseDir = File(context.filesDir, "system_user_dictionary")
        val yomiFile = File(baseDir, "yomi_system_user_dictionary.dat")
        val tangoFile = File(baseDir, "tango_system_user_dictionary.dat")
        val tokenFile = File(baseDir, "token_system_user_dictionary.dat")
        val posTableFile = File(baseDir, "pos_table_system_user_dictionary.dat")
        if (!yomiFile.exists() || !tangoFile.exists() || !tokenFile.exists() || !posTableFile.exists()) {
            releaseSystemUserDictionary()
            return
        }

        ObjectInputStream(BufferedInputStream(FileInputStream(tangoFile))).use {
            this.systemUserTangoTrie = LOUDS().readExternalNotCompress(it)
        }
        ObjectInputStream(BufferedInputStream(FileInputStream(yomiFile))).use {
            this.systemUserYomiTrie = LOUDSWithTermId().readExternalNotCompress(it)
        }
        this.systemUserTokenArray = TokenArray()
        ObjectInputStream(BufferedInputStream(FileInputStream(tokenFile))).use {
            this.systemUserTokenArray?.readExternal(it)
        }
        ObjectInputStream(BufferedInputStream(FileInputStream(posTableFile))).use {
            this.systemUserTokenArray?.readPOSTable(it)
        }

        this.systemUserSuccinctBitVectorLBSYomi = SuccinctBitVector(systemUserYomiTrie!!.LBS)
        this.systemUserSuccinctBitVectorIsLeaf = SuccinctBitVector(systemUserYomiTrie!!.isLeaf)
        this.systemUserSuccinctBitVectorTokenArray =
            SuccinctBitVector(systemUserTokenArray!!.bitvector)
        this.systemUserSuccinctBitVectorLBSTango = SuccinctBitVector(systemUserTangoTrie!!.LBS)

        graphBuilder.updateSystemUserDictionary(
            yomiTrie = systemUserYomiTrie,
            tangoTrie = systemUserTangoTrie,
            tokenArray = systemUserTokenArray,
            succinctBitVectorLBSYomi = systemUserSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemUserSuccinctBitVectorIsLeaf,
            succinctBitVectorTokenArray = systemUserSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemUserSuccinctBitVectorLBSTango,
        )
    }

    fun releaseSystemUserDictionary() {
        this.systemUserTangoTrie = null
        this.systemUserYomiTrie = null
        this.systemUserTokenArray = null
        this.systemUserSuccinctBitVectorLBSYomi = null
        this.systemUserSuccinctBitVectorIsLeaf = null
        this.systemUserSuccinctBitVectorTokenArray = null
        this.systemUserSuccinctBitVectorLBSTango = null
        graphBuilder.updateSystemUserDictionary(
            yomiTrie = null,
            tangoTrie = null,
            tokenArray = null,
            succinctBitVectorLBSYomi = null,
            succinctBitVectorIsLeafYomi = null,
            succinctBitVectorTokenArray = null,
            succinctBitVectorTangoLBS = null,
        )
    }

    fun isSystemUserDictionaryInitialized(): Boolean {
        return !(systemUserYomiTrie == null || systemUserTangoTrie == null || systemUserTokenArray == null)
    }


    fun buildPersonNamesDictionary(context: Context) {
        val reader = dictionaryReader(context)
        if (readerCategoryState(
                context, DictionaryCategory.PERSON_NAME
            ) !in loadableOptionalStates
        ) {
            releasePersonNamesDictionary()
            return
        }
        this.personTangoTrie = reader.loadLouds(DictionaryFileKey.PERSON_NAME_TANGO)
        this.personYomiTrie = reader.loadLoudsWithTermId(DictionaryFileKey.PERSON_NAME_YOMI)

        this.personTokenArray = TokenArray()
        this.personTokenArray = reader.loadTokenArray(DictionaryFileKey.PERSON_NAME_TOKEN)

        this.personSuccinctBitVectorLBSYomi = SuccinctBitVector(personYomiTrie!!.LBS)
        this.personSuccinctBitVectorIsLeaf = SuccinctBitVector(personYomiTrie!!.isLeaf)
        this.personSuccinctBitVectorTokenArray = SuccinctBitVector(personTokenArray!!.bitvector)
        this.personSuccinctBitVectorLBSTango = SuccinctBitVector(personTangoTrie!!.LBS)
    }

    fun buildPlaceDictionary(context: Context) {
        val reader = dictionaryReader(context)
        if (readerCategoryState(context, DictionaryCategory.PLACES) !in loadableOptionalStates) {
            releasePlacesDictionary()
            return
        }
        this.placesTangoTrie = reader.loadLouds(DictionaryFileKey.PLACES_TANGO)
        this.placesYomiTrie = reader.loadLoudsWithTermId(DictionaryFileKey.PLACES_YOMI)
        this.placesTokenArray = reader.loadTokenArray(DictionaryFileKey.PLACES_TOKEN)
        this.placesSuccinctBitVectorLBSYomi = SuccinctBitVector(placesYomiTrie!!.LBS)
        this.placesSuccinctBitVectorIsLeaf = SuccinctBitVector(placesYomiTrie!!.isLeaf)
        this.placesSuccinctBitVectorTokenArray = SuccinctBitVector(placesTokenArray!!.bitvector)
        this.placesSuccinctBitVectorLBSTango = SuccinctBitVector(placesTangoTrie!!.LBS)
    }

    fun releasePersonNamesDictionary() {
        this.personTangoTrie = null
        this.personYomiTrie = null
        this.personTokenArray = null
        this.personSuccinctBitVectorLBSYomi = null
        this.personSuccinctBitVectorIsLeaf = null
        this.personSuccinctBitVectorTokenArray = null
        this.personSuccinctBitVectorLBSTango = null
    }

    /**
     * 地名辞書を読むか（IME が設定 mozc_ut_places から入れる）。地名辞書はラティスには入らず、予測の地名候補
     * （getMozcUTPlace、同じ設定でだけ呼ばれる）でしか使わない。既定 true（テスト・他の呼び出し元は従来どおり）。lean-1211
     */
    @Volatile
    var placesDictionaryWanted: Boolean = true

    /** [placesDictionaryWanted] に合わせて地名辞書を読む・手放す（設定が変わったとき、IO スレッドで）。 */
    fun syncPlacesDictionary() {
        val reader = dictionaryBinaryReader ?: return
        if (!isInitialOptionalDictionaryStateLoaded()) return
        val want = placesDictionaryWanted
        val loaded = placesYomiTrie != null
        if (want && !loaded) {
            val data = loadOptionalTripleDictionary(reader, DictionaryCategory.PLACES)
            synchronized(this) { if (placesDictionaryWanted) assignPlacesDictionary(data) }
        } else if (!want && loaded) {
            synchronized(this) { assignPlacesDictionary(null) }
        }
    }

    fun releasePlacesDictionary() {
        this.placesTangoTrie = null
        this.placesYomiTrie = null
        this.placesTokenArray = null
        this.placesSuccinctBitVectorLBSYomi = null
        this.placesSuccinctBitVectorIsLeaf = null
        this.placesSuccinctBitVectorTokenArray = null
        this.placesSuccinctBitVectorLBSTango = null
    }

    fun releaseWikiDictionary() {
        this.wikiTangoTrie = null
        this.wikiYomiTrie = null
        this.wikiTokenArray = null
        this.wikiSuccinctBitVectorLBSYomi = null
        this.wikiSuccinctBitVectorIsLeaf = null
        this.wikiSuccinctBitVectorTokenArray = null
        this.wikiSuccinctBitVectorLBSTango = null
    }

    fun releaseNeologdDictionary() {
        this.neologdTangoTrie = null
        this.neologdYomiTrie = null
        this.neologdTokenArray = null
        this.neologdSuccinctBitVectorLBSYomi = null
        this.neologdSuccinctBitVectorIsLeaf = null
        this.neologdSuccinctBitVectorTokenArray = null
        this.neologdSuccinctBitVectorLBSTango = null
    }

    fun releaseWebDictionary() {
        this.webTangoTrie = null
        this.webYomiTrie = null
        this.webTokenArray = null
        this.webSuccinctBitVectorLBSYomi = null
        this.webSuccinctBitVectorIsLeaf = null
        this.webSuccinctBitVectorTokenArray = null
        this.webSuccinctBitVectorLBSTango = null
    }

    suspend fun getCandidatesOriginalWithBunsetsu(
        input: String,
        n: Int,
        mozcUtPersonName: Boolean?,
        mozcUTPlaces: Boolean?,
        mozcUTWiki: Boolean?,
        mozcUTNeologd: Boolean?,
        mozcUTWeb: Boolean?,
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        beamWidth: Int = 20,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()

        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            wikiYomiTrie = wikiYomiTrie,
            wikiTangoTrie = wikiTangoTrie,
            wikiTokenArray = wikiTokenArray,
            succinctBitVectorLBSWikiYomi = wikiSuccinctBitVectorLBSYomi,
            succinctBitVectorWikiTangoLBS = wikiSuccinctBitVectorLBSTango,
            succinctBitVectorWikiTokenArray = wikiSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafWikiYomi = wikiSuccinctBitVectorIsLeaf,
            webYomiTrie = webYomiTrie,
            webTangoTrie = webTangoTrie,
            webTokenArray = webTokenArray,
            succinctBitVectorLBSwebYomi = webSuccinctBitVectorLBSYomi,
            succinctBitVectorwebTangoLBS = webSuccinctBitVectorLBSTango,
            succinctBitVectorwebTokenArray = webSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafwebYomi = webSuccinctBitVectorIsLeaf,
            personYomiTrie = personYomiTrie,
            personTangoTrie = personTangoTrie,
            personTokenArray = personTokenArray,
            succinctBitVectorLBSpersonYomi = personSuccinctBitVectorLBSYomi,
            succinctBitVectorpersonTangoLBS = personSuccinctBitVectorLBSTango,
            succinctBitVectorpersonTokenArray = personSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafpersonYomi = personSuccinctBitVectorIsLeaf,
            neologdYomiTrie = neologdYomiTrie,
            neologdTangoTrie = neologdTangoTrie,
            neologdTokenArray = neologdTokenArray,
            succinctBitVectorLBSneologdYomi = neologdSuccinctBitVectorLBSYomi,
            succinctBitVectorneologdTangoLBS = neologdSuccinctBitVectorLBSTango,
            succinctBitVectorneologdTokenArray = neologdSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafneologdYomi = neologdSuccinctBitVectorIsLeaf,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
        )

        val resultNBestFinalDeferred: BunsetsuCandidateResult = if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000
                    )
                ), splitPatterns = emptyList()
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStarWithBunsetsu(
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                candidateSegmentCollector = candidateSegmentCollector,
            )
        }
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = 17, // Using 17 for Kanji
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            val finalList =
                resultNBestFinalDeferred.candidates + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)

            val finalList = resultWithHankaku.candidates.sortedBy { it.score }

            // 3. Combine and return all generated candidates.
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultWithHankaku.splitPatterns,
                splitPatternByCandidateString = resultWithHankaku.splitPatternByCandidateString
            )
        }

        // かなそのまま・カタカナは絵文字・記号・単漢字より前、半角カタカナは一覧の最後（KanaCandidateOrder）。
        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            Candidate(input.hiraToKata(), 4, input.length.toUByte(), 6000),
        )
        val hankakuKana = listOf(
            Candidate(input.toHankakuKatakana(), 31, input.length.toUByte(), 6000)
        )

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        Timber.d("Candidate Symbols: ${symbolListDeferred.map { it.string }}")

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val symbolCommonPrefixDeferredHalfWidth =
            if (predictionConfig.showSymbolCandidates && input.all { !it.isLetterOrDigit() && !it.isWhitespace() }) listOf(input.convertFullWidthToHalfWidth())
            else emptyList()

        val symbolHalfWidthListDeferred =
            if (symbolCommonPrefixDeferredHalfWidth.isEmpty()) emptyList() else deferredFromDictionary(
                commonPrefixListString = symbolCommonPrefixDeferredHalfWidth,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                tangoTrie = symbolTangoTrie,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
                type = 21
            )

        val englishDeferred = if (input.isAllEnglishLetters()) {
            getEnglishCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else if (input.isAllFullWidthAscii()) {
            getEnglishCandidates(
                input = input.toHankakuAlphabet(),
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else {
            emptyList()
        }

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        if (input.length == 1) {
            val finalList =
                resultNBestFinalDeferred.candidates.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + emojiListDeferred + emoticonListDeferred + symbolListDeferred + symbolHalfWidthListDeferred + singleKanjiListDeferred + hankakuKana
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
            )
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = systemYomiPartCandidates(input)

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val numbersDeferred = deferNumberCandidatesBelowWords(
            numbers = generateNumberCandidates(
                input = input,
                showSymbolCandidates = predictionConfig.showSymbolCandidates,
            ),
            input = input,
            words = resultNBestFinalDeferred.candidates,
        )

        val mozcUTPersonNames =
            if (mozcUtPersonName == true) getMozcUTPersonNames(input, predictionConfig) else emptyList()
        val mozcUTPlacesList =
            if (mozcUTPlaces == true) getMozcUTPlace(input, predictionConfig) else emptyList()
        val mozcUTWikiList =
            if (mozcUTWiki == true) getMozcUTWiki(input, predictionConfig) else emptyList()
        val mozcUTNeologdList =
            if (mozcUTNeologd == true) getMozcUTNeologd(input, predictionConfig) else emptyList()
        val mozcUTWebList =
            if (mozcUTWeb == true) getMozcUTWeb(input, predictionConfig) else emptyList()

        val resultList =
            resultNBestFinalDeferred.candidates + readingCorrectionListDeferred + predictiveSearchResult + mozcUTPersonNames + mozcUTPlacesList + mozcUTWikiList + mozcUTNeologdList + mozcUTWebList + numbersDeferred

        val systemNgramMatchedCandidates = resultNBestFinalDeferred.systemNgramMatchedCandidates
        val resultListFinal =
            resultList.sortedWith(
                compareByDescending<Candidate> { it.string in systemNgramMatchedCandidates }
                    .thenBy { it.score }
                    .thenBy { it.string },
            ).let { KanaCandidateOrder.ensureKanaNearTop(it, input) } + deferredEnglishReadingCandidates(input, resultList) + symbolHalfWidthListDeferred + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + yomiPartListDeferred + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + singleKanjiListDeferred + hankakuKana

        return BunsetsuCandidateResult(
            candidates = resultListFinal,
            splitPatterns = resultNBestFinalDeferred.splitPatterns,
            splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString,
            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
        )

    }

    suspend fun getCandidatesWithBunsetsuSeparation(
        input: String,
        n: Int,
        mozcUtPersonName: Boolean?,
        mozcUTPlaces: Boolean?,
        mozcUTWiki: Boolean?,
        mozcUTNeologd: Boolean?,
        mozcUTWeb: Boolean?,
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        beamWidth: Int = 20,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()

        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            wikiYomiTrie = wikiYomiTrie,
            wikiTangoTrie = wikiTangoTrie,
            wikiTokenArray = wikiTokenArray,
            succinctBitVectorLBSWikiYomi = wikiSuccinctBitVectorLBSYomi,
            succinctBitVectorWikiTangoLBS = wikiSuccinctBitVectorLBSTango,
            succinctBitVectorWikiTokenArray = wikiSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafWikiYomi = wikiSuccinctBitVectorIsLeaf,
            webYomiTrie = webYomiTrie,
            webTangoTrie = webTangoTrie,
            webTokenArray = webTokenArray,
            succinctBitVectorLBSwebYomi = webSuccinctBitVectorLBSYomi,
            succinctBitVectorwebTangoLBS = webSuccinctBitVectorLBSTango,
            succinctBitVectorwebTokenArray = webSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafwebYomi = webSuccinctBitVectorIsLeaf,
            personYomiTrie = personYomiTrie,
            personTangoTrie = personTangoTrie,
            personTokenArray = personTokenArray,
            succinctBitVectorLBSpersonYomi = personSuccinctBitVectorLBSYomi,
            succinctBitVectorpersonTangoLBS = personSuccinctBitVectorLBSTango,
            succinctBitVectorpersonTokenArray = personSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafpersonYomi = personSuccinctBitVectorIsLeaf,
            neologdYomiTrie = neologdYomiTrie,
            neologdTangoTrie = neologdTangoTrie,
            neologdTokenArray = neologdTokenArray,
            succinctBitVectorLBSneologdYomi = neologdSuccinctBitVectorLBSYomi,
            succinctBitVectorneologdTangoLBS = neologdSuccinctBitVectorLBSTango,
            succinctBitVectorneologdTokenArray = neologdSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafneologdYomi = neologdSuccinctBitVectorIsLeaf,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
        )

        val resultNBestFinalDeferred: BunsetsuCandidateResult = if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000
                    )
                ), splitPatterns = emptyList()
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStarWithBunsetsu(
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                candidateSegmentCollector = candidateSegmentCollector,
            )
        }
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = 17, // Using 17 for Kanji
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            val finalList =
                resultNBestFinalDeferred.candidates + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates

            // 3. Combine and return all generated candidates.
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)
            val finalList = resultWithHankaku.candidates.sortedBy { it.score }

            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultWithHankaku.splitPatterns,
                splitPatternByCandidateString = resultWithHankaku.splitPatternByCandidateString
            )
        }

        // かなそのまま・カタカナは絵文字・記号・単漢字より前、半角カタカナは一覧の最後（KanaCandidateOrder）。
        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            Candidate(input.hiraToKata(), 4, input.length.toUByte(), 6000),
        )
        val hankakuKana = listOf(
            Candidate(input.toHankakuKatakana(), 31, input.length.toUByte(), 6000)
        )

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val englishDeferred = if (input.isAllEnglishLetters()) {
            getEnglishCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else if (input.isAllFullWidthAscii()) {
            getEnglishCandidates(
                input = input.toHankakuAlphabet(),
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else {
            emptyList()
        }

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        if (input.length == 1) {
            val finalListOneLetter =
                resultNBestFinalDeferred.candidates.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + singleKanjiListDeferred + hankakuKana
            return BunsetsuCandidateResult(
                candidates = finalListOneLetter,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
            )
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val predictiveSearchResult: List<Candidate> =
            buildPredictiveCandidatesIncludingSystemUser(input, predictionConfig)

        val yomiPartListDeferred: List<Candidate> = systemYomiPartCandidates(input)

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val numbersDeferred = deferNumberCandidatesBelowWords(
            numbers = generateNumberCandidates(
                input = input,
                showSymbolCandidates = predictionConfig.showSymbolCandidates,
            ),
            input = input,
            words = resultNBestFinalDeferred.candidates,
        )

        val mozcUTPersonNames =
            if (mozcUtPersonName == true) getMozcUTPersonNames(input, predictionConfig) else emptyList()
        val mozcUTPlacesList =
            if (mozcUTPlaces == true) getMozcUTPlace(input, predictionConfig) else emptyList()
        val mozcUTWikiList =
            if (mozcUTWiki == true) getMozcUTWiki(input, predictionConfig) else emptyList()
        val mozcUTNeologdList =
            if (mozcUTNeologd == true) getMozcUTNeologd(input, predictionConfig) else emptyList()
        val mozcUTWebList =
            if (mozcUTWeb == true) getMozcUTWeb(input, predictionConfig) else emptyList()

        val resultList =
            resultNBestFinalDeferred.candidates + readingCorrectionListDeferred + predictiveSearchResult + mozcUTPersonNames + mozcUTPlacesList + mozcUTWikiList + mozcUTNeologdList + mozcUTWebList + numbersDeferred

        val systemNgramMatchedCandidates = resultNBestFinalDeferred.systemNgramMatchedCandidates
        val resultListFinal = resultList.sortedWith(
            compareByDescending<Candidate> { it.string in systemNgramMatchedCandidates }
                .thenBy { it.score }
                .thenBy { it.string },
        )

        val finalList =
            KanaCandidateOrder.ensureKanaNearTop(resultListFinal, input) + deferredEnglishReadingCandidates(input, resultList) + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + yomiPartListDeferred + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + singleKanjiListDeferred + hankakuKana

        return BunsetsuCandidateResult(
            candidates = finalList,
            splitPatterns = resultNBestFinalDeferred.splitPatterns,
            splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString,
            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
        )

    }

    suspend fun getCandidatesWithoutPredictionWithBunsetsu(
        input: String,
        n: Int,
        mozcUtPersonName: Boolean?,
        mozcUTPlaces: Boolean?,
        mozcUTWiki: Boolean?,
        mozcUTNeologd: Boolean?,
        mozcUTWeb: Boolean?,
        userDictionaryRepository: UserDictionaryRepository,
        learnRepository: LearnRepository?,
        beamWidth: Int = 20,
        predictionConfig: PredictionConfig = PredictionConfig(),
        candidateSegmentCollector: MutableMap<String, List<CandidateConversionSegment>>? = null,
    ): BunsetsuCandidateResult {
        val conversionContext = currentCoroutineContext()

        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            wikiYomiTrie = wikiYomiTrie,
            wikiTangoTrie = wikiTangoTrie,
            wikiTokenArray = wikiTokenArray,
            succinctBitVectorLBSWikiYomi = wikiSuccinctBitVectorLBSYomi,
            succinctBitVectorWikiTangoLBS = wikiSuccinctBitVectorLBSTango,
            succinctBitVectorWikiTokenArray = wikiSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafWikiYomi = wikiSuccinctBitVectorIsLeaf,
            webYomiTrie = webYomiTrie,
            webTangoTrie = webTangoTrie,
            webTokenArray = webTokenArray,
            succinctBitVectorLBSwebYomi = webSuccinctBitVectorLBSYomi,
            succinctBitVectorwebTangoLBS = webSuccinctBitVectorLBSTango,
            succinctBitVectorwebTokenArray = webSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafwebYomi = webSuccinctBitVectorIsLeaf,
            personYomiTrie = personYomiTrie,
            personTangoTrie = personTangoTrie,
            personTokenArray = personTokenArray,
            succinctBitVectorLBSpersonYomi = personSuccinctBitVectorLBSYomi,
            succinctBitVectorpersonTangoLBS = personSuccinctBitVectorLBSTango,
            succinctBitVectorpersonTokenArray = personSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafpersonYomi = personSuccinctBitVectorIsLeaf,
            neologdYomiTrie = neologdYomiTrie,
            neologdTangoTrie = neologdTangoTrie,
            neologdTokenArray = neologdTokenArray,
            succinctBitVectorLBSneologdYomi = neologdSuccinctBitVectorLBSYomi,
            succinctBitVectorneologdTangoLBS = neologdSuccinctBitVectorLBSTango,
            succinctBitVectorneologdTokenArray = neologdSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafneologdYomi = neologdSuccinctBitVectorIsLeaf,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
        )

        val resultNBestFinalDeferred: BunsetsuCandidateResult = if (graph.isEmpty()) {
            BunsetsuCandidateResult(
                candidates = listOf(
                    Candidate(
                        string = input,
                        type = (1).toByte(),
                        length = input.length.toUByte(),
                        score = 4000
                    )
                ), splitPatterns = emptyList()
            )
        } else {
            val connectionMatrix = connectionMatrixSnapshot()
            findPath.backwardAStarWithBunsetsu(
                graph = graph,
                length = input.length,
                connectionMatrix = connectionMatrix.costTable,
                n = n,
                beamWidth = beamWidth,
                cancellationCheck = { conversionContext.ensureActive() },
                candidateSegmentCollector = candidateSegmentCollector,
            )
        }
        conversionContext.ensureActive()

        if (input.isDigitsOnly()) {
            // 1. Generate full-width, time, and date candidates as before.
            val fullWidth = Candidate(
                string = input.toFullWidthDigitsEfficient(),
                type = 22,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )
            val halfWidth = Candidate(
                string = input.convertFullWidthToHalfWidth(),
                type = 31,
                length = input.length.toUByte(),
                score = 8000,
                leftId = 2040,
                rightId = 2040
            )

            // 2. Correctly generate number-to-Kanji/comma candidates.
            val numberValue = input.toLongOrNull() // Safely convert the digit string to a number.
            val numberCandidates = if (numberValue != null) {
                buildList {
                    // Full Kanji style (e.g., 百二十三)
                    add(
                        Candidate(
                            string = numberValue.toKanji(),
                            type = 17, // Using 17 for Kanji
                            score = 2000,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Comma-separated style (e.g., 1,234)
                    add(
                        Candidate(
                            string = input.addCommasToNumber(),
                            type = 19,
                            score = 8001,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Original number string itself (e.g., 123)
                    add(
                        Candidate(
                            string = input,
                            type = 18,
                            score = 8002,
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                    // Mixed Kanji style (e.g., 12万3456)
                    add(
                        Candidate(
                            string = numberValue.convertToKanjiNotation(),
                            type = 23, // Using a different type for this style
                            score = 7900, // Lower score for the mixed style
                            length = input.length.toUByte(),
                            leftId = 2040,
                            rightId = 2040
                        )
                    )
                }
            } else {
                emptyList()
            }

            val superscriptCandidate = Candidate(
                string = input.toSuperscriptDigits(),
                type = 21,
                score = 8000,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val subscriptCandidate = Candidate(
                string = input.toSubscriptDigits(),
                type = 20,
                score = 8001,
                length = input.length.toUByte(),
                leftId = 2040,
                rightId = 2040
            )

            val valueBasedCandidates = if (predictionConfig.showSymbolCandidates && numberValue != null) {
                createValueBasedSymbolCandidates(numberValue, input.length.toUByte())
            } else {
                emptyList()
            }

            val finalList =
                resultNBestFinalDeferred.candidates + fullWidth + halfWidth + numberCandidates + superscriptCandidate + subscriptCandidate + valueBasedCandidates
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
            )
        }

        if (input.containsDigit() && input.containsFullWidthNumber()) {
            val resultWithHankaku = addHalfWidthCandidates(resultNBestFinalDeferred)

            val finalList = resultWithHankaku.candidates.sortedBy { it.score }

            // 3. Combine and return all generated candidates.
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultWithHankaku.splitPatterns,
                splitPatternByCandidateString = resultWithHankaku.splitPatternByCandidateString
            )
        }

        // かなそのまま・カタカナは絵文字・記号・単漢字より前、半角カタカナは一覧の最後（KanaCandidateOrder）。
        val hirakanaAndKana = listOf(
            Candidate(input, 3, input.length.toUByte(), 6000),
            Candidate(input.hiraToKata(), 4, input.length.toUByte(), 6000),
        )
        val hankakuKana = listOf(
            Candidate(input.toHankakuKatakana(), 31, input.length.toUByte(), 6000)
        )

        val emojiCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emojiYomiTrie,
            succinctBitVector = emojiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmojiCandidates,
        )

        val emoticonCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = emoticonYomiTrie,
            succinctBitVector = emoticonSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showEmoticonCandidates,
        )

        val symbolCommonPrefixDeferred = deferredPredictionEmojiSymbols(
            input = input,
            yomiTrie = symbolYomiTrie,
            succinctBitVector = symbolSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
            enabled = predictionConfig.showSymbolCandidates,
        )

        val emojiListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emojiCommonPrefixDeferred,
            yomiTrie = emojiYomiTrie,
            tokenArray = emojiTokenArray,
            tangoTrie = emojiTangoTrie,
            succinctBitVectorLBSYomi = emojiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emojiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emojiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emojiSuccinctBitVectorTangoLBS,
            type = 11,
            predictionConfig = predictionConfig,
        )

        val emoticonListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = emoticonCommonPrefixDeferred,
            yomiTrie = emoticonYomiTrie,
            tokenArray = emoticonTokenArray,
            tangoTrie = emoticonTangoTrie,
            succinctBitVectorLBSYomi = emoticonSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = emoticonSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = emoticonSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = emoticonSuccinctBitVectorTangoLBS,
            type = 12,
            predictionConfig = predictionConfig,
        )

        val symbolListDeferred = deferredFromDictionarySymbols(
            input = input,
            commonPrefixListString = symbolCommonPrefixDeferred,
            yomiTrie = symbolYomiTrie,
            tokenArray = symbolTokenArray,
            tangoTrie = symbolTangoTrie,
            succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
            type = 13,
            predictionConfig = predictionConfig,
        )

        val singleKanjiListDeferred = deferredFromDictionarySingleKanji(
            input = input,
            yomiTrie = singleKanjiYomiTrie,
            tokenArray = singleKanjiTokenArray,
            tangoTrie = singleKanjiTangoTrie,
            succinctBitVectorLBSYomi = singleKanjiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = singleKanjiSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = singleKanjiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = singleKanjiSuccinctBitVectorTangoLBS,
            type = 7
        )

        val symbolCommonPrefixDeferredHalfWidth =
            if (predictionConfig.showSymbolCandidates && input.all { !it.isLetterOrDigit() && !it.isWhitespace() }) listOf(input.convertFullWidthToHalfWidth())
            else emptyList()

        val symbolHalfWidthListDeferred =
            if (symbolCommonPrefixDeferredHalfWidth.isEmpty()) emptyList() else deferredFromDictionary(
                commonPrefixListString = symbolCommonPrefixDeferredHalfWidth,
                yomiTrie = symbolYomiTrie,
                tokenArray = symbolTokenArray,
                tangoTrie = symbolTangoTrie,
                succinctBitVectorLBSYomi = symbolSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = symbolSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = symbolSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = symbolSuccinctBitVectorTangoLBS,
                type = 21
            )

        val englishDeferred = if (input.isAllEnglishLetters()) {
            getEnglishCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else if (input.isAllFullWidthAscii()) {
            getEnglishCandidates(
                input = input.toHankakuAlphabet(),
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else {
            emptyList()
        }

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        if (input.length == 1) {
            val finalList =
                resultNBestFinalDeferred.candidates.sortedBy { it.score } + (englishDeferred + englishZenkaku).sortedBy { it.score } + hirakanaAndKana + emojiListDeferred + emoticonListDeferred + symbolListDeferred + symbolHalfWidthListDeferred + singleKanjiListDeferred + hankakuKana
            return BunsetsuCandidateResult(
                candidates = finalList,
                splitPatterns = resultNBestFinalDeferred.splitPatterns,
                splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString
            )
        }

        val readingCorrectionCommonPrefixDeferred = if (readingCorrectionDictionaryEnabled && predictionConfig.japanesePredictionEnabled && predictionConfig.readingCorrectionEnabled) {
            deferredPrediction(
                input = input,
                yomiTrie = readingCorrectionYomiTrie,
                succinctBitVector = readingCorrectionSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
        } else {
            emptyList()
        }

        val yomiPartListDeferred: List<Candidate> = systemYomiPartCandidates(input)

        val readingCorrectionListDeferred: List<Candidate> =
            readingCorrectionCommonPrefixDeferred.flatMap { yomi ->
                val termId = readingCorrectionYomiTrie.getTermIdShortArray(
                    readingCorrectionYomiTrie.getNodeIndex(
                        yomi, readingCorrectionSuccinctBitVectorLBSYomi
                    ), readingCorrectionSuccinctBitVectorIsLeafYomi
                )
                readingCorrectionTokenArray.getListDictionaryByYomiTermIdShortArray(
                    termId, readingCorrectionSuccinctBitVectorTokenArray
                ).map {
                    Candidate(
                        string = when (it.nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> readingCorrectionTangoTrie.getLetterShortArray(
                                it.nodeId, readingCorrectionSuccinctBitVectorTangoLBS
                            )
                        },
                        type = 15,
                        length = yomi.length.toUByte(),
                        score = if (yomi.length == input.length) {
                            it.wordCost.toInt() + 4000
                        } else {
                            it.wordCost.toInt() + predictionConfig.completionPenalty(
                                input.length,
                                yomi.length,
                                penaltyPerCharacter = 8_000,
                                longInputFlatPenalty = null,
                            )
                        },
                        leftId = readingCorrectionTokenArray.leftIds[it.posTableIndex.toInt()],
                        rightId = readingCorrectionTokenArray.rightIds[it.posTableIndex.toInt()]
                    )
                }
            }

        val numbersDeferred = deferNumberCandidatesBelowWords(
            numbers = generateNumberCandidates(
                input = input,
                showSymbolCandidates = predictionConfig.showSymbolCandidates,
            ),
            input = input,
            words = resultNBestFinalDeferred.candidates,
        )

        val mozcUTPersonNames =
            if (mozcUtPersonName == true) getMozcUTPersonNames(input, predictionConfig) else emptyList()
        val mozcUTPlacesList =
            if (mozcUTPlaces == true) getMozcUTPlace(input, predictionConfig) else emptyList()
        val mozcUTWikiList =
            if (mozcUTWiki == true) getMozcUTWiki(input, predictionConfig) else emptyList()
        val mozcUTNeologdList =
            if (mozcUTNeologd == true) getMozcUTNeologd(input, predictionConfig) else emptyList()
        val mozcUTWebList =
            if (mozcUTWeb == true) getMozcUTWeb(input, predictionConfig) else emptyList()

        val resultList =
            resultNBestFinalDeferred.candidates + readingCorrectionListDeferred + mozcUTPersonNames + mozcUTPlacesList + mozcUTWikiList + mozcUTNeologdList + mozcUTWebList + numbersDeferred

        val systemNgramMatchedCandidates = resultNBestFinalDeferred.systemNgramMatchedCandidates
        val resultListFinal =
            resultList.sortedWith(
                compareByDescending<Candidate> { it.string in systemNgramMatchedCandidates }
                    .thenBy { it.score }
                    .thenBy { it.string },
            ).let { KanaCandidateOrder.ensureKanaNearTop(it, input) } + deferredEnglishReadingCandidates(input, resultList) + (englishDeferred + englishZenkaku).sortedBy { it.score } + symbolHalfWidthListDeferred + hirakanaAndKana + yomiPartListDeferred + (emojiListDeferred + emoticonListDeferred).sortedBy { it.score } + symbolListDeferred + singleKanjiListDeferred + hankakuKana

        return BunsetsuCandidateResult(
            candidates = resultListFinal,
            splitPatterns = resultNBestFinalDeferred.splitPatterns,
            splitPatternByCandidateString = resultNBestFinalDeferred.splitPatternByCandidateString,
            systemNgramMatchedCandidates = systemNgramMatchedCandidates,
        )

    }

    private fun getEnglishCandidates(
        input: String,
        enablePrediction: Boolean,
    ): List<Candidate> = englishEngine.getCandidates(
        input = input,
        enablePrediction = enablePrediction,
    )

    /**
     * 読み [input] 全体にちょうど当たる辞書の語（システム辞書・補い・ユーザー辞書・学習・数詞など、ラティスの 0..input.length の
     * ノード）の表記を単語コストの安い順に（重複なし）。N-best・候補プールの上限や経路コストで落ちた語もそのまま返す。
     * 文節チップの候補の後ろに足す用（docs/CHIP_BAR.md「2026-12-14 辞書の全部」）。並べ替え・変換結果は変えない。
     */
    suspend fun exactReadingSurfaces(
        input: String,
        userDictionaryRepository: UserDictionaryRepository?,
        learnRepository: LearnRepository?,
        beamWidth: Int = 20,
    ): List<Pair<String, Int>> {
        if (input.isEmpty()) return emptyList()
        val graph = graphBuilder.constructGraph(
            input,
            systemYomiTrie,
            systemTangoTrie,
            systemTokenArray,
            succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
            succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = learnRepository,
            wikiYomiTrie = wikiYomiTrie,
            wikiTangoTrie = wikiTangoTrie,
            wikiTokenArray = wikiTokenArray,
            succinctBitVectorLBSWikiYomi = wikiSuccinctBitVectorLBSYomi,
            succinctBitVectorWikiTangoLBS = wikiSuccinctBitVectorLBSTango,
            succinctBitVectorWikiTokenArray = wikiSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafWikiYomi = wikiSuccinctBitVectorIsLeaf,
            webYomiTrie = webYomiTrie,
            webTangoTrie = webTangoTrie,
            webTokenArray = webTokenArray,
            succinctBitVectorLBSwebYomi = webSuccinctBitVectorLBSYomi,
            succinctBitVectorwebTangoLBS = webSuccinctBitVectorLBSTango,
            succinctBitVectorwebTokenArray = webSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafwebYomi = webSuccinctBitVectorIsLeaf,
            personYomiTrie = personYomiTrie,
            personTangoTrie = personTangoTrie,
            personTokenArray = personTokenArray,
            succinctBitVectorLBSpersonYomi = personSuccinctBitVectorLBSYomi,
            succinctBitVectorpersonTangoLBS = personSuccinctBitVectorLBSTango,
            succinctBitVectorpersonTokenArray = personSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafpersonYomi = personSuccinctBitVectorIsLeaf,
            neologdYomiTrie = neologdYomiTrie,
            neologdTangoTrie = neologdTangoTrie,
            neologdTokenArray = neologdTokenArray,
            succinctBitVectorLBSneologdYomi = neologdSuccinctBitVectorLBSYomi,
            succinctBitVectorneologdTangoLBS = neologdSuccinctBitVectorLBSTango,
            succinctBitVectorneologdTokenArray = neologdSuccinctBitVectorTokenArray,
            succinctBitVectorIsLeafneologdYomi = neologdSuccinctBitVectorIsLeaf,
            graphNodeDedupMode = graphNodeDedupModeForCurrentDictionary(),
            mozcNodeAttributeTable = mozcNodeAttributeTableForCurrentDictionary(),
            beamWidth = beamWidth,
        )
        val best = LinkedHashMap<String, Int>()
        for (node in graph[input.length].orEmpty()) {
            if (node.sPos != 0 || node.len.toInt() != input.length || node.tango.isEmpty()) continue
            val prev = best[node.tango]
            if (prev == null || node.score < prev) best[node.tango] = node.score
        }
        return best.entries.sortedBy { it.value }.map { it.key to it.value }
    }

    fun getCandidatesEnglishKana(
        input: String,
        predictionConfig: PredictionConfig = PredictionConfig(),
    ): List<Candidate> {
        val inputToEnglish = input.replaceJapaneseCharactersForEnglish()
        val explicitDigitInput = input.takeIf { value ->
            value.isNotEmpty() && value.all { it in '0'..'9' || it in '０'..'９' }
        }
        val directJapaneseNumber = input.toNumber()
        val numberUnitCandidates = createCandidatesForJapaneseNumberWithUnit(input)
        val preferredNumberCandidate = when {
            numberUnitCandidates.isNotEmpty() -> numberUnitCandidates.first().string
            directJapaneseNumber != null -> directJapaneseNumber.second
            explicitDigitInput != null -> explicitDigitInput.convertFullWidthNumbersToHalfWidth()
            else -> null
        }
        val listJapaneseCandidates = buildList {
            add(Candidate(
                string = input, type = (1).toByte(), length = input.length.toUByte(), score = 3000
            ))
            add(Candidate(
                string = input.hiraToKata(),
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            add(Candidate(
                string = input.toHankakuKatakana(),
                type = (31).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            add(Candidate(
                string = inputToEnglish,
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            add(Candidate(
                string = inputToEnglish.replaceFirstChar { it.uppercaseChar() },
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            add(Candidate(
                string = inputToEnglish.uppercase(),
                type = (1).toByte(),
                length = input.length.toUByte(),
                score = 3000
            ))
            if (preferredNumberCandidate != null && preferredNumberCandidate != input) {
                add(Candidate(
                    string = preferredNumberCandidate,
                    type = (1).toByte(),
                    length = input.length.toUByte(),
                    score = 3000
                ))
            }
        }

        val digitCandidates = when {
            directJapaneseNumber != null -> createDigitCandidates(
                directJapaneseNumber.second, input.length.toUByte()
            )

            numberUnitCandidates.isNotEmpty() -> emptyList()
            explicitDigitInput != null -> createDigitCandidates(
                explicitDigitInput,
                input.length.toUByte(),
            )
            else -> emptyList()
        }

        val englishDeferred = if (input.isAllEnglishLetters()) {
            getEnglishCandidates(
                input = input,
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else if (input.isAllFullWidthAscii()) {
            getEnglishCandidates(
                input = input.toHankakuAlphabet(),
                enablePrediction = predictionConfig.englishPredictionEnabled,
            )
        } else {
            emptyList()
        }

        val englishZenkaku = if (input.isAllHalfWidthAscii()) {
            val fullWidthInput = input.toFullWidth()
            listOf(
                Candidate(
                    string = fullWidthInput.lowercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                ), Candidate(
                    string = fullWidthInput.uppercase(),
                    type = (30).toByte(),
                    length = input.length.toUByte(),
                    score = 30000
                )
            )
        } else {
            emptyList()
        }

        val numbersConverted =
            digitCandidates + numberUnitCandidates + (englishDeferred + englishZenkaku).sortedBy { it.score }
        return listJapaneseCandidates + numbersConverted
    }



    fun getSymbolEmojiCandidates(): List<Emoji> = emojiTokenArray.getNodeIds().map { nodeId ->
        emojiTangoTrie.getLetterShortArray(nodeId, emojiSuccinctBitVectorTangoLBS)
    }.distinct().map { symbol ->
        Emoji(
            symbol = symbol, category = categorizeEmoji(symbol)
        )
    }.sortByEmojiCategory()

    fun getSymbolEmoticonCandidates(): List<Emoticon> = emoticonTokenArray.getNodeIds().map {
        emoticonTangoTrie.getLetterShortArray(
            it, emoticonSuccinctBitVectorTangoLBS
        )
    }.distinct().map { symbol ->
        Emoticon(
            symbol = symbol, category = symbol.toEmoticonCategory()
        )
    }

    fun getSymbolCandidates(): List<Symbol> {
        // Generate the initial list of symbols
        val initialSymbols = symbolTokenArray.getNodeIds().map {
            if (it >= 0) {
                // Corrected: Restored the original 'symbolTangoTrie' variable name
                symbolTangoTrie.getLetterShortArray(
                    it, symbolSuccinctBitVectorTangoLBS
                )
            } else {
                ""
            }
        }.distinct().filterNot { it.isBlank() }

        val filteredSymbols = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            initialSymbols.filterNot { it.containsHentaigana() }
        } else {
            initialSymbols
        }

        return filteredSymbols.map { symbol ->
            Symbol(
                symbol = symbol, category = symbol.toSymbolCategory()
            )
        }
    }

    /**
     * 文字列に変体仮名が含まれているかを確認する拡張関数
     * 変体仮名のUnicode範囲: U+1B000..U+1B0FF
     */
    private fun String.containsHentaigana(): Boolean {
        return this.codePoints().anyMatch { codePoint ->
            codePoint in 0x1B000..0x1B0FF
        }
    }

    private fun deferredFromDictionarySymbols(
        input: String,
        commonPrefixListString: List<String>,
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        type: Byte,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        return commonPrefixListString.flatMap { yomi ->
            if (input.length > yomi.length) {
                return@flatMap emptyList<Candidate>()
            }
            val termIdArray = yomiTrie.getTermIdShortArray(
                yomiTrie.getNodeIndex(yomi, succinctBitVectorLBSYomi), succinctBitVectorIsLeafYomi
            )
            tokenArray.getListDictionaryByYomiTermIdShortArray(
                termIdArray, succinctBitVectorTokenArray
            ).map { entry ->
                Candidate(
                    string = when (entry.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> tangoTrie.getLetterShortArray(
                            entry.nodeId, succinctBitVectorTangoLBS
                        )
                    },
                    type = type,
                    length = yomi.length.toUByte(),
                    score = entry.wordCost.toInt() + predictionConfig.completionPenalty(
                        inputLength = input.length,
                        readingLength = yomi.length,
                        penaltyPerCharacter = 1_000,
                        longInputFlatPenalty = null,
                    ),
                    leftId = tokenArray.leftIds[entry.posTableIndex.toInt()],
                    rightId = tokenArray.rightIds[entry.posTableIndex.toInt()]
                )
            }
        }
    }

    private fun deferredFromMozcUTDictionary(
        input: String,
        commonPrefixListString: List<String>,
        yomiTrie: LOUDSWithTermId?,
        tokenArray: TokenArray?,
        tangoTrie: LOUDS?,
        succinctBitVectorLBSYomi: SuccinctBitVector?,
        succinctBitVectorIsLeafYomi: SuccinctBitVector?,
        succinctBitVectorTokenArray: SuccinctBitVector?,
        succinctBitVectorTangoLBS: SuccinctBitVector?,
        type: Byte,
        n: Int,
        predictionConfig: PredictionConfig,
    ): List<Candidate> = commonPrefixListString.flatMap { yomi ->
        if (yomiTrie == null) return emptyList()
        if (tokenArray == null) return emptyList()
        if (tangoTrie == null) return emptyList()
        if (succinctBitVectorLBSYomi == null) return emptyList()
        if (succinctBitVectorIsLeafYomi == null) return emptyList()
        if (succinctBitVectorTokenArray == null) return emptyList()
        if (succinctBitVectorTangoLBS == null) return emptyList()
        if (input.length > yomi.length) return emptyList()
        val termId = yomiTrie.getTermId(
            yomiTrie.getNodeIndex(
                yomi, succinctBitVectorLBSYomi
            ), succinctBitVectorIsLeafYomi
        )
        tokenArray.getListDictionaryByYomiTermId(
            termId, succinctBitVectorTokenArray
        ).map {
            Candidate(
                string = when (it.nodeId) {
                    -2 -> yomi
                    -1 -> yomi.hiraToKata()
                    else -> tangoTrie.getLetter(
                        it.nodeId, succinctBitVectorTangoLBS
                    )
                },
                type = type,
                length = yomi.length.toUByte(),
                score = it.wordCost.toInt() + predictionConfig.completionPenalty(
                    inputLength = input.length,
                    readingLength = yomi.length,
                    penaltyPerCharacter = 1_500,
                    longInputFlatPenalty = null,
                ),
                leftId = tokenArray.leftIds[it.posTableIndex.toInt()],
                rightId = tokenArray.rightIds[it.posTableIndex.toInt()]
            )
        }
    }.sortedBy { it.score }.take(n)

    private fun deferredFromDictionary(
        commonPrefixListString: List<String>,
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        type: Byte
    ): List<Candidate> = buildList {
        commonPrefixListString.forEach { yomi ->
            val termId = yomiTrie.getTermIdShortArray(
                yomiTrie.getNodeIndex(
                    yomi, succinctBitVectorLBSYomi
                ), succinctBitVectorIsLeafYomi
            )
            tokenArray.forEachDictionaryByYomiTermIdShortArray(
                termId, succinctBitVectorTokenArray
            ) { posTableIndex, wordCost, nodeId ->
                add(
                    Candidate(
                        string = when (nodeId) {
                            -2 -> yomi
                            -1 -> yomi.hiraToKata()
                            else -> tangoTrie.getLetterShortArray(
                                nodeId, succinctBitVectorTangoLBS
                            )
                        },
                        type = type,
                        length = yomi.length.toUByte(),
                        score = wordCost.toInt(),
                        leftId = tokenArray.leftIds[posTableIndex.toInt()],
                        rightId = tokenArray.rightIds[posTableIndex.toInt()]
                    )
                )
            }
        }
    }

    private fun deferredEnglishReadingCandidates(
        input: String,
        existingCandidates: Iterable<Candidate>,
    ): List<Candidate> {
        val dictionary = englishReadingDictionary ?: return emptyList()
        val nodeIndex = dictionary.yomiTrie.getNodeIndex(
            input,
            dictionary.succinctBitVectorLBSYomi,
        )
        if (nodeIndex <= 0) return emptyList()
        val termId = dictionary.yomiTrie.getTermIdShortArray(
            nodeIndex,
            dictionary.succinctBitVectorIsLeafYomi,
        )
        val existingStrings = existingCandidates.asSequence().map { it.string }.toMutableSet()
        return buildList {
            fun addCandidate(candidate: Candidate) {
                if (existingStrings.add(candidate.string)) add(candidate)
            }

            fun addEnglishCaseCandidates(candidate: Candidate) {
                addCandidate(candidate)
                if (candidate.string.none { it in 'A'..'Z' || it in 'a'..'z' }) return

                val lowercase = candidate.string.lowercase(Locale.ROOT)
                val capitalized = lowercase.replaceFirstChar { char ->
                    char.uppercase(Locale.ROOT)
                }
                val uppercase = lowercase.uppercase(Locale.ROOT)
                addCandidate(candidate.copy(string = lowercase))
                addCandidate(
                    candidate.copy(
                        string = capitalized,
                        score = candidate.score + ENGLISH_READING_CAPITALIZED_SCORE_OFFSET,
                    )
                )
                addCandidate(
                    candidate.copy(
                        string = uppercase,
                        score = candidate.score + ENGLISH_READING_UPPERCASE_SCORE_OFFSET,
                    )
                )
            }

            dictionary.tokenArray.forEachDictionaryByYomiTermIdShortArray(
                termId,
                dictionary.succinctBitVectorTokenArray,
            ) { posTableIndex, wordCost, nodeId ->
                val candidate = Candidate(
                    string = when (nodeId) {
                        -2 -> input
                        -1 -> input.hiraToKata()
                        else -> dictionary.tangoTrie.getLetterShortArray(
                            nodeId,
                            dictionary.succinctBitVectorTangoLBS,
                        )
                    },
                    type = 2,
                    length = input.length.toUByte(),
                    score = wordCost.toInt(),
                    leftId = dictionary.tokenArray.leftIds[posTableIndex.toInt()],
                    rightId = dictionary.tokenArray.rightIds[posTableIndex.toInt()],
                )
                addEnglishCaseCandidates(candidate)
            }
        }
    }

    private fun deferredFromDictionarySingleKanji(
        input: String,
        yomiTrie: LOUDSWithTermId,
        tokenArray: TokenArray,
        tangoTrie: LOUDS,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        type: Byte
    ): List<Candidate> {
        val termIdArray = yomiTrie.getTermIdShortArray(
            yomiTrie.getNodeIndex(input, succinctBitVectorLBSYomi), succinctBitVectorIsLeafYomi
        )
        return buildList {
            tokenArray.forEachDictionaryByYomiTermIdShortArray(
                termIdArray, succinctBitVectorTokenArray
            ) { posTableIndex, wordCost, nodeId ->
                add(
                    Candidate(
                        string = when (nodeId) {
                            -2 -> input
                            -1 -> input.hiraToKata()
                            else -> tangoTrie.getLetterShortArray(
                                nodeId, succinctBitVectorTangoLBS
                            )
                        },
                        type = type,
                        length = input.length.toUByte(),
                        score = wordCost.toInt(),
                        leftId = tokenArray.leftIds[posTableIndex.toInt()],
                        rightId = tokenArray.rightIds[posTableIndex.toInt()]
                    )
                )
            }
        }
    }

    private fun deferredPrediction(
        input: String,
        yomiTrie: LOUDSWithTermId,
        succinctBitVector: SuccinctBitVector,
        predictionConfig: PredictionConfig,
    ): List<String> {
        return yomiTrie.predictiveSearch(
            prefix = input, succinctBitVector = succinctBitVector
        ).filter { predictionConfig.acceptsJapaneseReading(input.length, it.length) }
    }

    /**
     * 入力の接頭辞と完全一致する読みの辞書候補（長い読みから）。辞書共通化後は主辞書（S9）から引く。
     * S9 未読み込みで端末辞書トライが渡されている場合（テスト・評価）だけ従来のトライ引きに落ちる。
     */
    private fun systemYomiPartCandidates(input: String): List<Candidate> {
        if (input.length > 16) return emptyList()
        if (S9DiffLexicon.isReady) {
            return (input.length downTo 1).flatMap { length ->
                val yomi = input.substring(0, length)
                S9DiffLexicon.entriesFor(yomi).map { entry ->
                    Candidate(
                        string = SystemDictionaryErrata.fix(entry.tango),
                        type = if (length == input.length) 2 else 5,
                        length = length.toUByte(),
                        score = entry.cost,
                        leftId = entry.l,
                        rightId = entry.r,
                    )
                }
            }
        }
        val yomiPart = systemYomiTrie.commonPrefixSearch(
            str = input, succinctBitVector = systemSuccinctBitVectorLBSYomi,
        ).asReversed()
        return yomiPart.flatMap { yomi ->
            val termId = systemYomiTrie.getTermId(
                systemYomiTrie.getNodeIndex(yomi, systemSuccinctBitVectorLBSYomi),
                systemSuccinctBitVectorIsLeafYomi,
            )
            systemTokenArray.getListDictionaryByYomiTermId(
                termId, succinctBitVector = systemSuccinctBitVectorTokenArray,
            ).map {
                Candidate(
                    string = when (it.nodeId) {
                        -2 -> yomi
                        -1 -> yomi.hiraToKata()
                        else -> SystemDictionaryErrata.fix(
                            systemTangoTrie.getLetter(it.nodeId, systemSuccinctBitVectorTangoLBS),
                        )
                    },
                    type = if (yomi.length == input.length) 2 else 5,
                    length = yomi.length.toUByte(),
                    score = it.wordCost.toInt(),
                    leftId = systemTokenArray.leftIds[it.posTableIndex.toInt()],
                    rightId = systemTokenArray.rightIds[it.posTableIndex.toInt()],
                )
            }
        }
    }

    private fun buildPredictiveCandidatesIncludingSystemUser(
        input: String,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        val systemCandidates = if (!predictionConfig.systemDictionaryEnabled) {
            emptyList()
        } else if (S9DiffLexicon.isReady) {
            // 辞書共通化: 予測の前方一致も主辞書（S9）の読みソート表から引く。
            // 並び・上限は従来どおり呼び出し側（この関数の末尾）が決める。
            if (!predictionConfig.japanesePredictionEnabled ||
                input.length !in predictionConfig.normalizedMinimumInputLength..PredictionConfig.MAX_PREDICTION_INPUT_LENGTH
            ) {
                emptyList()
            } else {
                S9DiffLexicon.prefixEntries(
                    prefix = input,
                    maxReadingLength = input.length + predictionConfig.normalizedLookaheadCharacterCount,
                ).filter { (yomi, _) ->
                    predictionConfig.acceptsJapaneseReading(input.length, yomi.length)
                }.map { (yomi, entry) ->
                    Candidate(
                        string = SystemDictionaryErrata.fix(entry.tango),
                        type = 9,
                        length = yomi.length.toUByte(),
                        score = entry.cost + predictionConfig.completionPenalty(
                            inputLength = input.length,
                            readingLength = yomi.length,
                        ),
                        leftId = entry.l,
                        rightId = entry.r,
                    )
                }
            }
        } else {
            val systemPredictiveYomi = deferredPrediction(
                input = input,
                yomiTrie = systemYomiTrie,
                succinctBitVector = systemSuccinctBitVectorLBSYomi,
                predictionConfig = predictionConfig,
            )
            buildPredictiveCandidatesFromDictionary(
                input = input,
                yomiList = systemPredictiveYomi,
                yomiTrie = systemYomiTrie,
                tangoTrie = systemTangoTrie,
                tokenArray = systemTokenArray,
                succinctBitVectorLBSYomi = systemSuccinctBitVectorLBSYomi,
                succinctBitVectorIsLeafYomi = systemSuccinctBitVectorIsLeafYomi,
                succinctBitVectorTokenArray = systemSuccinctBitVectorTokenArray,
                succinctBitVectorTangoLBS = systemSuccinctBitVectorTangoLBS,
                predictionConfig = predictionConfig,
            )
        }

        val systemUserCandidates =
            if (predictionConfig.systemUserDictionaryEnabled && systemUserYomiTrie != null && systemUserTangoTrie != null && systemUserTokenArray != null && systemUserSuccinctBitVectorLBSYomi != null && systemUserSuccinctBitVectorIsLeaf != null && systemUserSuccinctBitVectorTokenArray != null && systemUserSuccinctBitVectorLBSTango != null) {
                val systemUserPredictiveYomi = deferredPrediction(
                    input = input,
                    yomiTrie = systemUserYomiTrie!!,
                    succinctBitVector = systemUserSuccinctBitVectorLBSYomi!!,
                    predictionConfig = predictionConfig,
                )
                buildPredictiveCandidatesFromDictionary(
                    input = input,
                    yomiList = systemUserPredictiveYomi,
                    yomiTrie = systemUserYomiTrie!!,
                    tangoTrie = systemUserTangoTrie!!,
                    tokenArray = systemUserTokenArray!!,
                    succinctBitVectorLBSYomi = systemUserSuccinctBitVectorLBSYomi!!,
                    succinctBitVectorIsLeafYomi = systemUserSuccinctBitVectorIsLeaf!!,
                    succinctBitVectorTokenArray = systemUserSuccinctBitVectorTokenArray!!,
                    succinctBitVectorTangoLBS = systemUserSuccinctBitVectorLBSTango!!,
                    predictionConfig = predictionConfig,
                )
            } else {
                emptyList()
            }

        return (systemCandidates + systemUserCandidates)
            .sortedBy { it.score }
            .take(predictionConfig.normalizedSystemCandidateLimit) + contextKatakanaCompletions(input, predictionConfig)
    }

    /**
     * 画面文脈のカタカナ語の前方一致（ぽりめたる → ポリメタルグレー、あーきてく → アーキテクチャ）。読み 3 字から、先読みの字数の上限なし
     * （画面に実在する語だけなので辞書の予測より強く出す）。期限は文脈と同じ（[ContextLexicon]）。
     */
    private fun contextKatakanaCompletions(input: String, predictionConfig: PredictionConfig): List<Candidate> {
        if (!predictionConfig.japanesePredictionEnabled || input.length < CONTEXT_COMPLETION_MIN_INPUT) return emptyList()
        val lex = ContextLexicon.current() ?: return emptyList()
        return lex.katakanaCompletions(input)
            .map { w ->
                Candidate(
                    string = w.surface,
                    type = 9,
                    length = w.reading.length.toUByte(),
                    score = CONTEXT_COMPLETION_COST + CONTEXT_COMPLETION_PER_CHAR * (w.reading.length - input.length) -
                        ContextLexicon.bonusOf(w.layers) / 2,
                    leftId = ContextLexicon.KATAKANA_NODE_POS,
                    rightId = ContextLexicon.KATAKANA_NODE_POS,
                )
            }
            .sortedBy { it.score }
            .take(CONTEXT_COMPLETION_LIMIT)
    }

    private fun buildPredictiveCandidatesFromDictionary(
        input: String,
        yomiList: List<String>,
        yomiTrie: LOUDSWithTermId,
        tangoTrie: LOUDS,
        tokenArray: TokenArray,
        succinctBitVectorLBSYomi: SuccinctBitVector,
        succinctBitVectorIsLeafYomi: SuccinctBitVector,
        succinctBitVectorTokenArray: SuccinctBitVector,
        succinctBitVectorTangoLBS: SuccinctBitVector,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        return buildList {
            yomiList.forEach { yomi ->
                if (yomi.length == input.length) return@forEach
                val nodeIndex =
                    yomiTrie.getNodeIndex(yomi, succinctBitVector = succinctBitVectorLBSYomi)
                if (nodeIndex <= 0) {
                    return@forEach
                }
                val termId = yomiTrie.getTermId(nodeIndex, succinctBitVectorIsLeafYomi)
                tokenArray.forEachDictionaryByYomiTermId(
                    termId,
                    succinctBitVector = succinctBitVectorTokenArray,
                ) { posTableIndex, wordCost, nodeId ->
                    val baseCost = wordCost.toInt()
                    val score = baseCost + predictionConfig.completionPenalty(
                        inputLength = input.length,
                        readingLength = yomi.length,
                    )
                    add(
                        Candidate(
                            string = when (nodeId) {
                                -2 -> yomi
                                -1 -> yomi.hiraToKata()
                                else -> tangoTrie.getLetter(nodeId, succinctBitVectorTangoLBS)
                            },
                            type = 9,
                            length = yomi.length.toUByte(),
                            score = score,
                            leftId = tokenArray.leftIds[posTableIndex.toInt()],
                            rightId = tokenArray.rightIds[posTableIndex.toInt()],
                        )
                    )
                }
            }
        }
    }

    private fun deferredPredictionEmojiSymbols(
        input: String,
        yomiTrie: LOUDSWithTermId,
        succinctBitVector: SuccinctBitVector,
        predictionConfig: PredictionConfig,
        enabled: Boolean,
    ): List<String> {
        if (!enabled) return emptyList()
        if (input.length > PredictionConfig.MAX_PREDICTION_INPUT_LENGTH) return emptyList()
        return yomiTrie.predictiveSearch(
            prefix = input, succinctBitVector = succinctBitVector
        ).filter {
            shouldIncludeSymbolEmojiReading(
                inputLength = input.length,
                readingLength = it.length,
                predictionConfig = predictionConfig,
            )
        }
    }

    private fun commonPrefixMozcUT(
        input: String,
        yomiTrie: LOUDSWithTermId?,
        succinctBitVector: SuccinctBitVector?,
        predictionConfig: PredictionConfig,
    ): List<String> {
        if (yomiTrie == null) return emptyList()
        if (succinctBitVector == null) return emptyList()
        if (!predictionConfig.japanesePredictionEnabled || !predictionConfig.externalMozcEnabled) return emptyList()
        if (input.length < predictionConfig.normalizedMinimumInputLength) return emptyList()
        return yomiTrie.predictiveSearch(
            prefix = input, succinctBitVector = succinctBitVector
        ).filter { predictionConfig.acceptsJapaneseReading(input.length, it.length) }.asReversed()
    }

    private fun commonPrefixMozcUTWeb(
        input: String,
        yomiTrie: LOUDSWithTermId?,
        succinctBitVector: SuccinctBitVector?,
        predictionConfig: PredictionConfig,
    ): List<String> {
        if (!predictionConfig.japanesePredictionEnabled || !predictionConfig.externalMozcEnabled) return emptyList()
        if (input.length < predictionConfig.normalizedMinimumInputLength) return emptyList()
        if (yomiTrie == null) return emptyList()
        if (succinctBitVector == null) return emptyList()
        return yomiTrie.predictiveSearch(
            prefix = input, succinctBitVector = succinctBitVector
        ).filter { predictionConfig.acceptsJapaneseReading(input.length, it.length) }.asReversed()
    }

    fun getMozcUTPersonNames(
        input: String,
        predictionConfig: PredictionConfig = PredictionConfig(),
    ): List<Candidate> {
        val commonPrefix = commonPrefixMozcUT(
            input = input,
            yomiTrie = personYomiTrie,
            succinctBitVector = personSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
        )
        return deferredFromMozcUTDictionary(
            input = input,
            commonPrefixListString = commonPrefix,
            yomiTrie = personYomiTrie,
            tokenArray = personTokenArray,
            tangoTrie = personTangoTrie,
            succinctBitVectorLBSYomi = personSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = personSuccinctBitVectorIsLeaf,
            succinctBitVectorTokenArray = personSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = personSuccinctBitVectorLBSTango,
            type = 23,
            n = 4,
            predictionConfig = predictionConfig,
        )
    }

    fun getMozcUTPlace(
        input: String,
        predictionConfig: PredictionConfig = PredictionConfig(),
    ): List<Candidate> {
        val commonPrefix = commonPrefixMozcUT(
            input = input,
            yomiTrie = placesYomiTrie,
            succinctBitVector = placesSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
        )
        return deferredFromMozcUTDictionary(
            input = input,
            commonPrefixListString = commonPrefix,
            yomiTrie = placesYomiTrie,
            tokenArray = placesTokenArray,
            tangoTrie = placesTangoTrie,
            succinctBitVectorLBSYomi = placesSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = placesSuccinctBitVectorIsLeaf,
            succinctBitVectorTokenArray = placesSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = placesSuccinctBitVectorLBSTango,
            type = 24,
            n = 4,
            predictionConfig = predictionConfig,
        )
    }

    private fun getMozcUTWiki(
        input: String,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        val commonPrefix = commonPrefixMozcUTWeb(
            input = input,
            yomiTrie = wikiYomiTrie,
            succinctBitVector = wikiSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
        )
        return deferredFromMozcUTDictionary(
            input = input,
            commonPrefixListString = commonPrefix,
            yomiTrie = wikiYomiTrie,
            tokenArray = wikiTokenArray,
            tangoTrie = wikiTangoTrie,
            succinctBitVectorLBSYomi = wikiSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = wikiSuccinctBitVectorIsLeaf,
            succinctBitVectorTokenArray = wikiSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = wikiSuccinctBitVectorLBSTango,
            type = 25,
            n = 4,
            predictionConfig = predictionConfig,
        )
    }

    private fun getMozcUTNeologd(
        input: String,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        val commonPrefix = commonPrefixMozcUTWeb(
            input = input,
            yomiTrie = neologdYomiTrie,
            succinctBitVector = neologdSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
        )
        return deferredFromMozcUTDictionary(
            input = input,
            commonPrefixListString = commonPrefix,
            yomiTrie = neologdYomiTrie,
            tokenArray = neologdTokenArray,
            tangoTrie = neologdTangoTrie,
            succinctBitVectorLBSYomi = neologdSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = neologdSuccinctBitVectorIsLeaf,
            succinctBitVectorTokenArray = neologdSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = neologdSuccinctBitVectorLBSTango,
            type = 26,
            n = 4,
            predictionConfig = predictionConfig,
        )
    }

    private fun getMozcUTWeb(
        input: String,
        predictionConfig: PredictionConfig,
    ): List<Candidate> {
        val commonPrefix = commonPrefixMozcUTWeb(
            input = input,
            yomiTrie = webYomiTrie,
            succinctBitVector = webSuccinctBitVectorLBSYomi,
            predictionConfig = predictionConfig,
        )
        return deferredFromMozcUTDictionary(
            input = input,
            commonPrefixListString = commonPrefix,
            yomiTrie = webYomiTrie,
            tokenArray = webTokenArray,
            tangoTrie = webTangoTrie,
            succinctBitVectorLBSYomi = webSuccinctBitVectorLBSYomi,
            succinctBitVectorIsLeafYomi = webSuccinctBitVectorIsLeaf,
            succinctBitVectorTokenArray = webSuccinctBitVectorTokenArray,
            succinctBitVectorTangoLBS = webSuccinctBitVectorLBSTango,
            type = 27,
            n = 4,
            predictionConfig = predictionConfig,
        )
    }


    /**
     * 点数表（[com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore]）用の主辞書の口（2026-12-17、辞書共通化で S9 辞書へ）:
     * 読みの前方一致ごとの語（表記は辞書そのまま、SystemDictionaryErrata は当てない = SystemDictionaryDumpTest と同じ）と接続コスト。
     */
    private fun nkScoreDict(): com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Dict {
        return object : com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Dict {
            override fun prefixEntries(s: String, from: Int, maxLen: Int): Array<List<com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Mz>?> {
                val out = arrayOfNulls<List<com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Mz>>(maxLen + 1)
                if (S9DiffLexicon.isReady) {
                    // 辞書共通化: 主辞書（S9）の辺。表記は辞書そのまま（Errata は当てない）。
                    for (length in 1..minOf(maxLen, s.length - from)) {
                        val reading = s.substring(from, from + length)
                        val entries = S9DiffLexicon.entriesFor(reading)
                        if (entries.isNotEmpty()) {
                            out[length] = entries.map {
                                com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Mz(
                                    it.tango, it.l.toInt(), it.r.toInt(), it.cost,
                                )
                            }
                        }
                    }
                    return out
                }
                if (!::systemYomiTrie.isInitialized) return out
                val yomi = systemYomiTrie
                val tango = systemTangoTrie
                val token = systemTokenArray
                val lbs = systemSuccinctBitVectorLBSYomi
                val leaf = systemSuccinctBitVectorIsLeafYomi
                val tok = systemSuccinctBitVectorTokenArray
                val tangoLbs = systemSuccinctBitVectorTangoLBS
                val sub = s.substring(from, minOf(s.length, from + maxLen))
                for (hit in yomi.commonPrefixSearchWithNodeIndex(sub, 0, lbs)) {
                    val p = hit.yomi
                    if (p.isEmpty() || p.length > maxLen || hit.nodeIndex <= 0) continue
                    val termId = yomi.getTermId(hit.nodeIndex, leaf)
                    if (termId < 0) continue
                    val list = ArrayList<com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Mz>()
                    token.forEachDictionaryByYomiTermId(termId, tok) { pti, cost, nodeId ->
                        val t = when (nodeId) {
                            -2 -> p
                            -1 -> buildString(p.length) { for (c in p) append(if (c in '\u3041'..'\u3096') c + 0x60 else c) }
                            else -> tango.getLetter(nodeId, succinctBitVector = tangoLbs)
                        }
                        list.add(com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.NkScore.Mz(t, token.leftIds[pti.toInt()].toInt(), token.rightIds[pti.toInt()].toInt(), cost.toInt()))
                    }
                    out[p.length] = list
                }
                return out
            }

            override fun conn(rid: Int, lid: Int): Int =
                connectionMatrixSnapshot().costTable.cost(rid, lid)
        }
    }
}

/** TextUtils.isDigitsOnly と同じ判定（空文字は true）。android 非依存にして JVM テストから変換を呼べるようにする。 */
internal fun CharSequence.isDigitsOnly(): Boolean = all { Character.isDigit(it) }
