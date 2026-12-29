package com.kazumaproject.markdownhelperkeyboard.converter

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryFileKey
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideValidator
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProductionConnectionMatrixRegressionTest {

    @Test
    fun dictionaryBinaryReaderReturnsDummyMatrixWhenS9LexiconIsMissing() {
        // 辞書共通化: 接続行列は APK に無く、読み込み済み S9 辞書から取る。
        // 未読み込みの端末では一定コストの表を返し、クラッシュしない。
        val reader = productionDictionaryReader()
        val first = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val second = reader.loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)

        assertSame(first, second)
        assertEquals(2672, first.matrixSize)
        assertEquals(first.matrixSize * first.matrixSize, first.entryCount)
        assertEquals(0, first.cost(0, 1851))
        assertFalse(
            com.kazumaproject.markdownhelperkeyboard.converter.graph.S9DiffLexicon.isReady,
        )
    }

    @Test
    fun conversionDoesNotCrashWithDummyMatrixAndEmptySystemDictionary() = runBlocking {
        // S9 未読み込み相当: 空の system 辞書 + 一定コスト行列でも、かな候補は出る。
        val productionMatrix = productionDictionaryReader().loadConnectionMatrix(DictionaryFileKey.CONNECTION_ID)
        val engine = TestEngineFactory.create(connectionMatrix = productionMatrix)
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())

        regressionInputs.forEach { input ->
            val result = engine.convertForRegression(input, userDictionaryRepository)
            assertFalse("no candidates for $input", result.candidates.isEmpty())
        }
    }

    @Test
    fun bunsetsuConversionExposesSequentialSplitPositionWithMozcParityEnabled() = runBlocking {
        val engine = TestEngineFactory.create()
        val userDictionaryRepository = mock<UserDictionaryRepository>()
        whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenReturn(emptyList())

        val result = engine.convertForRegression(
            input = "きょうはいいてんきですね",
            userDictionaryRepository = userDictionaryRepository,
        )

        assertEquals("今日はいい天気ですね", result.candidates.first().string)
        assertEquals(listOf(4), result.primarySplitPositions)
    }

    private suspend fun KanaKanjiEngine.convertForRegression(
        input: String,
        userDictionaryRepository: UserDictionaryRepository,
    ): BunsetsuCandidateResult =
        getCandidatesWithBunsetsuSeparation(
            input = input,
            n = 20,
            mozcUtPersonName = false,
            mozcUTPlaces = false,
            mozcUTWiki = false,
            mozcUTNeologd = false,
            mozcUTWeb = false,
            userDictionaryRepository = userDictionaryRepository,
            learnRepository = null,
            beamWidth = 20,
        )

    private fun productionDictionaryReader(): DictionaryBinaryReader {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DictionaryOverrideStore(context, DictionaryOverrideValidator())
        return DictionaryBinaryReader(
            resolver = DictionarySourceResolver(context, store),
            store = store,
        )
    }

    private companion object {
        val regressionInputs = listOf(
            "きょう",
            "きょうはいいてんきですね",
            "とうきょうとちよだく",
            "けいたいでにほんごをへんかんする",
            "わたしはきのうともだちとえきまえであいました",
            "このあぷりのへんかんこうほをこうそくにしたい",
        )
    }
}
