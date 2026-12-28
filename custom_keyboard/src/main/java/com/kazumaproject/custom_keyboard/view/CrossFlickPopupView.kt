package com.kazumaproject.custom_keyboard.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.FlickPopupColorTheme
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.google.android.material.R as materialR

private data class PopupCellContent(
    val text: String?,
    val label: String?,
    val drawableResId: Int?,
    val isInputText: Boolean
)

private fun FlickAction.toPopupCellContent(): PopupCellContent = when (this) {
    is FlickAction.Input -> PopupCellContent(
        text = char.takeUnless { it.isEmpty() },
        label = label?.takeUnless { it.isEmpty() },
        drawableResId = drawableResId,
        isInputText = true
    )

    is FlickAction.Action -> {
        val text = when (val keyAction = action) {
            is KeyAction.Text -> keyAction.text
            is KeyAction.InputText -> keyAction.text
            else -> null
        }?.takeUnless { it.isEmpty() }

        PopupCellContent(
            text = text,
            label = label?.takeUnless { it.isEmpty() },
            drawableResId = drawableResId,
            isInputText = action is KeyAction.Text
        )
    }
}

class CrossFlickPopupView(context: Context) : FrameLayout(context), KeyboardFontAware {

    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    init {
        setKeyboardFont(keyboardFontSnapshot)
    }

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        KeyboardFontApplicator.applyToTextViews(this, snapshot) { true }
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        KeyboardFontApplicator.applyToKeyboardViews(child, keyboardFontSnapshot)
    }

    private class CellView(context: Context) : FrameLayout(context) {
        val textView: TextView = AppCompatTextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            visibility = View.GONE
        }
        val imageView: ImageView = AppCompatImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            visibility = View.GONE
            val padding = (8 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
        }
        val backgroundShape = GradientDrawable()

        init {
            // 見た目変形で文字を寄せたとき、セルの端で切れないようにする。
            clipChildren = false
            clipToPadding = false
            addView(textView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            background = backgroundShape
        }

        fun setContent(
            action: FlickAction,
            inputTextTransform: (String) -> String,
            fontSnapshot: KeyboardFontSnapshot,
        ) {
            val content = action.toPopupCellContent()
            if (content.drawableResId != null) {
                KeyboardFontGlyphDrawable.setImageResource(imageView, content.drawableResId, fontSnapshot)
                imageView.visibility = View.VISIBLE
                textView.visibility = View.GONE
                return
            }

            val resolvedText = content.label ?: content.text
            val text = if (content.isInputText && resolvedText != null) {
                inputTextTransform(resolvedText)
            } else {
                resolvedText
            }
            if (text.isNullOrEmpty()) {
                textView.visibility = View.GONE
                imageView.visibility = View.GONE
                return
            }

            textView.text = text
            textView.visibility = View.VISIBLE
            imageView.visibility = View.GONE
        }

        fun applyColors(
            theme: FlickPopupColorTheme,
            highlighted: Boolean,
            backgroundColor: Int?,
            textColor: Int?
        ) {
            val resolvedTextColor = textColor ?: theme.textColor
            textView.setTextColor(resolvedTextColor)
            imageView.setColorFilter(resolvedTextColor, PorterDuff.Mode.SRC_IN)
            backgroundShape.cornerRadius = 24f
            backgroundShape.setColor(
                backgroundColor ?: if (highlighted) theme.segmentHighlightGradientStartColor
                else theme.centerGradientStartColor
            )
            backgroundShape.setStroke(
                (1 * resources.displayMetrics.density).toInt(),
                theme.separatorColor
            )
        }

        fun applyFallbackColors(
            context: Context,
            highlighted: Boolean,
            backgroundColor: Int?,
            textColor: Int?
        ) {
            val typedValue = TypedValue()
            val color = if (highlighted) {
                context.theme.resolveAttribute(materialR.attr.colorSecondaryContainer, typedValue, true)
                context.getColor(typedValue.resourceId)
            } else {
                context.theme.resolveAttribute(materialR.attr.colorSurfaceContainer, typedValue, true)
                context.getColor(typedValue.resourceId)
            }
            backgroundShape.cornerRadius = 24f
            backgroundShape.setColor(backgroundColor ?: color)
            textColor?.let { resolvedTextColor ->
                textView.setTextColor(resolvedTextColor)
                imageView.setColorFilter(resolvedTextColor, PorterDuff.Mode.SRC_IN)
            }
        }

        fun applyTextSize(textSizeSp: Float) {
            textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp.coerceIn(8f, 48f))
        }
    }

    private val gridLayout = GridLayout(context).apply {
        columnCount = 3
        rowCount = 3
        alignmentMode = GridLayout.ALIGN_BOUNDS
    }

    private val cells = mutableMapOf<FlickDirection, CellView>()
    /** 見た目変形時のセル塗り色（タイル描画用）。 */
    private val morphFillColors = mutableMapOf<FlickDirection, Int>()
    private var colorTheme: FlickPopupColorTheme? = null
    private var highlightedDirection: FlickDirection? = null
    private var popupTextSizeSp: Float = 18f
    private var popupBackgroundColor: Int? = null
    private var popupTextColor: Int? = null
    private var inputTextTransform: (String) -> String = { it }

    init {
        addView(gridLayout, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun setColors(theme: FlickPopupColorTheme) {
        colorTheme = theme
        updateCellColors()
    }

    private var skinId = KeyboardSkinId.DEFAULT

    fun applyPopupViewStyle(style: PopupViewStyle) {
        skinId = style.skinId
        popupTextSizeSp = style.textSizeSp.coerceIn(8f, 48f)
        popupBackgroundColor = style.backgroundColor
        popupTextColor = style.textColor
        updateCellTextSizes()
        updateCellColors()
        invalidate()
    }

    fun setInputTextTransform(transform: (String) -> String) {
        inputTextTransform = transform
    }

    fun setCells(map: Map<FlickDirection, FlickAction>, keyWidth: Int, keyHeight: Int) {
        gridLayout.removeAllViews()
        cells.clear()

        if (map.size == 1) {
            gridLayout.columnCount = 1
            gridLayout.rowCount = 1

            val (direction, action) = map.entries.first()
            val params = GridLayout.LayoutParams(
                GridLayout.spec(0),
                GridLayout.spec(0)
            ).apply {
                width = keyWidth
                height = keyHeight
            }

            val cell = CellView(context).apply {
                setContent(action, inputTextTransform, keyboardFontSnapshot)
                applyTextSize(popupTextSizeSp)
                val theme = colorTheme
                if (theme != null) {
                    applyColors(
                        theme,
                        direction == highlightedDirection,
                        popupBackgroundColor,
                        popupTextColor
                    )
                } else {
                    applyFallbackColors(
                        context,
                        direction == highlightedDirection,
                        popupBackgroundColor,
                        popupTextColor
                    )
                }
            }
            cell.layoutParams = params
            gridLayout.addView(cell)
            cells[direction] = cell
            updateCellColors()
            return
        }

        gridLayout.columnCount = 3
        gridLayout.rowCount = 3

        val gridPositions = mapOf(
            FlickDirection.UP to Pair(0, 1),
            FlickDirection.DOWN to Pair(2, 1),
            FlickDirection.UP_LEFT_FAR to Pair(1, 0),
            FlickDirection.UP_RIGHT_FAR to Pair(1, 2),
            FlickDirection.TAP to Pair(1, 1)
        )

        gridPositions.forEach { (direction, pos) ->
            val action = map[direction]
            // 見た目変形時は隙間なくタイルするのでマージンを付けない。
            val margin = if (AdaptiveKeyShape.visualMorph) {
                0
            } else {
                (1 * context.resources.displayMetrics.density).toInt()
            }

            val params = GridLayout.LayoutParams(
                GridLayout.spec(pos.first),
                GridLayout.spec(pos.second)
            ).apply {
                width = keyWidth
                height = keyHeight
                setMargins(margin, margin, margin, margin)
            }

            if (action != null) {
                val cell = CellView(context).apply {
                    setContent(action, inputTextTransform, keyboardFontSnapshot)
                    applyTextSize(popupTextSizeSp)
                    val theme = colorTheme
                    if (theme != null) {
                        applyColors(
                            theme,
                            direction == highlightedDirection,
                            popupBackgroundColor,
                            popupTextColor
                        )
                    } else {
                        applyFallbackColors(
                            context,
                            direction == highlightedDirection,
                            popupBackgroundColor,
                            popupTextColor
                        )
                    }
                }
                cell.layoutParams = params
                gridLayout.addView(cell)
                cells[direction] = cell
            } else {
                val placeholder = View(context)
                placeholder.layoutParams = params
                gridLayout.addView(placeholder)
            }
        }
        updateCellColors()
    }

    fun highlightDirection(direction: FlickDirection?) {
        highlightedDirection = direction
        updateCellColors()
    }

    private fun updateCellTextSizes() {
        cells.values.forEach { it.applyTextSize(popupTextSizeSp) }
    }

    private fun updateCellColors() {
        val theme = colorTheme
        cells.forEach { (dir, cell) ->
            applyMorphTransform(dir, cell)
            KeyboardSkinRegistry.find(skinId)?.let { skin ->
                val selected = dir == highlightedDirection
                morphFillColors[dir] =
                    if (selected) skin.palette.selection else skin.palette.key
                cell.background = if (AdaptiveKeyShape.visualMorph) {
                    null
                } else {
                    skin.popupDrawable(resources, com.kazumaproject.core.ui.skin.PopupDirection.CENTER, selected)
                }
                val color = if (selected) skin.palette.selectionText else skin.palette.text
                cell.textView.setTextColor(color)
                cell.imageView.setColorFilter(color, PorterDuff.Mode.SRC_IN)
                return@forEach
            }
            if (theme != null) {
                cell.applyColors(
                    theme,
                    dir == highlightedDirection,
                    popupBackgroundColor,
                    popupTextColor
                )
                morphFillColors[dir] = popupBackgroundColor
                    ?: if (dir == highlightedDirection) {
                        theme.segmentHighlightGradientStartColor
                    } else {
                        theme.centerGradientStartColor
                    }
            } else {
                cell.applyFallbackColors(
                    context,
                    dir == highlightedDirection,
                    popupBackgroundColor,
                    popupTextColor
                )
                morphFillColors[dir] = popupBackgroundColor ?: run {
                    val typedValue = TypedValue()
                    val attr = if (dir == highlightedDirection) {
                        materialR.attr.colorSecondaryContainer
                    } else {
                        materialR.attr.colorSurfaceContainer
                    }
                    context.theme.resolveAttribute(attr, typedValue, true)
                    context.getColor(typedValue.resourceId)
                }
            }
            // 見た目変形時は背面のタイル描画が塗るので、セル背景は消す。
            cell.background = if (AdaptiveKeyShape.visualMorph) null else cell.backgroundShape
        }
        invalidate()
    }

    private fun cardinalOf(dir: FlickDirection): AdaptiveKeyShape.Cardinal = when (dir) {
        FlickDirection.TAP -> AdaptiveKeyShape.Cardinal.TAP
        FlickDirection.UP -> AdaptiveKeyShape.Cardinal.TOP
        FlickDirection.DOWN -> AdaptiveKeyShape.Cardinal.BOTTOM
        FlickDirection.UP_LEFT_FAR, FlickDirection.UP_LEFT ->
            AdaptiveKeyShape.Cardinal.LEFT
        FlickDirection.UP_RIGHT_FAR, FlickDirection.UP_RIGHT ->
            AdaptiveKeyShape.Cardinal.RIGHT
        else -> AdaptiveKeyShape.Cardinal.TAP
    }

    /**
     * 見た目の形変形（既定オフ）: セル自体は動かさず（動かすと隙間・重なりが出る）、
     * 文字だけを学習した方向中心へ寄せる。セルの形は [dispatchDraw] の
     * タイル描画が同じ方向オフセットで切り分ける。
     */
    private fun applyMorphTransform(dir: FlickDirection, cell: CellView) {
        cell.translationX = 0f
        cell.translationY = 0f
        cell.rotation = 0f
        if (!AdaptiveKeyShape.visualMorph) {
            cell.textView.translationX = 0f
            cell.textView.translationY = 0f
            cell.imageView.translationX = 0f
            cell.imageView.translationY = 0f
            return
        }
        val shift = AdaptiveKeyShape.popupDirectionShift(cardinalOf(dir))
        val w = (cell.layoutParams?.width ?: cell.width).toFloat()
        val h = (cell.layoutParams?.height ?: cell.height).toFloat()
        cell.textView.translationX = (shift.x * w).toFloat()
        cell.textView.translationY = (shift.y * h).toFloat()
        cell.imageView.translationX = (shift.x * w).toFloat()
        cell.imageView.translationY = (shift.y * h).toFloat()
    }

    /**
     * 見た目変形時のセル形: 学習した方向中心へ寄せた中心から power diagram で
     * 隙間なく切り分けて背面に塗る（キー・2段階ポップアップと同じ考え方）。
     * 外形だけ角丸に切り取り、境界は細い区切り線だけにする。
     */
    override fun dispatchDraw(canvas: Canvas) {
        if (AdaptiveKeyShape.visualMorph && cells.isNotEmpty() &&
            width > 0 && height > 0
        ) {
            drawMorphTiles(canvas)
        }
        super.dispatchDraw(canvas)
    }

    private fun drawMorphTiles(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val candidates = cells.mapNotNull { (dir, cell) ->
            if (cell.width <= 0 || cell.height <= 0) return@mapNotNull null
            val left = gridLayout.left + cell.left
            val top = gridLayout.top + cell.top
            val shift = AdaptiveKeyShape.popupDirectionShift(cardinalOf(dir))
            dir to AdaptiveKeyShape.KeyCandidate(
                keyId = dir.name,
                centerX = left + cell.width / 2.0 + shift.x * cell.width,
                centerY = top + cell.height / 2.0 + shift.y * cell.height,
                width = cell.width.toDouble(),
                height = cell.height.toDouble(),
            )
        }
        if (candidates.isEmpty()) return
        val all = candidates.map { it.second }
        val bounds = doubleArrayOf(0.0, 0.0, width.toDouble(), height.toDouble())
        fun polygonPath(polygon: List<AdaptiveKeyShape.Pt>): Path {
            val path = Path()
            path.moveTo(polygon[0].x.toFloat(), polygon[0].y.toFloat())
            for (i in 1 until polygon.size) {
                path.lineTo(polygon[i].x.toFloat(), polygon[i].y.toFloat())
            }
            path.close()
            return path
        }
        val polygons = candidates.mapNotNull { (dir, self) ->
            val polygon = AdaptiveKeyShape.visualCellPolygon(
                self, all, bounds, applyShape = false,
            )
            if (polygon.size < 3) null else dir to polygon
        }
        canvas.save()
        val outline = Path().apply {
            addRoundRect(
                RectF(0f, 0f, width.toFloat(), height.toFloat()),
                14f * density, 14f * density, Path.Direction.CW,
            )
        }
        canvas.clipPath(outline)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        for ((dir, polygon) in polygons) {
            fill.color = morphFillColors[dir] ?: Color.GRAY
            canvas.drawPath(polygonPath(polygon), fill)
        }
        val separator = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density.coerceAtLeast(1f)
            color = ColorUtils.setAlphaComponent(
                popupTextColor ?: colorTheme?.textColor ?: Color.BLACK, 0x33,
            )
        }
        for ((_, polygon) in polygons) {
            canvas.drawPath(polygonPath(polygon), separator)
        }
        canvas.restore()
        separator.color = ColorUtils.setAlphaComponent(
            popupTextColor ?: colorTheme?.textColor ?: Color.BLACK, 0x55,
        )
        canvas.drawPath(outline, separator)
    }
}
