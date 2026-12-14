package com.kazumaproject.markdownhelperkeyboard.converter.session

import com.kazumaproject.markdownhelperkeyboard.converter.TestEngineFactory
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 文節チップの「読みがちょうど同じ辞書の語」（KanaKanjiConversionSession.exactReadingSurfaces、docs/CHIP_BAR.md 2026-12-14）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChipExactReadingSurfacesTest {

    private fun request(input: String) = KanaKanjiQueryRequest(
        input = input,
        mode = CandidateQueryMode.CONVERSION,
        bunsetsuSeparation = true,
        n = 4,
        mozcUtPersonName = false,
        mozcUtPlaces = false,
        mozcUtWiki = false,
        mozcUtNeologd = false,
        mozcUtWeb = false,
        userDictionaryRepository = userDictionaryRepository,
        learnRepository = null,
        beamWidth = 20,
    )

    @Test
    fun exactReadingWordsIncludeLowRankedDictionaryEntriesAndUserWords() = runBlocking {
        val session = KanaKanjiConversionSession(engine)
        for ((reading, word) in listOf("かんざけ" to "燗酒", "せいど" to "精度", "きこう" to "奇行", "すくう" to "掬う", "びせき" to "微積")) {
            val out = session.exactReadingSurfaces(request(reading))
            println("exact $reading -> ${out.size}: ${out.take(30)}")
            assertTrue("$reading must offer $word: $out", out.any { it.first == word })
            assertEquals(out.map { it.first }.distinct(), out.map { it.first })
            assertEquals(out.map { it.second }.sorted(), out.map { it.second })
        }
        val user = session.exactReadingSurfaces(request("ねこぴよ"))
        assertTrue("user word: $user", user.any { it.first == "猫ぴよ" })
        // 区切り違いの語（せい|ど など）は入らない: 読み全体を 1 語で覆うものだけ
        assertTrue(session.exactReadingSurfaces(request("せいど")).none { it.first == "せい度" })
    }

    companion object {
        private lateinit var engine: com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
        private lateinit var userDictionaryRepository: UserDictionaryRepository

        @JvmStatic
        @BeforeClass
        fun setUp() {
            engine = TestEngineFactory.create()
            userDictionaryRepository = mock()
            val neko = UserWord(word = "猫ぴよ", reading = "ねこぴよ", posIndex = 0, posScore = 4000)
            runBlocking {
                whenever(userDictionaryRepository.commonPrefixSearchInUserDict(any())).thenAnswer { inv ->
                    val s = inv.getArgument<String>(0)
                    if (s.startsWith(neko.reading)) listOf(neko) else emptyList<UserWord>()
                }
                whenever(userDictionaryRepository.exactMatchesForConversion(any())).thenAnswer { inv ->
                    if (inv.getArgument<String>(0) == neko.reading) listOf(neko) else emptyList<UserWord>()
                }
            }
        }
    }
}
