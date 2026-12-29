package com.kazumaproject.core.ui

/**
 * The keyboard is dark-only: the device light/dark setting never changes
 * these surfaces. Custom-theme saved colors and skins still override them.
 * Mirrors @color/keyboard_bg in core colors.xml (values and values-night
 * are identical on purpose).
 */
object KeyboardColors {
    const val BACKGROUND: Int = 0xFF191919.toInt()
}

/**
 * The one special-key color scheme: dark gray surface, white label.
 * Mirrors @color/special_key_bg / special_key_pressed / special_key_text
 * in core colors.xml (light and night are identical on purpose).
 */
object SpecialKeyColors {
    const val BACKGROUND: Int = 0xFF3D3D3D.toInt()
    const val PRESSED: Int = 0xFF545454.toInt()
    const val TEXT: Int = 0xFFFFFFFF.toInt()
}

/**
 * Normal keys: dark gray surface, one step lighter when pressed, white
 * label. Mirrors @color/normal_key_* in core colors.xml (values and
 * values-night are identical on purpose; there is no light variant).
 */
object NormalKeyColors {
    const val BACKGROUND: Int = 0xFF2E2E2E.toInt()
    const val PRESSED: Int = 0xFF454545.toInt()
    const val TEXT: Int = 0xFFFFFFFF.toInt()
}

/**
 * Corner geometry shared by every key surface. The outer keyboard frame,
 * the edge keys and the top-right buttons are concentric when
 * OUTER_DP = EDGE_GAP_DP + KEY_DP (24 = 8 + 16): the frame arc and the
 * key arc then share a center and stay parallel. XML drawables/layouts
 * hard-code the same numbers (16dp key radius, 8dp edge margin).
 */
object KeyboardCornerRadius {
    const val KEY_DP: Int = 16
    const val EDGE_GAP_DP: Int = 8
    const val OUTER_DP: Int = EDGE_GAP_DP + KEY_DP
}
