package com.kazumaproject.core.ui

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
