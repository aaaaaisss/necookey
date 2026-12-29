package com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide

import android.content.Context
import com.kazumaproject.core.ui.KeyboardColors
import com.kazumaproject.core.ui.NormalKeyColors
import com.kazumaproject.core.ui.SpecialKeyColors
import com.kazumaproject.core.ui.skin.SkinPalette

/** Resolved once from the keyboard's themed context, shared by every floating surface. */
internal data class CandidatePanelColors(
    val background: Int,
    val candidate: Int,
    val text: Int,
    val pressed: Int,
    val selection: Int,
    val selectionText: Int,
    val icon: Int = text,
    val cupertinoClassic: Boolean = false,
) {
    companion object {
        fun resolve(
            context: Context,
            skin: SkinPalette? = null,
            custom: CandidatePanelColors? = null,
            cupertinoClassic: Boolean = false,
        ): CandidatePanelColors {
            if (cupertinoClassic) return CandidatePanelColors(
                background = CupertinoClassicCandidateChrome.panelColor,
                candidate = android.graphics.Color.TRANSPARENT,
                text = CupertinoClassicCandidateChrome.textColor,
                pressed = CupertinoClassicCandidateChrome.candidatePressedColor,
                selection = CupertinoClassicCandidateChrome.selectedTabColor,
                selectionText = android.graphics.Color.WHITE,
                icon = CupertinoClassicCandidateChrome.textColor,
                cupertinoClassic = true,
            )
            if (skin != null) return CandidatePanelColors(skin.background, skin.key, skin.text, skin.pressed, skin.selection, skin.selectionText)
            if (custom != null) return custom
            // 既定はダーク固定の無彩色グレー。Material の動的カラー属性は
            // 端末がライトだと明るい面色を返すので使わない。
            return CandidatePanelColors(
                background = KeyboardColors.BACKGROUND,
                candidate = NormalKeyColors.BACKGROUND,
                text = NormalKeyColors.TEXT,
                pressed = NormalKeyColors.PRESSED,
                selection = SpecialKeyColors.BACKGROUND,
                selectionText = SpecialKeyColors.TEXT,
                icon = NormalKeyColors.TEXT,
            )
        }
    }
}
