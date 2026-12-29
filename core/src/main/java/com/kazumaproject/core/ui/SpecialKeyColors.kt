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

/**
 * Normal keys use the same achromatic gray family (no dynamic-color tint):
 * light gray surface, one step darker when pressed, near-black label.
 * Mirrors @color/normal_key_* in values/colors.xml; the night values
 * (#2E2E2E / #454545 / white) live in values-night/colors.xml.
 */
object NormalKeyColors {
    const val BACKGROUND: Int = 0xFFF2F2F2.toInt()
    const val PRESSED: Int = 0xFFCFCFCF.toInt()
    const val TEXT: Int = 0xFF1C1C1C.toInt()
}
