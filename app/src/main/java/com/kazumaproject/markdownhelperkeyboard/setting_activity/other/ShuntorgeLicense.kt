package com.kazumaproject.markdownhelperkeyboard.setting_activity.other

import android.content.Context
import de.psdev.licensesdialog.licenses.License

/** S9（shunti IME）の辞書 shuntorge（kkc_lex.bin）。辞書ファイル全体が CC BY-SA 4.0。 */
class ShuntorgeLicense : License() {

    override fun getName(): String = "shuntorge (kkc_lex.bin): CC BY-SA 4.0"

    override fun readSummaryTextFromResources(context: Context?): String =
        "かな漢字変換の辞書 shuntorge（shunti IME、shuntilettuce）は " +
            "<a href=\"https://creativecommons.org/licenses/by-sa/4.0/deed.ja\">クリエイティブ・コモンズ 表示-継承 4.0 国際</a> " +
            "のもとで配布されています。この辞書は次の素材を含みます: " +
            "Wikipedia日本語版（Wikipedia contributors, Japanese Wikipedia、CC BY-SA 4.0）、" +
            "JMdict/EDICT（電子化辞書研究開発グループ、CC BY-SA 4.0）、" +
            "mecab-ipadic-NEologd（Apache License 2.0）ほか。" +
            "詳細は https://github.com/shuntilettuce/Japanese-IME-for-HarmonyOS-next の DATA_SOURCES.md を参照してください。"

    override fun readFullTextFromResources(context: Context?): String = ""

    override fun getVersion(): String = "4.0"

    override fun getUrl(): String = "https://creativecommons.org/licenses/by-sa/4.0/"
}
