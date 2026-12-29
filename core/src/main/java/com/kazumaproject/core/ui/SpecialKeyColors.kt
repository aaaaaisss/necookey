package com.kazumaproject.core.ui

import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import androidx.annotation.ColorInt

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
 * Normal and special keys share one color scheme: the same dark gray
 * surface, the same slightly lighter gray when pressed, and white labels.
 * There is no color distinction between key kinds in the default theme
 * (and in the custom theme's defaults). Mirrors @color/normal_key_* and
 * @color/special_key_* in core colors.xml (values and values-night are
 * identical on purpose; there is no light variant).
 */
object NormalKeyColors {
    const val BACKGROUND: Int = 0xFF2E2E2E.toInt()
    const val PRESSED: Int = 0xFF454545.toInt()
    const val TEXT: Int = 0xFFFFFFFF.toInt()
}

/**
 * Special keys use exactly the normal-key colors. Kept as a separate name
 * so call sites that resolve a special surface stay readable, but the
 * values must never diverge from [NormalKeyColors] again.
 */
object SpecialKeyColors {
    const val BACKGROUND: Int = NormalKeyColors.BACKGROUND
    const val PRESSED: Int = NormalKeyColors.PRESSED
    const val TEXT: Int = NormalKeyColors.TEXT

    /** The pre-unification special-key default, for saved-value migration. */
    const val LEGACY_BACKGROUND: Int = 0xFF3D3D3D.toInt()
}

/**
 * A saved custom-theme color that still holds the old special-key default
 * is treated as "never customized" and moved to the unified default, so
 * the old lighter gray does not survive in the custom theme. Any other
 * saved color is the user's own choice and is returned unchanged.
 */
fun migrateLegacySpecialKeyColor(@ColorInt savedColor: Int): Int =
    if (savedColor == SpecialKeyColors.LEGACY_BACKGROUND) {
        NormalKeyColors.BACKGROUND
    } else {
        savedColor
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

/**
 * The one key background: a rounded rectangle in every state.
 *
 * Built in code instead of inflating an XML selector so the corner radius
 * cannot be lost to a square drawable, a theme tint, or a saved theme
 * value overwriting the shape. Callers must also clear the view's
 * backgroundTintList, otherwise a Material button style can re-tint this
 * surface away from [baseColor].
 */
fun createKeyBackgroundDrawable(
    @ColorInt baseColor: Int,
    @ColorInt pressedColor: Int,
    density: Float,
    @ColorInt strokeColor: Int? = null,
    strokeWidthPx: Int = 0,
): StateListDrawable {
    fun surface(@ColorInt color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = KeyboardCornerRadius.KEY_DP * density
        setColor(color)
        if (strokeColor != null && strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
    return StateListDrawable().apply {
        addState(intArrayOf(-android.R.attr.state_enabled), surface(pressedColor))
        addState(intArrayOf(android.R.attr.state_pressed), surface(pressedColor))
        addState(intArrayOf(android.R.attr.state_selected), surface(pressedColor))
        addState(intArrayOf(android.R.attr.state_activated), surface(pressedColor))
        addState(intArrayOf(), surface(baseColor))
    }
}
