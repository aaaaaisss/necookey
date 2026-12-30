package com.kazumaproject.markdownhelperkeyboard.setting_activity.other

import android.content.Context
import de.psdev.licensesdialog.licenses.License

/**
 * 確定直後の後続候補で使うゼロクエリ N-gram 辞書（assets/mozc/zero_query/zero_query_ngram.dat、本家 Sumire #1629）の表示。
 * 編集物は CC BY-SA 4.0。元データの各帰属・条件を保持する（本家 THIRD-PARTY-NOTICES.md と同じ内容）。
 */
class ZeroQueryNgramLicense : License() {

    override fun getName(): String = NAME

    override fun readSummaryTextFromResources(context: Context?): String = SUMMARY

    override fun readFullTextFromResources(context: Context?): String = SUMMARY

    override fun getVersion(): String = "v0.2.0"

    override fun getUrl(): String = URL

    companion object {
        const val NAME = "japanese-zero-query-ngram: CC BY-SA 4.0"
        const val URL = "https://github.com/KazumaProject/japanese-zero-query-ngram/blob/v0.2.0/LICENSE-DATA.md"
        const val SUMMARY =
            "後続候補の Bigram・Trigram 辞書（mozc/zero_query/zero_query_ngram.dat）は、" +
                "<a href=\"https://github.com/KazumaProject/japanese-zero-query-ngram\">KazumaProject/japanese-zero-query-ngram</a>" +
                "（v0.2.0、<a href=\"https://huggingface.co/datasets/KazumaNaka/japanese-zero-query-ngram\">Hugging Face Datasets</a>" +
                " commit d438d25be818fdd60c2ab8fa000b2eec347e228b）の full トラックから作られたもので、" +
                "<a href=\"https://creativecommons.org/licenses/by-sa/4.0/\">CC BY-SA 4.0</a> で提供されています" +
                "（Sumire / KazumaProject/JapaneseKeyboard v1.7.204 同梱のものをそのまま使用）。" +
                "元データの帰属・条件: HuggingFaceFW/fineweb-2（ODC-By 1.0 および Common Crawl 利用規約）、" +
                "nu-dialogue/real-persona-chat（CC BY-SA 4.0）、" +
                "llm-jp/llm-jp-chatbot-arena-conversations のユーザー発話（CC BY 4.0）、" +
                "wikimedia/wikipedia（CC BY-SA 3.0/4.0）、" +
                "globis-university/aozorabunko-clean の新字新仮名・パブリックドメイン作品（CC BY 4.0）、" +
                "UniDic 2.1.2（unidic-mecab、Copyright (c) 2011–2017 The UniDic Consortium、BSD 3-Clause License を選択）。"
    }
}
