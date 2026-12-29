package com.kazumaproject.custom_keyboard.view

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.util.AttributeSet
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.Space
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.R
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.NormalKeyColors
import com.kazumaproject.core.ui.SpecialKeyColors
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.ui.font.KeyboardFontAware
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.core.data.popup.TfbiFlickStartPositionMode
import com.kazumaproject.core.data.popup.FlickPopupViewStyleSet
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.TfbiPopupPresentationMode
import com.kazumaproject.core.domain.extensions.isDarkThemeOn
import com.kazumaproject.core.domain.extensions.setBorder
import com.kazumaproject.core.domain.extensions.setDrawableAlpha
import com.kazumaproject.core.domain.extensions.setDrawableSolidColor
import com.kazumaproject.core.domain.flick.DelegatingRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.FlickGestureMath
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.GestureSessionConfig
import com.kazumaproject.core.domain.flick.GestureSessionConfigSource
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.core.domain.flick.RuntimeGestureSettingsSource
import com.kazumaproject.custom_keyboard.controller.CrossFlickInputController
import com.kazumaproject.custom_keyboard.controller.CancellableTask
import com.kazumaproject.custom_keyboard.controller.DoubleTapActionDispatcher
import com.kazumaproject.custom_keyboard.controller.TapTaskScheduler
import com.kazumaproject.custom_keyboard.controller.TapLongPressInputController
import com.kazumaproject.custom_keyboard.data.FlickAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.FlickPopupColorTheme
import com.kazumaproject.custom_keyboard.data.GridPlacement
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyCharacterCase
import com.kazumaproject.custom_keyboard.data.KeyIconResolver
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.refreshSpecialKeyTap
import com.kazumaproject.custom_keyboard.layout.SegmentedBackgroundDrawable
import com.kazumaproject.custom_keyboard.data.toSupportedKeyType
import com.kazumaproject.custom_keyboard.data.KeyData
import com.kazumaproject.custom_keyboard.data.KeyItem
import com.kazumaproject.custom_keyboard.data.KeyType
import com.kazumaproject.custom_keyboard.data.KeyVisualStyleResolver
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.SpacerItem
import com.kazumaproject.custom_keyboard.data.effectiveDoubleTapBinding
import com.kazumaproject.custom_keyboard.data.toCircularFlickKeyMaps
import com.kazumaproject.custom_keyboard.data.toLegacyFlickDirection
import com.kazumaproject.core.domain.flick.FlickTextPreviewEmitter
import com.kazumaproject.core.domain.flick.FlickTextPreviewListener
import com.kazumaproject.core.domain.flick.FlickTextSelection
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

class FlickKeyboardView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : GridLayout(context, attrs, defStyleAttr), KeyboardFontAware {

    private var keyboardFontSnapshot = KeyboardFontApplicator.processSnapshot

    override fun setKeyboardFont(snapshot: KeyboardFontSnapshot) {
        KeyboardFontApplicator.track(this)
        keyboardFontSnapshot = snapshot
        for (index in 0 until childCount) {
            KeyboardFontApplicator.applyToKeyboardViews(getChildAt(index), snapshot)
        }
        keyInfos.forEach { info ->
            val button = info.view as? AppCompatImageButton ?: return@forEach
            updateImageButtonMatrix(button, info.keyData)
        }
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        KeyboardFontApplicator.applyToKeyboardViews(child, keyboardFontSnapshot)
    }

    interface OnKeyboardActionListener {
        fun onPress(action: KeyAction)
        fun onAction(action: KeyAction, isFlick: Boolean)
        fun onActionLongPress(action: KeyAction)
        fun onActionUpAfterLongPress(action: KeyAction)
        fun onFlickDirectionChanged(direction: FlickDirection)
        fun onFlickActionLongPress(action: KeyAction)
        fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean)
        fun onLongPressActionCanceled(action: KeyAction) {}
    }

    private companion object {
        private val ADAPTIVE_KANA_LABELS = setOf(
            "あ", "か", "さ", "た", "な", "は", "ま", "や", "ら", "わ",
        )

        private const val SPECIAL_KEY_BASE_TEXT_SIZE_SP = 16f
        private const val SPECIAL_ICON_TO_TEXT_RATIO = 1.6f
        private const val INPUT_MODE_SWITCH_ICON_SIZE_MULTIPLIER = 1.65f
        private const val DOUBLE_TAP_MIN_INTERVAL_MILLIS = 40L
    }

    private var listener: OnKeyboardActionListener? = null
    private val flickTextPreviewEmitter = FlickTextPreviewEmitter()
    private var previewKeyData: KeyData? = null
    private var independentMultiTouchForCurrentGesture = false
    private val independentTextPreviews = linkedMapOf<KeyData, FlickTextSelection>()
    private val independentLastCoordinates = mutableMapOf<Int, Pair<Float, Float>>()

    private val crossFlickControllers = mutableListOf<CrossFlickInputController>()
    private val tfbiControllers = mutableListOf<TfbiInputController>()
    private val tapLongPressControllers = mutableListOf<TapLongPressInputController>()
    private val doubleTapActionDispatcher = DoubleTapActionDispatcher(
        timeoutMillis = ViewConfiguration.getDoubleTapTimeout().toLong(),
        minimumIntervalMillis = DOUBLE_TAP_MIN_INTERVAL_MILLIS,
        clockMillis = SystemClock::uptimeMillis,
        scheduler = TapTaskScheduler { delayMillis, task ->
            val runnable = Runnable(task)
            postDelayed(runnable, delayMillis)
            CancellableTask { removeCallbacks(runnable) }
        },
        dispatch = { action -> listener?.onAction(action, false) }
    )

    private var popupWindowAnchorProvider: (() -> View?)? = null
    private var tfbiPopupPresentationMode = TfbiPopupPresentationMode.LEGACY_GRID
    private var tfbiFlickStartPositionMode = TfbiFlickStartPositionMode.TOUCH_POINT

    private val hitRect = Rect()
    private var flickSensitivity: Int = 100
    private var longPressTimeout: Long = ViewConfiguration.getLongPressTimeout().toLong()
    private val localRuntimeGestureSettings = MutableRuntimeGestureSettingsSource(
        RuntimeGestureSettings(
            flickSensitivity = flickSensitivity,
            longPressTimeoutMillis = longPressTimeout
        )
    )
    private val runtimeGestureSettings =
        DelegatingRuntimeGestureSettingsSource(localRuntimeGestureSettings)
    private val gestureSessionConfigSource = GestureSessionConfigSource {
        val settings = runtimeGestureSettings.snapshot()
        GestureSessionConfig(
            settingsRevision = settings.revision,
            flickSensitivity = settings.flickSensitivity,
            flickThresholdPx = resolvedFlickThresholdPx(settings.flickSensitivity),
            longPressTimeoutMillis = settings.longPressTimeoutMillis,
            flickThresholdShape = settings.flickThresholdShape,
            tfbiDiagonalRecognitionMode = settings.tfbiDiagonalRecognitionMode
        )
    }
    private var defaultTextSize = 14f
    private var specialKeyTextSizeSp = SPECIAL_KEY_BASE_TEXT_SIZE_SP

    /**
     * 100 = デフォルト
     * 200 = margin 0 に近い最大サイズ
     * 0 に近づくほど margin が増えて小さく見える
     */
    private var keyWidthScalePercent: Int = 100
    private var keyHeightScalePercent: Int = 100

    private var iconScalePercent: Int = 100
    private var isCursorMode: Boolean = false
    private var cursorPointerId: Int? = null
    private var longPressOwnerKeyData: KeyData? = null
    private var cursorInitialX = 0f
    private var cursorInitialY = 0f

    private var liquidGlassEnable: Boolean = false

    // 修正検出（既定オフの適応学習が有効なときだけ食わせる）。
    private val keyCorrectionDetector = KeyCorrectionDetector()

    /** 候補バー操作・確定など、ジェスチャとして検出器に渡らない操作が挟まったら呼ぶ。 */
    fun notifyInterveningOperation() = keyCorrectionDetector.onInterveningOperation()

    /**
     * 適応キー形状で使うキーID。かなキーは keyId が無いのでラベルを使う
     * （キャリブレーションの提示キーIDと一致させる）。
     */
    private fun adaptiveKeyId(keyData: KeyData): String? = when {
        keyData.keyId == "dakuten_toggle_key" -> "小"
        keyData.keyId != null -> keyData.keyId
        keyData.label in ADAPTIVE_KANA_LABELS -> keyData.label
        keyData.label.startsWith("、") -> "、"
        else -> null
    }

    /**
     * 配置・割り当て自由を前提にした学習ID。
     * レイアウト指紋＋アイテムIDで分離するので、配置や割り当てを変えたら
     * 個別残差は引き継がず、領域モデルだけが位置で効く。
     */
    private fun adaptiveScopedKeyId(info: KeyInfo): String {
        val item = info.itemId.ifBlank {
            info.keyData.keyId ?: "${info.keyData.row}_${info.keyData.column}_${info.keyData.label}"
        }
        return "$currentLayoutFingerprint:${item.replace('|', '_').replace(' ', '_')}"
    }

    private fun adaptiveScopedKeyId(itemId: String, keyData: KeyData): String {
        val item = itemId.ifBlank {
            keyData.keyId ?: "${keyData.row}_${keyData.column}_${keyData.label}"
        }
        return "$currentLayoutFingerprint:${item.replace('|', '_').replace(' ', '_')}"
    }

    private fun layoutFingerprint(layout: KeyboardLayout): String {
        val canonical = buildString {
            append(layout.columnUnitCount).append('x').append(layout.rowUnitCount).append(';')
            for (item in layout.items) {
                append(item.id).append('@')
                    .append(item.placement.rowUnits).append(',')
                    .append(item.placement.columnUnits).append(',')
                    .append(item.placement.rowSpanUnits).append(',')
                    .append(item.placement.columnSpanUnits).append(':')
                if (item is KeyItem) {
                    append(item.keyData.keyId).append('/').append(item.keyData.label)
                        .append('/').append(item.keyData.keyType).append('/')
                        .append(item.keyData.action)
                }
                append(';')
            }
            append(layout.flickKeyMaps.toSortedMap()).append(';')
            append(layout.twoStepFlickKeyMaps.toSortedMap())
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private val keyInfos = mutableListOf<KeyInfo>()
    private val dynamicKeyMap = mutableMapOf<String, KeyInfo>()
    private val canonicalGuideLabels =
        IdentityHashMap<AutoSizeButton, AutoSizeButton.FlickGuideLabels>()
    private var currentLayout: KeyboardLayout? = null
    private var currentLayoutFingerprint: String = "layout"
    private var keyHitTestMode = KeyHitTestMode.KEY_BOUNDS
    val activeKeyHitTestMode: KeyHitTestMode
        get() = keyHitTestMode
    private var controllerRebindPending = false

    /**
     * 表示専用（セットアップ画面など、打鍵を外側で受ける用途）。
     * キーごとの入力コントローラ（ポップアップ・長押し・フリック判定）を作らない。
     * 見た目・配置・寸法は通常表示と同一で、生成コストだけ落とす。
     */
    private var displayOnly: Boolean = false

    fun setDisplayOnly(enabled: Boolean) {
        if (displayOnly == enabled) return
        displayOnly = enabled
        if (enabled) {
            cancelInputControllers()
            controllerRebindPending = false
            keyInfos.forEach { info ->
                info.view.isClickable = false
                info.view.isFocusable = false
                info.view.importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
    }
    private var keyboardRenderRevision: Int = 0
    private var renderedKeyboardRenderRevision: Int = -1
    private var keyCharacterCase: KeyCharacterCase = KeyCharacterCase.AS_DEFINED

    private data class KeyInfo(
        var view: View,
        var keyData: KeyData,
        var controller: Any? = null,
        val index: Int,
        val itemId: String = "",
    )

    private var themeMode: String = "default"
    private var isNightMode: Boolean = false
    private var isDynamicColorEnabled: Boolean = false
    private var customBgColor: Int = Color.WHITE
    private var customKeyColor: Int = NormalKeyColors.BACKGROUND
    private var customSpecialKeyColor: Int = SpecialKeyColors.BACKGROUND
    private var customKeyTextColor: Int = NormalKeyColors.TEXT
    private var customSpecialKeyTextColor: Int = SpecialKeyColors.TEXT

    private var liquidGlassKeyAlphaEnable: Int = 255
    private var customBorderEnable: Boolean = false
    private var customBorderColor: Int = Color.BLACK
    private var visibleKeyLabels: Set<String>? = null
    private var borderWidth: Int = 1
    private var flickGuideEnabled: Boolean = false
    private var flickGuideAllowsMultiCharacterLabels: Boolean = false
    private var flickGuideTextSizeSp: Float = 9f
    private var flickGuideMaxCodePoints: Int = 1
    private var popupViewStyleSet = FlickPopupViewStyleSet(
        directional = PopupViewStyle(100, 28f),
        cross = PopupViewStyle(100, 18f),
        standard = PopupViewStyle(100, 19f),
        tfbi = PopupViewStyle(100, 20f)
    )

    private data class KeyVisualPalette(
        val usesSpecialSurface: Boolean,
        val baseColor: Int,
        val textColor: Int,
        val highlightColor: Int
    )

    private var keyboardSkinId = KeyboardSkinId.DEFAULT

    init {
        setPadding(0, 0, 0, 0)
        clipToPadding = false
        clipChildren = false
    }

    // ---- 見た目のキー形変形（既定オフ、AdaptiveKeyShape.visualMorph）----
    // Panta-Morphe のようにキー自体の形を指に合わせ、一歩強めてポップアップも変える。
    // 形は判定と同じ実効形状から power diagram で作り、各セルを等距離だけ
    // 内側へ縮めて角を丸めるので、等間隔の狭い隙間と丸みのあるキーになる。
    // 学習が進むほど見た目と判定が一緒に寄る。子の背景は隠して親が多角形を描き、
    // 文字・アイコンは子のまま（当たり判定・配置は変えない）。
    private val morphSavedBackgrounds = IdentityHashMap<View, Drawable?>()
    private var morphApplied = false
    private var morphCacheKey: Int = 0
    private var morphCache: List<Pair<KeyInfo, List<AdaptiveKeyShape.Pt>>> = emptyList()
    private val morphFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val morphStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val morphPath = Path()

    /** 設定・学習の反映後に呼ぶ。オフに戻すと元の背景を復元する。 */
    fun refreshAdaptiveVisualMorph() {
        if (AdaptiveKeyShape.visualMorph && !morphApplied) {
            keyInfos.forEach { info ->
                morphSavedBackgrounds[info.view] = info.view.background
                info.view.background = null
            }
            morphApplied = true
        } else if (!AdaptiveKeyShape.visualMorph && morphApplied) {
            morphSavedBackgrounds.forEach { (view, bg) -> view.background = bg }
            morphSavedBackgrounds.clear()
            morphApplied = false
        }
        morphCacheKey = 0
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (AdaptiveKeyShape.visualMorph != morphApplied) refreshAdaptiveVisualMorph()
        if (morphApplied) drawMorphKeys(canvas)
        super.dispatchDraw(canvas)
    }

    private fun drawMorphKeys(canvas: Canvas) {
        if (width <= 0 || height <= 0 || keyInfos.isEmpty()) return
        val cacheKey = 31 * (31 * currentLayoutFingerprint.hashCode() + width) + height +
            31 * AdaptiveKeyShape.serialize().hashCode()
        if (cacheKey != morphCacheKey) {
            morphCacheKey = cacheKey
            val candidates = keyInfos
                .filter { it.view.visibility == View.VISIBLE && it.view.width > 0 && it.view.height > 0 }
                .map { info ->
                    info to AdaptiveKeyShape.KeyCandidate(
                        keyId = adaptiveScopedKeyId(info),
                        centerX = info.view.left + info.view.width / 2.0,
                        centerY = info.view.top + info.view.height / 2.0,
                        width = info.view.width.toDouble(),
                        height = info.view.height.toDouble(),
                        normalizedCenterX = (info.view.left + info.view.width / 2.0) / width,
                        normalizedCenterY = (info.view.top + info.view.height / 2.0) / height,
                        normalizedWidth = info.view.width.toDouble() / width,
                        normalizedHeight = info.view.height.toDouble() / height,
                        keyTypeName = info.keyData.keyType.toSupportedKeyType().name,
                        legacyKeyId = adaptiveKeyId(info.keyData),
                    )
                }
            val bounds = doubleArrayOf(0.0, 0.0, width.toDouble(), height.toDouble())
            val all = candidates.map { it.second }
            morphCache = candidates.map { (info, self) ->
                info to AdaptiveKeyShape.visualCellPolygon(self, all, bounds)
            }
        }
        // 隙間ゼロの直線タイルではなく、各セルを 2dp 内側へ縮めて角を
        // 丸める。隣キーとの隙間はどこも 4dp で等間隔になり、通常キーの
        // マージン（既定で片側 2dp）と揃う。塗りを全部終えてから線を引く。
        fun polygonPath(polygon: List<AdaptiveKeyShape.Pt>): Path =
            roundedCellPath(
                polygon,
                insetPx = dpToPx(2).toFloat(),
                cornerRadiusPx = dpToPx(16).toFloat(),
                reuse = morphPath,
            )
        for ((info, polygon) in morphCache) {
            if (polygon.size < 3 || info.view.visibility != View.VISIBLE) continue
            val palette = resolveKeyVisualPalette(info.keyData)
            morphFillPaint.color = if (info.view.isPressed || info.keyData.isHiLighted) {
                palette.highlightColor
            } else {
                palette.baseColor
            }
            canvas.drawPath(polygonPath(polygon), morphFillPaint)
        }
        for ((info, polygon) in morphCache) {
            if (polygon.size < 3 || info.view.visibility != View.VISIBLE) continue
            val palette = resolveKeyVisualPalette(info.keyData)
            if (customBorderEnable) {
                morphStrokePaint.color = customBorderColor
                morphStrokePaint.strokeWidth = borderWidth.toFloat().coerceAtLeast(1f)
            } else {
                morphStrokePaint.color =
                    ColorUtils.setAlphaComponent(palette.textColor, 0x33)
                morphStrokePaint.strokeWidth = dpToPx(1).toFloat().coerceAtLeast(1f)
            }
            canvas.drawPath(polygonPath(polygon), morphStrokePaint)
        }
    }

    fun setOnKeyboardActionListener(listener: OnKeyboardActionListener) {
        this.listener = listener
    }

    fun setOnFlickTextPreviewListener(listener: FlickTextPreviewListener?) {
        flickTextPreviewEmitter.listener = listener
    }

    /**
     * Updates text-producing key labels without rebuilding the keyboard or changing canonical
     * [KeyData]. This preserves active gesture recognizers, including the second Shift tap.
     */
    fun setKeyCharacterCase(characterCase: KeyCharacterCase) {
        if (keyCharacterCase == characterCase) return
        keyCharacterCase = characterCase
        keyInfos.forEach(::refreshKeyTextPresentation)
        refreshPopupTextTransformers()
    }

    fun setPopupWindowAnchorProvider(provider: (() -> View?)?) {
        popupWindowAnchorProvider = provider
        crossFlickControllers.forEach { it.setPopupOverlayHostProvider(provider) }
        tfbiControllers.forEach { it.setPopupWindowAnchorProvider(provider) }
    }

    fun setTfbiPopupPresentationMode(mode: TfbiPopupPresentationMode) {
        tfbiPopupPresentationMode = mode
        tfbiControllers.forEach { it.setPopupPresentationMode(mode) }
    }

    fun setTfbiFlickStartPositionMode(mode: TfbiFlickStartPositionMode) {
        tfbiFlickStartPositionMode = mode
        tfbiControllers.forEach { it.setTfbiFlickStartPositionMode(mode) }
    }

    fun applyPopupViewStyleSet(styleSet: FlickPopupViewStyleSet) {
        if (popupViewStyleSet.directional.skinId != styleSet.directional.skinId ||
            popupViewStyleSet.cross.skinId != styleSet.cross.skinId ||
            popupViewStyleSet.standard.skinId != styleSet.standard.skinId ||
            popupViewStyleSet.tfbi.skinId != styleSet.tfbi.skinId
        ) {
            cancelTrackedTouchState()
            cancelInputControllers()
        }
        popupViewStyleSet = FlickPopupViewStyleSet(
            directional = clampPopupStyle(styleSet.directional),
            cross = clampPopupStyle(styleSet.cross),
            standard = clampPopupStyle(styleSet.standard),
            tfbi = clampPopupStyle(styleSet.tfbi)
        )
        crossFlickControllers.forEach {
            it.applyPopupViewStyleSet(popupViewStyleSet.directional, popupViewStyleSet.cross)
        }
        tfbiControllers.forEach { it.applyPopupViewStyle(popupViewStyleSet.tfbi) }
        restoreInputControllersIfNeeded()
    }

    private fun clampPopupStyle(style: PopupViewStyle): PopupViewStyle {
        return PopupViewStyle(
            sizeScalePercent = style.sizeScalePercent.coerceIn(50, 200),
            textSizeSp = style.textSizeSp.coerceIn(8f, 48f),
            backgroundColor = style.backgroundColor,
            textColor = style.textColor,
            skinId = style.skinId
        )
    }

    fun setIndependentMultiTouchEnabled(enabled: Boolean) {
        localRuntimeGestureSettings.update(independentMultiTouchEnabled = enabled)
    }

    fun setFlickSensitivityValue(sensitivity: Int) {
        val normalized = sensitivity.coerceIn(1, 200)
        if (flickSensitivity == normalized) return
        flickSensitivity = normalized
        localRuntimeGestureSettings.update(flickSensitivity = normalized)
    }

    fun setFlickThresholdShape(shape: FlickThresholdShape) {
        localRuntimeGestureSettings.update(flickThresholdShape = shape)
    }

    /**
     * Binds this surface to the IME-wide runtime source. Existing controllers retain this View's
     * stable [gestureSessionConfigSource], so binding never recreates keys or controllers.
     */
    fun bindRuntimeGestureSettings(source: RuntimeGestureSettingsSource?) {
        runtimeGestureSettings.bind(source)
    }

    private fun resolvedFlickThresholdPx(sensitivity: Int): Float {
        return FlickGestureMath.thresholdPxForSensitivity(
            sensitivity = sensitivity,
            scaledTouchSlopPx = ViewConfiguration.get(context).scaledTouchSlop,
            sensitiveMultiplier = 1.5f,
            normalMultiplier = 3.5f,
            stableMultiplier = 4.25f
        )
    }

    fun setLongPressTimeout(timeoutMillis: Long) {
        val normalized = timeoutMillis.coerceIn(100L, 2000L)
        if (longPressTimeout == normalized) return
        longPressTimeout = normalized
        localRuntimeGestureSettings.update(longPressTimeoutMillis = normalized)
    }

    fun setDefaultTextSize(textSize: Float) {
        this.defaultTextSize = textSize
    }

    fun setFlickGuideEnabled(enabled: Boolean) {
        setFlickGuideEnabled(enabled, allowMultiCharacterLabels = false)
    }

    fun setFlickGuideEnabled(
        enabled: Boolean,
        allowMultiCharacterLabels: Boolean
    ) {
        if (
            flickGuideEnabled == enabled &&
            flickGuideAllowsMultiCharacterLabels == allowMultiCharacterLabels
        ) {
            return
        }
        flickGuideEnabled = enabled
        flickGuideAllowsMultiCharacterLabels = allowMultiCharacterLabels
        rebuildCurrentKeyboard()
    }

    fun setFlickGuideTextSizeSp(sizeSp: Float) {
        val coerced = sizeSp.coerceIn(6f, 16f)
        if (flickGuideTextSizeSp == coerced) return
        flickGuideTextSizeSp = coerced
        rebuildCurrentKeyboard()
    }

    fun setFlickGuideMaxCodePoints(maxCodePoints: Int) {
        val coerced = maxCodePoints.coerceIn(1, 4)
        if (flickGuideMaxCodePoints == coerced) return
        flickGuideMaxCodePoints = coerced
        rebuildCurrentKeyboard()
    }

    fun applyKeySizing(
        keyWidthScalePercent: Int,
        keyHeightScalePercent: Int,
        iconScalePercent: Int,
        textSizeSp: Float,
        specialKeyTextSizeSp: Float
    ) {
        val normalizedWidthScale = keyWidthScalePercent.coerceIn(0, 200)
        val normalizedHeightScale = keyHeightScalePercent.coerceIn(0, 200)
        val normalizedIconScale = iconScalePercent.coerceIn(40, 200)
        val normalizedTextSize = textSizeSp.coerceIn(8f, 32f)
        val normalizedSpecialTextSize = specialKeyTextSizeSp.coerceIn(8f, 32f)
        if (
            this.keyWidthScalePercent == normalizedWidthScale &&
            this.keyHeightScalePercent == normalizedHeightScale &&
            this.iconScalePercent == normalizedIconScale &&
            this.defaultTextSize == normalizedTextSize &&
            this.specialKeyTextSizeSp == normalizedSpecialTextSize
        ) {
            return
        }
        this.keyWidthScalePercent = normalizedWidthScale
        this.keyHeightScalePercent = normalizedHeightScale
        this.iconScalePercent = normalizedIconScale
        this.defaultTextSize = normalizedTextSize
        this.specialKeyTextSizeSp = normalizedSpecialTextSize

        rebuildCurrentKeyboard()
    }

    fun setCursorMode(enabled: Boolean) {
        isCursorMode = enabled
        if (enabled && independentMultiTouchForCurrentGesture) {
            val ownerView = dynamicKeyMap.values.firstOrNull { it.keyData == longPressOwnerKeyData }?.view
            val owner = motionTargets.entries.firstOrNull { it.value.view === ownerView } ?: motionTargets.entries.firstOrNull()
            cursorPointerId = owner?.key
            owner?.let {
                independentLastCoordinates[it.key]?.let { position -> cursorInitialX = position.first; cursorInitialY = position.second }
                motionTargets.toList().filter { target -> target.first != it.key }.forEach { (id, target) ->
                    motionTargets.remove(id)
                    val time = pointerDownTime.remove(id) ?: SystemClock.uptimeMillis()
                    val cancel = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                    try { target.view.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                    target.view.isPressed = false
                    independentLastCoordinates.remove(id)
                }
                independentTextPreviews.clear()
                cancelTextPreview()
            }
        } else if (!enabled) cursorPointerId = null
    }

    fun setVisibleKeyLabels(labels: Set<String>?) {
        visibleKeyLabels = labels
        dynamicKeyMap.values.forEach { info ->
            applyVisibleKeyFilter(info.view, info.keyData)
        }
    }

    fun applyKeyboardTheme(
        themeMode: String,
        currentNightMode: Int,
        isDynamicColorEnabled: Boolean,
        customBgColor: Int,
        customKeyColor: Int,
        customSpecialKeyColor: Int,
        customKeyTextColor: Int,
        customSpecialKeyTextColor: Int,
        liquidGlassEnable: Boolean,
        customBorderEnable: Boolean,
        customBorderColor: Int,
        liquidGlassKeyAlphaEnable: Int,
        borderWidth: Int,
        skinId: KeyboardSkinId = KeyboardSkinId.DEFAULT
    ) {
        val renderConfigurationChanged =
            this.keyboardSkinId != skinId ||
            this.themeMode != themeMode ||
                this.isNightMode !=
                (currentNightMode == Configuration.UI_MODE_NIGHT_YES) ||
                this.isDynamicColorEnabled != isDynamicColorEnabled ||
                this.customBgColor != customBgColor ||
                this.customKeyColor != customKeyColor ||
                this.customSpecialKeyColor != customSpecialKeyColor ||
                this.customKeyTextColor != customKeyTextColor ||
                this.customSpecialKeyTextColor != customSpecialKeyTextColor ||
                this.liquidGlassEnable != liquidGlassEnable ||
                this.customBorderEnable != customBorderEnable ||
                this.customBorderColor != customBorderColor ||
                this.liquidGlassKeyAlphaEnable != liquidGlassKeyAlphaEnable ||
                this.borderWidth != borderWidth
        this.keyboardSkinId = skinId
        this.themeMode = themeMode
        this.isNightMode = (currentNightMode == Configuration.UI_MODE_NIGHT_YES)
        this.isDynamicColorEnabled = isDynamicColorEnabled
        this.customBgColor = customBgColor
        this.customKeyColor = customKeyColor
        this.customSpecialKeyColor = customSpecialKeyColor
        this.customKeyTextColor = customKeyTextColor
        this.customSpecialKeyTextColor = customSpecialKeyTextColor
        this.liquidGlassEnable = liquidGlassEnable
        this.customBorderEnable = customBorderEnable
        this.customBorderColor = customBorderColor
        this.liquidGlassKeyAlphaEnable = liquidGlassKeyAlphaEnable
        this.borderWidth = borderWidth
        if (renderConfigurationChanged) {
            keyboardRenderRevision += 1
        }

        if (liquidGlassEnable) {
            this.setBackgroundColor(ColorUtils.setAlphaComponent(customBgColor, 0))
        }
    }

    private fun manipulateColor(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }

    private fun resolveKeyVisualPalette(keyData: KeyData): KeyVisualPalette {
        val skin = KeyboardSkinRegistry.find(keyboardSkinId)
        if (skin != null && skinKeyRole(keyData) == com.kazumaproject.core.ui.skin.SkinKeyRole.SPACE) {
            return KeyVisualPalette(false, skin.palette.spaceKey, skin.palette.spaceText, skin.palette.pressed)
        }
        val usesSpecialSurface = KeyVisualStyleResolver.usesSpecialSurface(keyData)
        return if (usesSpecialSurface) {
            KeyVisualPalette(
                usesSpecialSurface = true,
                baseColor = customSpecialKeyColor,
                textColor = customSpecialKeyTextColor,
                highlightColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.pressed ?: manipulateColor(customSpecialKeyColor, 1.2f)
            )
        } else {
            KeyVisualPalette(
                usesSpecialSurface = false,
                baseColor = customKeyColor,
                textColor = customKeyTextColor,
                highlightColor = KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.pressed ?: customSpecialKeyColor
            )
        }
    }

    private fun skinKeyRole(keyData: KeyData): com.kazumaproject.core.ui.skin.SkinKeyRole =
        KeyVisualStyleResolver.resolveSkinKeyRole(
            keyData,
            useModifierSurfaceForSpecialSpaceKeys = keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC
        )

    private fun defaultKeyBackgroundDrawable(keyData: KeyData, isDarkTheme: Boolean): Drawable? {
        val drawableResId = when {
            resolveKeyVisualPalette(keyData).usesSpecialSurface -> {
                if (isDarkTheme) {
                    com.kazumaproject.core.R.drawable.ten_keys_side_bg_material
                } else {
                    com.kazumaproject.core.R.drawable.ten_keys_side_bg_material_light
                }
            }

            else -> {
                if (isDarkTheme) {
                    com.kazumaproject.core.R.drawable.ten_keys_center_bg_material
                } else {
                    com.kazumaproject.core.R.drawable.ten_keys_center_bg_material_light
                }
            }
        }
        return ContextCompat.getDrawable(context, drawableResId)
    }

    /** Nearest-key input is opt-in; omitting the mode restores legacy bounds-only behavior. */
    @JvmOverloads
    @SuppressLint("ClickableViewAccessibility")
    fun setKeyboard(layout: KeyboardLayout, hitTestMode: KeyHitTestMode = KeyHitTestMode.KEY_BOUNDS) {
        setKeyHitTestMode(hitTestMode)
        setKeyboard(layout, forceRebuild = false)
    }

    /** Changes hit testing without rebuilding the current keyboard layout. */
    fun setKeyHitTestMode(hitTestMode: KeyHitTestMode) {
        if (keyHitTestMode != hitTestMode) {
            cancelTrackedTouchState()
            doubleTapActionDispatcher.cancel()
        }
        keyHitTestMode = hitTestMode
    }

    private fun rebuildCurrentKeyboard() {
        currentLayout?.let { setKeyboard(it, forceRebuild = true) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setKeyboard(layout: KeyboardLayout, forceRebuild: Boolean) {
        val expectedChildCount = if (layout.items.isNotEmpty()) {
            layout.items.size
        } else {
            layout.keys.size
        }
        if (
            !forceRebuild &&
            currentLayout == layout &&
            renderedKeyboardRenderRevision == keyboardRenderRevision &&
            childCount == expectedChildCount
        ) {
            Log.d("FlickKeyboardView", "setKeyboard (Reuse Existing Views)")
            cancelTrackedTouchState()
            restoreInputControllersIfNeeded()
            return
        }
        Log.d("FlickKeyboardView", "setKeyboard (Full Rebuild)")

        doubleTapActionDispatcher.cancel()
        cancelTrackedTouchState()
        listener?.onLongPressActionCanceled(KeyAction.Cancel)

        cancelInputControllers()
        removeAllViews()

        keyInfos.clear()
        morphSavedBackgrounds.clear()
        morphApplied = false
        morphCacheKey = 0
        dynamicKeyMap.clear()
        canonicalGuideLabels.clear()
        currentLayout = layout
        currentLayoutFingerprint = layoutFingerprint(layout)

        columnCount = if (layout.items.isNotEmpty()) layout.columnUnitCount else layout.columnCount
        rowCount = if (layout.items.isNotEmpty()) layout.rowUnitCount else layout.rowCount
        isFocusable = false

        if (layout.items.isNotEmpty()) {
            layout.items.forEach { item ->
                when (item) {
                    is KeyItem -> addKeyItem(item)
                    is SpacerItem -> addSpacerItem(item)
                }
            }
        } else {
            layout.keys.forEach { keyData ->
                addKeyItem(
                    KeyItem(
                        id = keyData.keyId
                            ?: "legacy_${keyData.row}_${keyData.column}_${keyData.label}",
                        keyData = keyData,
                        placement = GridPlacement(
                            rowUnits = keyData.row,
                            columnUnits = keyData.column,
                            rowSpanUnits = keyData.rowSpan,
                            columnSpanUnits = keyData.colSpan
                        )
                    )
                )
            }
        }
        renderedKeyboardRenderRevision = keyboardRenderRevision
        controllerRebindPending = false
    }

    private fun addKeyItem(item: KeyItem) {
        val keyData = item.keyData
        val index = childCount
        val keyView = createKeyView(keyData)
        if (displayOnly) {
            keyView.isClickable = false
            keyView.isFocusable = false
            keyView.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        keyView.layoutParams = createLayoutParams(item.placement, keyData)
        val controller = attachKeyBehavior(keyView, keyData, item.id)
        applyVisibleKeyFilter(keyView, keyData)

        val info = KeyInfo(keyView, keyData, controller, index, item.id)
        keyInfos += info
        keyData.keyId?.let { id ->
            dynamicKeyMap[id] = info
        }

        addView(keyView)
    }

    private fun applyVisibleKeyFilter(keyView: View, keyData: KeyData) {
        val labels = visibleKeyLabels ?: run {
            keyView.visibility = View.VISIBLE
            keyView.isEnabled = true
            return
        }
        val isVisible = keyData.label in labels
        keyView.visibility = if (isVisible) View.VISIBLE else View.INVISIBLE
        keyView.isEnabled = isVisible
    }

    private fun addSpacerItem(item: SpacerItem) {
        val spacer = Space(context).apply {
            isClickable = false
            isFocusable = false
            isEnabled = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        spacer.layoutParams = createLayoutParams(item.placement)
        addView(spacer)
    }

    fun updateDynamicKey(keyId: String, stateIndex: Int) {
        val info = dynamicKeyMap[keyId] ?: return
        val states = info.keyData.dynamicStates ?: return
        val newState = states.getOrNull(stateIndex) ?: states.firstOrNull() ?: return

        val dynamicStateKeyData = info.keyData.copy(
            label = newState.label ?: "",
            action = newState.action,
            drawableResId = newState.drawableResId
        )
        val newKeyData = dynamicStateKeyData
        if (info.keyData == newKeyData) return

        val oldView = info.view
        val newViewIsIcon = shouldRenderKeyAsImage(newKeyData)
        val newViewIsText = !newViewIsIcon

        val oldViewIsIcon = oldView is AppCompatImageButton
        val oldViewIsText = !oldViewIsIcon

        val needsNewView = (oldViewIsIcon && newViewIsText) || (oldViewIsText && newViewIsIcon)

        detachKeyBehavior(info.controller)
        (oldView as? AutoSizeButton)?.let(canonicalGuideLabels::remove)

        val newView: View
        if (needsNewView) {
            newView = createKeyView(newKeyData)
            newView.layoutParams = oldView.layoutParams
            removeViewAt(info.index)
            addView(newView, info.index)
        } else {
            Log.d("FlickKeyboardView", "updateDynamicKey: Updating View for $keyId")
            newView = oldView
            updateKeyVisuals(newView, newKeyData)
        }

        val newController = attachKeyBehavior(newView, newKeyData, info.itemId)

        info.view = newView
        info.keyData = newKeyData
        info.controller = newController
        if (morphApplied && newView !== oldView) {
            morphSavedBackgrounds[newView] = newView.background
            newView.background = null
            morphCacheKey = 0
            invalidate()
        }
    }

    fun updateKeyIconByAction(action: KeyAction, @DrawableRes drawableResId: Int) {
        dynamicKeyMap.values
            .filter { it.keyData.action == action }
            .filter { !KeyIconResolver.hasIconOverride(it.keyData) }
            .forEach { info ->
                if (info.view is AppCompatImageButton) {
                    (info.view as AppCompatImageButton).apply {
                        KeyboardFontGlyphDrawable.setImageResource(this, drawableResId, keyboardFontSnapshot)
                        applyImageButtonTint(this, info.keyData.copy(drawableResId = drawableResId))
                    }
                }
            }
    }

    private fun refreshKeyTextPresentation(info: KeyInfo) {
        val button = info.view as? AutoSizeButton ?: return
        val guideLabels = canonicalGuideLabels[button]
        updateKeyVisuals(button, info.keyData)
        if (guideLabels != null) {
            applyDisplayedGuideLabels(button, info.keyData, guideLabels)
        }
    }

    private fun refreshPopupTextTransformers() {
        val transform = ::transformInputTextForDisplay
        crossFlickControllers.forEach { it.setInputTextTransform(transform) }
        tfbiControllers.forEach { it.setInputTextTransform(transform) }
    }

    private fun transformInputTextForDisplay(text: String): String =
        keyCharacterCase.transformAsciiLetters(text)

    private fun shouldTransformMainLabel(keyData: KeyData): Boolean {
        if (keyData.action is KeyAction.Text) return true
        return !keyData.isSpecialKey && keyData.keyType != KeyType.NORMAL
    }

    /** Standard mode labels use the same text sizing as other special keys. */
    private fun modeSwitchLabelForDisplay(keyData: KeyData): String? {
        if (!KeyIconResolver.hasIcon(keyData) || KeyIconResolver.hasIconOverride(keyData)) {
            return null
        }
        return when (keyData.drawableResId) {
            com.kazumaproject.core.R.drawable.input_mode_english_custom -> "ABC"
            com.kazumaproject.core.R.drawable.input_mode_number_select_custom -> "123"
            com.kazumaproject.core.R.drawable.input_mode_japanese_select_custom -> "あいう"
            else -> null
        }
    }

    private fun shouldRenderKeyAsImage(keyData: KeyData): Boolean =
        KeyIconResolver.hasIcon(keyData) && modeSwitchLabelForDisplay(keyData) == null

    private fun keyLabelForDisplay(keyData: KeyData): String {
        modeSwitchLabelForDisplay(keyData)?.let { return it }
        val canonicalLabel = KeyIconResolver.resolvedLabelForRendering(keyData)
        return if (shouldTransformMainLabel(keyData)) {
            transformInputTextForDisplay(canonicalLabel)
        } else {
            canonicalLabel
        }
    }

    private fun transformGuideLabels(
        labels: AutoSizeButton.FlickGuideLabels
    ): AutoSizeButton.FlickGuideLabels = labels.copy(
        tap = transformInputTextForDisplay(labels.tap),
        up = transformInputTextForDisplay(labels.up),
        upRight = transformInputTextForDisplay(labels.upRight),
        right = transformInputTextForDisplay(labels.right),
        downRight = transformInputTextForDisplay(labels.downRight),
        down = transformInputTextForDisplay(labels.down),
        downLeft = transformInputTextForDisplay(labels.downLeft),
        left = transformInputTextForDisplay(labels.left),
        upLeft = transformInputTextForDisplay(labels.upLeft)
    )

    /**
     * 100 = デフォルト margin
     * 200 = margin 0
     * 0   = margin 2倍
     */
    private fun getScaledHorizontalMarginPx(baseMarginDp: Int): Int {
        val percent = keyWidthScalePercent.coerceIn(0, 200)
        val marginFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        val marginDp = baseMarginDp * marginFactor
        // スケール最大でも隙間ゼロにはしない（角丸が見える狭い隙間を残す）。
        return dpToPx(marginDp.roundToInt()).coerceAtLeast(dpToPx(1))
    }

    /**
     * 100 = デフォルト margin
     * 200 = margin 0
     * 0   = margin 2倍
     */
    private fun getScaledVerticalMarginPx(baseMarginDp: Int): Int {
        val percent = keyHeightScalePercent.coerceIn(0, 200)
        val marginFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        val marginDp = baseMarginDp * marginFactor
        // スケール最大でも隙間ゼロにはしない（角丸が見える狭い隙間を残す）。
        return dpToPx(marginDp.roundToInt()).coerceAtLeast(dpToPx(1))
    }

    private fun createLayoutParams(
        placement: GridPlacement,
        keyData: KeyData? = null
    ): LayoutParams {
        return LayoutParams().apply {
            rowSpec = spec(
                placement.rowUnits,
                placement.rowSpanUnits,
                FILL,
                placement.rowSpanUnits.toFloat()
            )
            columnSpec = spec(
                placement.columnUnits,
                placement.columnSpanUnits,
                FILL,
                placement.columnSpanUnits.toFloat()
            )
            width = 0
            height = 0

            if (keyData != null) {
                // 縦横・特殊キーとも同じマージンにして、キー間の隙間を
                // 等間隔にする（既定スケール160で片側2dp、隙間4dp）。
                val baseHorizontalMarginDp = 4
                val baseVerticalMarginDp = 4

                setMargins(
                    getScaledHorizontalMarginPx(baseHorizontalMarginDp),
                    getScaledVerticalMarginPx(baseVerticalMarginDp),
                    getScaledHorizontalMarginPx(baseHorizontalMarginDp),
                    getScaledVerticalMarginPx(baseVerticalMarginDp)
                )
            }
        }
    }

    private fun getSpecialKeyTextSizeSp(): Float {
        return specialKeyTextSizeSp.coerceIn(8f, 32f)
    }

    private fun getKeyTextSizeSp(keyData: KeyData): Float {
        return if (keyData.isSpecialKey) {
            getSpecialKeyTextSizeSp()
        } else {
            defaultTextSize
        }
    }

    private fun getSpecialIconTargetSizePx(keyData: KeyData): Float {
        val baseTextSizePx = spToPx(SPECIAL_KEY_BASE_TEXT_SIZE_SP).toFloat()
        val iconScale = iconScalePercent / 100f
        val extraScale = if (shouldUseLargeImageButtonIcon(keyData)) {
            INPUT_MODE_SWITCH_ICON_SIZE_MULTIPLIER
        } else {
            1f
        }
        return baseTextSizePx * SPECIAL_ICON_TO_TEXT_RATIO * iconScale * extraScale
    }

    private fun shouldUseLargeImageButtonIcon(keyData: KeyData): Boolean {
        return when (keyData.action) {
            KeyAction.SwitchToNumberLayout,
            KeyAction.SwitchToEnglishLayout,
            KeyAction.SwitchToKanaLayout -> true

            else -> keyData.label in setOf("SwitchToNumber", "SwitchToEnglish", "SwitchToKana")
        }
    }

    private fun applyImageButtonSizing(button: AppCompatImageButton, keyData: KeyData) {
        button.scaleType = android.widget.ImageView.ScaleType.MATRIX
        button.imageMatrix = Matrix()
        button.setPadding(0, 0, 0, 0)

        button.post {
            updateImageButtonMatrix(button, keyData)
        }
    }

    private fun applyImageButtonTint(button: AppCompatImageButton, keyData: KeyData) {
        if (
            themeMode == "custom" &&
            keyData.isSpecialKey &&
            KeyIconResolver.shouldTintIcon(keyData)
        ) {
            button.setColorFilter(resolveKeyVisualPalette(keyData).textColor)
        } else if (
            themeMode != "custom" &&
            KeyVisualStyleResolver.usesSpecialSurface(keyData) &&
            KeyIconResolver.shouldTintIcon(keyData)
        ) {
            // Default theme special keys are dark gray; the icon must be white.
            button.setColorFilter(SpecialKeyColors.TEXT)
        } else if (themeMode != "custom" && keyboardSkinId == KeyboardSkinId.DEFAULT &&
            KeyIconResolver.shouldTintIcon(keyData)
        ) {
            // Normal keys are neutral gray now; tint icons to match the label
            // instead of leaving the drawable's own (tinted) color.
            button.setColorFilter(
                ContextCompat.getColor(context, com.kazumaproject.core.R.color.normal_key_text)
            )
        } else {
            button.clearColorFilter()
        }
    }

    private fun updateImageButtonMatrix(button: AppCompatImageButton, keyData: KeyData) {
        val drawable = button.drawable ?: return

        val drawableWidth = drawable.intrinsicWidth.toFloat()
        val drawableHeight = drawable.intrinsicHeight.toFloat()

        if (drawableWidth <= 0f || drawableHeight <= 0f) return

        val availableWidth = (button.width - button.paddingLeft - button.paddingRight).toFloat()
        val availableHeight = (button.height - button.paddingTop - button.paddingBottom).toFloat()

        if (availableWidth <= 0f || availableHeight <= 0f) return

        val customFontTextScale = if (
            keyData.isSpecialKey && drawable is KeyboardFontGlyphDrawable && drawable.usesCustomFont
        ) {
            getSpecialKeyTextSizeSp() / SPECIAL_KEY_BASE_TEXT_SIZE_SP
        } else {
            1f
        }
        val targetContentSizePx = getSpecialIconTargetSizePx(keyData) * customFontTextScale

        val baseScale = minOf(
            targetContentSizePx / drawableWidth,
            targetContentSizePx / drawableHeight
        )

        val maxFitScale = minOf(
            availableWidth / drawableWidth,
            availableHeight / drawableHeight
        )

        val finalScale = minOf(baseScale, maxFitScale)

        val dx = (availableWidth - drawableWidth * finalScale) / 2f + button.paddingLeft
        val dy = (availableHeight - drawableHeight * finalScale) / 2f + button.paddingTop

        val matrix = Matrix().apply {
            postScale(finalScale, finalScale)
            postTranslate(dx, dy)
        }

        button.imageMatrix = matrix
        button.invalidate()
    }

    private fun buildKeyLabelSpannable(label: String, textSizeSp: Float): SpannableString {
        val parts = label.split("\n", limit = 2)
        val primaryText = parts[0]
        val secondaryText = parts.getOrNull(1) ?: ""
        val spannable = SpannableString(label)
        val primarySizePx = spToPx(textSizeSp)
        val secondarySizePx = spToPx((textSizeSp * 0.625f).coerceAtLeast(8f))

        spannable.setSpan(
            AbsoluteSizeSpan(primarySizePx),
            0,
            primaryText.length,
            Spannable.SPAN_INCLUSIVE_INCLUSIVE
        )

        if (secondaryText.isNotEmpty()) {
            spannable.setSpan(
                AbsoluteSizeSpan(secondarySizePx),
                primaryText.length + 1,
                label.length,
                Spannable.SPAN_INCLUSIVE_INCLUSIVE
            )
        }

        return spannable
    }

    private fun applyButtonText(button: AutoSizeButton, keyData: KeyData) {
        val targetTextSizeSp = getKeyTextSizeSp(keyData)
        val label = keyLabelForDisplay(keyData)

        button.maxLines = if (modeSwitchLabelForDisplay(keyData) != null) 1 else Int.MAX_VALUE
        button.setDefaultTextSize(targetTextSizeSp)
        button.setFlickGuideTextSizeSp(flickGuideTextSizeSp)
        button.setFlickGuideLabels(null)
        button.contentDescription = label

        if (label.contains("\n")) {
            button.maxLines = 2
            button.setLineSpacing(0f, 0.9f)
            button.setPadding(0, dpToPx(4), 0, dpToPx(4))
            button.gravity = Gravity.CENTER
            button.text = buildKeyLabelSpannable(label, targetTextSizeSp)
        } else {
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetTextSizeSp)
            button.text = label
            button.gravity = Gravity.CENTER
        }

        button.refreshTextSize()
    }

    private fun extractInputMap(actionMap: Map<FlickDirection, FlickAction>): Map<FlickDirection, String> {
        return actionMap.mapValues { (_, flickAction) ->
            (flickAction as? FlickAction.Input)?.char ?: ""
        }
    }

    private fun extractFlickLongPressMap(
        actionMap: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>?
    ): Map<TfbiFlickDirection, String> {
        return actionMap.orEmpty().mapNotNull { (direction, innerMap) ->
            innerMap[direction]
                ?.takeIf { it.isNotEmpty() }
                ?.let { output -> direction to output }
        }.toMap()
    }

    private fun textOutputFromAction(action: KeyAction?): String {
        return when (action) {
            is KeyAction.Text -> action.text
            is KeyAction.InputText -> action.text
            else -> ""
        }
    }

    private fun getGuideLabels(stringMap: Map<FlickDirection, String>): AutoSizeButton.FlickGuideLabels {
        val tap = sanitizeGuideText(stringMap[FlickDirection.TAP] ?: "") ?: ""
        val left = sanitizeGuideText(
            stringMap[FlickDirection.UP_LEFT_FAR]
                ?: stringMap[FlickDirection.UP_LEFT]
                ?: stringMap.entries.firstOrNull { it.key.name.contains("LEFT") }?.value
                ?: ""
        ) ?: ""
        val right = sanitizeGuideText(
            stringMap[FlickDirection.UP_RIGHT_FAR]
                ?: stringMap[FlickDirection.UP_RIGHT]
                ?: stringMap.entries.firstOrNull { it.key.name.contains("RIGHT") }?.value
                ?: ""
        ) ?: ""
        val down = sanitizeGuideText(
            stringMap[FlickDirection.DOWN]
                ?: stringMap.entries.firstOrNull { it.key.name.contains("DOWN") }?.value
                ?: ""
        ) ?: ""
        val up = sanitizeGuideText(stringMap[FlickDirection.UP] ?: "") ?: ""

        return AutoSizeButton.FlickGuideLabels(
            tap = tap,
            up = up,
            right = right,
            down = down,
            left = left
        )
    }

    private fun sanitizeGuideText(value: String): String? {
        return FlickGuideLabelMapper.sanitizeGuideText(value, flickGuideMaxCodePoints)
    }

    private fun getGuideTextColor(keyData: KeyData): Int {
        return when {
            themeMode == "custom" -> resolveKeyVisualPalette(keyData).textColor
            KeyVisualStyleResolver.usesSpecialSurface(keyData) -> SpecialKeyColors.TEXT
            keyboardSkinId == KeyboardSkinId.DEFAULT ->
                ContextCompat.getColor(context, com.kazumaproject.core.R.color.normal_key_text)
            else -> context.getColorFromAttr(R.attr.colorOnSurface)
        }
    }

    private fun applyGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        stringMap: Map<FlickDirection, String>
    ) {
        applyResolvedGuideLabels(button, keyData, getGuideLabels(stringMap))
    }

    private fun applyTwoStepGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        twoStepMap: Map<TfbiFlickDirection, Map<TfbiFlickDirection, String>>
    ) {
        applyResolvedGuideLabels(
            button,
            keyData,
            FlickGuideLabelMapper.buildTwoStepRootGuideLabels(
                twoStepMap,
                flickGuideMaxCodePoints
            )
        )
    }

    private fun applyResolvedGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        labels: AutoSizeButton.FlickGuideLabels
    ) {
        val singleCharacterLabel = isSingleGuideCharacter(keyData.label)
        val eligibleMultiCharacterLabel =
            flickGuideAllowsMultiCharacterLabels && !keyData.isSpecialKey
        if (
            !flickGuideEnabled ||
            (!singleCharacterLabel && !eligibleMultiCharacterLabel) ||
            !labels.hasVisibleGuides()
        ) {
            canonicalGuideLabels.remove(button)
            button.setFlickGuideLabels(null)
            return
        }

        canonicalGuideLabels[button] = labels
        applyDisplayedGuideLabels(button, keyData, labels)
    }

    private fun applyDisplayedGuideLabels(
        button: AutoSizeButton,
        keyData: KeyData,
        canonicalLabels: AutoSizeButton.FlickGuideLabels
    ) {
        val labels = transformGuideLabels(canonicalLabels)
        val singleCharacterLabel = isSingleGuideCharacter(keyData.label)
        val eligibleMultiCharacterLabel =
            flickGuideAllowsMultiCharacterLabels && !keyData.isSpecialKey
        if (!singleCharacterLabel && eligibleMultiCharacterLabel && labels.tap.isNotEmpty()) {
            button.maxLines = 1
            button.setLineSpacing(0f, 1f)
            button.text = labels.tap
            button.refreshTextSize()
        }
        button.setFlickGuideLabels(labels, getGuideTextColor(keyData))
    }

    private fun isSingleGuideCharacter(value: String): Boolean {
        return value.isNotEmpty() && value.codePointCount(0, value.length) == 1
    }

    private fun getScaledHorizontalInsetDp(baseInsetDp: Int): Int {
        val percent = keyWidthScalePercent.coerceIn(0, 200)
        val insetFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        return (baseInsetDp * insetFactor).roundToInt()
    }

    private fun getScaledVerticalInsetDp(baseInsetDp: Int): Int {
        val percent = keyHeightScalePercent.coerceIn(0, 200)
        val insetFactor = ((200f - percent) / 100f).coerceIn(0f, 2f)
        return (baseInsetDp * insetFactor).roundToInt()
    }

    private fun createKeyView(keyData: KeyData): View {
        // 隙間はレイアウトマージン（縦横同値）だけで作る。背景側で
        // 縦横違うインセットを足すと隙間が不揃いになるので足さない。
        val leftInset = 0
        val topInset = 0
        val rightInset = 0
        val bottomInset = 0

        val isDarkTheme = context.isDarkThemeOn()
        val commonCornerRadius = dpToPx(16).toFloat()
        val visualPalette = resolveKeyVisualPalette(keyData)

        val keyView: View = if (shouldRenderKeyAsImage(keyData)) {
            AppCompatImageButton(context).apply {
                isFocusable = false
                elevation = 0f
                KeyIconResolver.setImage(this, keyData)
                contentDescription = keyData.label
                scaleType = android.widget.ImageView.ScaleType.MATRIX

                applyImageButtonSizing(this, keyData)

                // custom（枠なし）は直後に neumorph へ差し替えるので、
                // 捨てる既定背景をキーごとに inflate しない。
                if (themeMode != "custom" || customBorderEnable) {
                    val originalBg = defaultKeyBackgroundDrawable(keyData, isDarkTheme)
                    background = android.graphics.drawable.InsetDrawable(
                        originalBg,
                        leftInset,
                        topInset,
                        rightInset,
                        bottomInset
                    )
                }

                addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    updateImageButtonMatrix(this, keyData)
                }

                if (keyData.isHiLighted) {
                    isPressed = true
                }

                when (themeMode) {
                    "custom" -> {
                        if (customBorderEnable) {
                            setDrawableSolidColor(visualPalette.baseColor)
                            setBorder(customBorderColor, borderWidth)
                        } else {
                            val neumorphDrawable = getDynamicNeumorphDrawable(
                                baseColor = visualPalette.baseColor,
                                radius = commonCornerRadius,
                                role = skinKeyRole(keyData)
                            )

                            val segmentedDrawable = SegmentedBackgroundDrawable(
                                label = "",
                                baseColor = Color.TRANSPARENT,
                                highlightColor = visualPalette.highlightColor,
                                textColor = visualPalette.textColor,
                                cornerRadius = commonCornerRadius
                            )

                            val layerDrawable =
                                LayerDrawable(arrayOf(neumorphDrawable, segmentedDrawable))
                            val innerInsetHorizontal = dpToPx(getScaledHorizontalInsetDp(2))
                            val innerInsetVertical = dpToPx(getScaledVerticalInsetDp(2))
                            layerDrawable.setLayerInset(
                                1,
                                innerInsetHorizontal,
                                innerInsetVertical,
                                innerInsetHorizontal,
                                innerInsetVertical
                            )
                            background = layerDrawable
                        }
                    }
                }
                applyImageButtonTint(this, keyData)

                if (liquidGlassEnable) {
                    setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }
        } else {
            AutoSizeButton(context).apply {
                isFocusable = false
                isAllCaps = false
                elevation = 0f

                applyButtonText(this, keyData)
                if (themeMode != "custom" && keyboardSkinId == KeyboardSkinId.DEFAULT) {
                    // Default theme: special keys are dark gray + white, normal
                    // keys are neutral gray + normal_key_text (no dynamic tint).
                    setTextColor(
                        if (visualPalette.usesSpecialSurface) SpecialKeyColors.TEXT
                        else ContextCompat.getColor(
                            context, com.kazumaproject.core.R.color.normal_key_text
                        )
                    )
                }
                isPressed = keyData.isHiLighted

                val originalBg: Drawable? =
                    if (themeMode == "custom" && !customBorderEnable) {
                        null
                    } else {
                        defaultKeyBackgroundDrawable(keyData, isDarkTheme)
                    }

                originalBg?.let {
                    val insetBg = android.graphics.drawable.InsetDrawable(
                        it,
                        leftInset,
                        topInset,
                        rightInset,
                        bottomInset
                    )
                    background = insetBg
                }

                when (themeMode) {
                    "custom" -> {
                        if (customBorderEnable) {
                            setDrawableSolidColor(visualPalette.baseColor)
                            setTextColor(visualPalette.textColor)
                            setBorder(customBorderColor, borderWidth)
                        } else {
                            val neumorphDrawable = getDynamicNeumorphDrawable(
                                baseColor = visualPalette.baseColor,
                                radius = commonCornerRadius,
                                role = skinKeyRole(keyData)
                            )

                            val segmentedDrawable = SegmentedBackgroundDrawable(
                                label = "",
                                baseColor = Color.TRANSPARENT,
                                highlightColor = visualPalette.highlightColor,
                                textColor = visualPalette.textColor,
                                cornerRadius = commonCornerRadius
                            )

                            val layerDrawable =
                                LayerDrawable(arrayOf(neumorphDrawable, segmentedDrawable))
                            val inset = dpToPx(2)
                            layerDrawable.setLayerInset(1, inset, inset, inset, inset)

                            background = layerDrawable
                            setTextColor(visualPalette.textColor)
                        }
                    }
                }

                if (liquidGlassEnable) {
                    setDrawableAlpha(liquidGlassKeyAlphaEnable)
                }
            }
        }

        return keyView
    }

    private fun getDynamicNeumorphDrawable(baseColor: Int, radius: Float,
            role: com.kazumaproject.core.ui.skin.SkinKeyRole =
                com.kazumaproject.core.ui.skin.SkinKeyRole.CHARACTER): Drawable {
        KeyboardSkinRegistry.find(keyboardSkinId)?.let { return it.keyDrawable(resources, role = role) }
        val highlightColor = manipulateColor(baseColor, 1.2f)
        val shadowColor = manipulateColor(baseColor, 0.8f)

        val offset = dpToPx(4)
        val padding = dpToPx(2)

        val shadowDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(shadowColor)
        }

        val highlightDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(highlightColor)
        }

        val surfaceDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(baseColor)
        }

        val idleLayer = LayerDrawable(arrayOf(shadowDrawable, highlightDrawable, surfaceDrawable))
        idleLayer.setLayerInset(0, offset, offset, 0, 0)
        idleLayer.setLayerInset(1, 0, 0, offset, offset)
        idleLayer.setLayerInset(2, padding, padding, padding, padding)

        val pressedDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(manipulateColor(baseColor, 0.95f))
        }

        val pressedLayer = LayerDrawable(arrayOf(pressedDrawable))
        pressedLayer.setLayerInset(0, padding, padding, padding, padding)

        val stateList = android.graphics.drawable.StateListDrawable()
        stateList.addState(intArrayOf(android.R.attr.state_pressed), pressedLayer)
        stateList.addState(intArrayOf(), idleLayer)

        return stateList
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachKeyBehavior(
        keyView: View,
        keyData: KeyData,
        itemId: String = "",
    ): Any? {
        if (displayOnly) return null
        val layout = currentLayout ?: return null

        when (keyData.keyType.toSupportedKeyType()) {

            KeyType.CROSS_FLICK -> {
                val rawFlickActionMap =
                    keyData.keyId?.let { layout.flickKeyMaps[it] }?.firstOrNull()
                        ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                // 特殊キーの dynamicStates は updateDynamicKey で keyData.action を更新するので、
                // attach 時に必ず現在の keyData.action を TAP に反映させる。
                val flickActionMap = rawFlickActionMap?.refreshSpecialKeyTap(keyData)
                Log.d("FlickKeyboardView KeyType.CROSS_FLICK", "$flickActionMap")
                if (flickActionMap != null) {
                    val displayFlickActionMap = flickActionMap
                    val controller = CrossFlickInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        setPopupOverlayHostProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyleSet(
                            popupViewStyleSet.directional,
                            popupViewStyleSet.cross
                        )
                        this.listener = object : CrossFlickInputController.CrossFlickListener {
                            override fun onPress(action: KeyAction) {
                                onPress(action, FlickDirection.TAP)
                            }

                            override fun onPress(action: KeyAction, direction: FlickDirection) {
                                this@FlickKeyboardView.listener?.onPress(action)
                            }

                            override fun onFlick(action: KeyAction, isFlick: Boolean) {
                                onFlickCommitted(
                                    fallbackAction = action,
                                    isFlick = isFlick,
                                    direction = if (isFlick) FlickDirection.UP else FlickDirection.TAP
                                )
                            }

                            override fun onFlick(
                                action: KeyAction,
                                isFlick: Boolean,
                                direction: FlickDirection
                            ) {
                                onFlickCommitted(action, isFlick, direction)
                            }

                            override fun onFlickCommitted(
                                fallbackAction: KeyAction?,
                                isFlick: Boolean,
                                direction: FlickDirection
                            ) {
                                fallbackAction?.let { action ->
                                    dispatchCommittedKeyAction(keyData, action, isFlick)
                                }
                            }

                            override fun onFlickLongPress(action: KeyAction) {
                                if (action !is KeyAction.Text) {
                                    doubleTapActionDispatcher.interrupt()
                                    longPressOwnerKeyData = keyData
                                    this@FlickKeyboardView.listener?.onFlickActionLongPress(action)
                                }
                            }

                            override fun onFlickUpAfterLongPress(
                                action: KeyAction,
                                isFlick: Boolean
                            ) {
                                if (action !is KeyAction.Text) {
                                    doubleTapActionDispatcher.interrupt()
                                    this@FlickKeyboardView.listener?.onFlickActionUpAfterLongPress(
                                        action, isFlick = isFlick
                                    )
                                }
                            }

                            override fun onFlickLongPressCanceled(
                                action: KeyAction,
                                direction: FlickDirection
                            ) {
                                if (action !is KeyAction.Text) {
                                    this@FlickKeyboardView.listener?.onLongPressActionCanceled(
                                        action
                                    )
                                }
                            }
                        }

                        attach(keyView, displayFlickActionMap)
                    }

                    when (themeMode) {
                        "custom" -> {
                            controller.setPopupColors(
                                FlickPopupColorTheme(
                                    segmentColor = customSpecialKeyColor,
                                    segmentHighlightGradientStartColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    segmentHighlightGradientEndColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    centerGradientStartColor = customSpecialKeyColor,
                                    centerGradientEndColor = customSpecialKeyColor,
                                    centerHighlightGradientStartColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    centerHighlightGradientEndColor = manipulateColor(
                                        customSpecialKeyColor,
                                        1.2f
                                    ),
                                    separatorColor = customSpecialKeyTextColor,
                                    textColor = customSpecialKeyTextColor
                                )
                            )
                        }
                    }

                    controller.setAdaptiveIdentity(
                        adaptiveScopedKeyId(itemId, keyData),
                        adaptiveKeyId(keyData),
                        keyData.keyType.toSupportedKeyType().name,
                    )
                    crossFlickControllers.add(controller)
                    return controller
                }
            }

            KeyType.PETAL_FLICK -> {
                val flickActionMap = layout.flickKeyMaps[keyData.keyId]?.firstOrNull()
                    ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
                Log.d("FlickKeyboardView KeyType.PETAL_FLICK", "$flickActionMap")
                if (flickActionMap != null) {
                    val controller = CrossFlickInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        setPopupOverlayHostProvider(popupWindowAnchorProvider)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyleSet(
                            popupViewStyleSet.directional,
                            popupViewStyleSet.cross
                        )
                        val isDarkTheme = context.isDarkThemeOn()
                        val secondaryColor =
                            context.getColorFromAttr(R.attr.colorSecondaryContainer)
                        val surfaceContainerLow =
                            context.getColorFromAttr(R.attr.colorSurfaceContainerLow)
                        val surfaceContainerHighest =
                            if (isDarkTheme) {
                                context.getColorFromAttr(R.attr.colorSurfaceContainerHighest)
                            } else {
                                context.getColorFromAttr(R.attr.colorSurface)
                            }
                        val textColor =
                            context.getColor(com.kazumaproject.core.R.color.keyboard_icon_color)

                        val dynamicColorTheme = when (themeMode) {
                            "default" -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerHighest,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )

                            "custom" -> FlickPopupColorTheme(
                                segmentColor = customSpecialKeyColor,
                                segmentHighlightGradientStartColor = customSpecialKeyColor,
                                segmentHighlightGradientEndColor = customSpecialKeyColor,
                                centerGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                centerHighlightGradientStartColor = manipulateColor(
                                    customSpecialKeyColor,
                                    1.2f
                                ),
                                centerHighlightGradientEndColor = manipulateColor(
                                    customSpecialKeyColor,
                                    0.8f
                                ),
                                separatorColor = customSpecialKeyTextColor,
                                textColor = customSpecialKeyTextColor
                            )

                            else -> FlickPopupColorTheme(
                                segmentColor = surfaceContainerHighest,
                                segmentHighlightGradientStartColor = secondaryColor,
                                segmentHighlightGradientEndColor = secondaryColor,
                                centerGradientStartColor = surfaceContainerHighest,
                                centerGradientEndColor = surfaceContainerLow,
                                centerHighlightGradientStartColor = secondaryColor,
                                centerHighlightGradientEndColor = secondaryColor,
                                separatorColor = textColor,
                                textColor = textColor
                            )
                        }

                        setPopupColors(dynamicColorTheme)
                        this.listener = object : CrossFlickInputController.CrossFlickListener {
                            override fun onPress(action: KeyAction) {
                                when (action) {
                                    is KeyAction.Text -> notifyTextPress(keyData, action.text)
                                    else -> this@FlickKeyboardView.listener?.onPress(action)
                                }
                            }

                            override fun onFlick(action: KeyAction, isFlick: Boolean) {
                                dispatchCommittedKeyAction(keyData, action, isFlick)
                            }

                            override fun onFlick(
                                action: KeyAction,
                                isFlick: Boolean,
                                direction: FlickDirection,
                                isLongPress: Boolean
                            ) {
                                dispatchCommittedKeyAction(
                                    keyData = keyData,
                                    action = action,
                                    isFlick = isFlick,
                                    isLongPress = isLongPress,
                                )
                            }

                            override fun onTextSelectionChanged(
                                text: String?,
                                isFlick: Boolean
                            ) = updateTextPreview(keyData, text, isFlick)

                            override fun onCanceled() = cancelTextPreview(keyData)

                            override fun onFlickLongPress(action: KeyAction) {
                                if (action !is KeyAction.Text) {
                                    doubleTapActionDispatcher.interrupt()
                                    longPressOwnerKeyData = keyData
                                    this@FlickKeyboardView.listener?.onFlickActionLongPress(action)
                                }
                            }

                            override fun onFlickUpAfterLongPress(
                                action: KeyAction,
                                isFlick: Boolean
                            ) {
                                if (action !is KeyAction.Text) {
                                    doubleTapActionDispatcher.interrupt()
                                    this@FlickKeyboardView.listener?.onFlickActionUpAfterLongPress(
                                        action,
                                        isFlick
                                    )
                                }
                            }

                            override fun onFlickLongPressCanceled(
                                action: KeyAction,
                                direction: FlickDirection
                            ) {
                                if (action !is KeyAction.Text) {
                                    this@FlickKeyboardView.listener?.onLongPressActionCanceled(
                                        action
                                    )
                                }
                            }
                        }

                        val stringMap = extractInputMap(flickActionMap)

                        if (keyView is AutoSizeButton) {
                            applyGuideLabels(keyView, keyData, stringMap)
                        }

                        attachText(keyView, stringMap)
                    }

                    controller.setAdaptiveIdentity(
                        adaptiveScopedKeyId(itemId, keyData),
                        adaptiveKeyId(keyData),
                        keyData.keyType.toSupportedKeyType().name,
                    )
                    crossFlickControllers.add(controller)
                    return controller
                }
            }

            KeyType.NORMAL -> {
                keyData.action?.let { action ->
                    Log.d("FlickKeyboardView KeyType.NORMAL", "key data: $keyData")
                    fun currentAction(): KeyAction {
                        return keyData.keyId
                            ?.let { dynamicKeyMap[it]?.keyData?.action }
                            ?: action
                    }

                    val controller = TapLongPressInputController(
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        attach(
                            keyView,
                            object : TapLongPressInputController.Listener {
                                override fun onPress() {
                                    this@FlickKeyboardView.listener?.onPress(currentAction())
                                }

                                override fun onTap() {
                                    val currentAction = currentAction()
                                    Log.d(
                                        "FlickKeyboardView KeyType.NORMAL",
                                        "currentAction: $currentAction"
                                    )
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        currentAction,
                                        isFlick = false
                                    )
                                }

                                override fun onLongPress() {
                                    doubleTapActionDispatcher.interrupt()
                                    longPressOwnerKeyData = keyData
                                    this@FlickKeyboardView.listener?.onActionLongPress(
                                        currentAction()
                                    )
                                }

                                override fun onUpAfterLongPress() {
                                    doubleTapActionDispatcher.interrupt()
                                    this@FlickKeyboardView.listener?.onActionUpAfterLongPress(
                                        currentAction()
                                    )
                                }

                                override fun onLongPressCanceled() {
                                    this@FlickKeyboardView.listener?.onLongPressActionCanceled(
                                        currentAction()
                                    )
                                }
                            }
                        )
                    }
                    tapLongPressControllers.add(controller)
                    return controller
                }
                return null
            }

            KeyType.TWO_STEP_FLICK -> {
                val twoStepMap = layout.twoStepFlickKeyMaps[keyData.keyId]
                    ?: layout.twoStepFlickKeyMaps[keyData.label]
                val twoStepLongPressMap = layout.twoStepLongPressKeyMaps[keyData.keyId]
                    ?: layout.twoStepLongPressKeyMaps[keyData.label]

                if (twoStepMap != null) {
                    if (keyView is AutoSizeButton) {
                        applyTwoStepGuideLabels(keyView, keyData, twoStepMap)
                    }

                    val controller = TfbiInputController(
                        context = context,
                        gestureConfigSource = gestureSessionConfigSource
                    ).apply {
                        setPopupWindowAnchorProvider(popupWindowAnchorProvider)
                        setPopupPresentationMode(tfbiPopupPresentationMode)
                        setTfbiFlickStartPositionMode(tfbiFlickStartPositionMode)
                        setInputTextTransform(::transformInputTextForDisplay)
                        applyPopupViewStyle(popupViewStyleSet.tfbi)
                        this.listener = object : TfbiInputController.TfbiListener {
                            override fun onPress(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ) {
                                notifyTextPress(keyData, twoStepMap[first]?.get(second) ?: "")
                            }

                            override fun onFlick(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ) {
                                val character = twoStepMap[first]?.get(second) ?: ""
                                Log.d(
                                    "FlickKeyboardView KeyType.TWO_STEP_FLICK",
                                    "$character $first $second"
                                )
                                if (character.isNotEmpty()) {
                                    dispatchCommittedKeyAction(
                                        keyData,
                                        KeyAction.Text(character),
                                        isFlick = !(first == TfbiFlickDirection.TAP && second == TfbiFlickDirection.TAP)
                                    )
                                }
                            }

                            override fun onLongPressFlick(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection
                            ): Boolean {
                                val output = twoStepLongPressMap?.get(first)?.get(second).orEmpty()
                                if (output.isEmpty()) return false

                                dispatchCommittedKeyAction(
                                    keyData = keyData,
                                    action = KeyAction.Text(output),
                                    isFlick = !(first == TfbiFlickDirection.TAP &&
                                        second == TfbiFlickDirection.TAP)
                                )
                                return true
                            }

                            override fun onSelectionChanged(
                                first: TfbiFlickDirection,
                                second: TfbiFlickDirection,
                                isLongPress: Boolean
                            ) {
                                val longPressText = if (isLongPress) {
                                    twoStepLongPressMap?.get(first)?.get(second)
                                } else {
                                    null
                                }
                                updateTextPreview(keyData,
                                    longPressText?.takeIf(String::isNotEmpty)
                                        ?: twoStepMap[first]?.get(second),
                                    first != TfbiFlickDirection.TAP ||
                                        second != TfbiFlickDirection.TAP
                                )
                            }

                            override fun onCanceled() = cancelTextPreview(keyData)
                        }

                        attach(
                            view = keyView,
                            provider = { first, second ->
                                twoStepMap[first]?.get(second) ?: ""
                            },
                            longPressProvider = { first, second ->
                                twoStepLongPressMap?.get(first)?.get(second).orEmpty()
                            }
                        )
                    }

                    when (themeMode) {
                        "custom" -> {
                            controller.setPopupColors(
                                backgroundColor = customSpecialKeyColor,
                                highlightedColor = manipulateColor(customSpecialKeyColor, 1.2f),
                                textColor = customSpecialKeyTextColor
                            )
                        }
                    }

                    controller.setAdaptiveIdentity(
                        adaptiveScopedKeyId(itemId, keyData),
                        adaptiveKeyId(keyData),
                        keyData.keyType.toSupportedKeyType().name,
                    )
                    tfbiControllers.add(controller)
                    return controller
                }
            }

            else -> Unit
        }

        return null
    }

    private fun dispatchCommittedKeyAction(
        keyData: KeyData,
        action: KeyAction,
        isFlick: Boolean,
        isLongPress: Boolean = false,
    ) {
        val dispatch = dispatch@{
            if (isFlick) {
                dispatchNonTapActionWithoutPreviewCancel(action, isFlick = true)
            } else {
                doubleTapActionDispatcher.onCommittedTap(
                    keyIdentity = keyData.keyId
                        ?: "legacy:${keyData.row}:${keyData.column}:${keyData.keyType}",
                    normalAction = action,
                    binding = keyData.effectiveDoubleTapBinding(action)
                )
            }
        }
        val textAction = action as? KeyAction.Text
        if (textAction != null && canPreviewText(keyData, textAction)) {
            if (independentMultiTouchForCurrentGesture && previewKeyData != keyData) {
                previewKeyData = keyData
                flickTextPreviewEmitter.begin(FlickTextSelection(textAction.text, isFlick))
            }
            independentTextPreviews.remove(keyData)
            flickTextPreviewEmitter.commit(
                FlickTextSelection(textAction.text, isFlick),
                dispatch
            )
            previewKeyData = null
        } else {
            cancelTextPreview()
            dispatch()
        }
    }

    private fun dispatchNonTapAction(action: KeyAction, isFlick: Boolean) {
        cancelTextPreview()
        dispatchNonTapActionWithoutPreviewCancel(action, isFlick)
    }

    private fun dispatchNonTapActionWithoutPreviewCancel(action: KeyAction, isFlick: Boolean) {
        doubleTapActionDispatcher.interrupt()
        listener?.onAction(action, isFlick)
    }

    private fun notifyTextPress(keyData: KeyData, character: String) {
        val action = KeyAction.Text(character)
        if (character.isNotEmpty()) listener?.onPress(action)
        if (character.isNotEmpty() && canPreviewText(keyData, action)) {
            previewKeyData = keyData
            val selection = FlickTextSelection(character, false)
            if (independentMultiTouchForCurrentGesture) independentTextPreviews[keyData] = selection
            flickTextPreviewEmitter.begin(selection)
        } else {
            cancelTextPreview()
        }
    }

    private fun updateTextPreview(keyData: KeyData, character: String?, isFlick: Boolean) {
        val selection = FlickTextSelection(character, isFlick)
        if (independentMultiTouchForCurrentGesture) {
            if (!independentTextPreviews.containsKey(keyData)) return
            independentTextPreviews.remove(keyData)
            independentTextPreviews[keyData] = selection
            if (previewKeyData != keyData) {
                previewKeyData = keyData
                flickTextPreviewEmitter.begin(selection)
                return
            }
        }
        if (previewKeyData == null) return
        flickTextPreviewEmitter.update(selection)
    }

    private fun cancelTextPreview(keyData: KeyData? = null) {
        if (independentMultiTouchForCurrentGesture && keyData != null) {
            independentTextPreviews.remove(keyData)
            if (previewKeyData != keyData) return
        }
        flickTextPreviewEmitter.cancel()
        previewKeyData = null
    }

    private fun canPreviewText(keyData: KeyData, action: KeyAction.Text): Boolean {
        return !keyData.isSpecialKey && keyData.effectiveDoubleTapBinding(action) == null
    }

    private fun textOutputFromFlickAction(action: FlickAction?): String? {
        return when (action) {
            is FlickAction.Input -> action.char
            is FlickAction.Action -> (action.action as? KeyAction.Text)?.text
            null -> null
        }?.takeIf(String::isNotEmpty)
    }

    private fun detachKeyBehavior(controller: Any?) {
        when (controller) {

            is CrossFlickInputController -> {
                controller.cancel()
                crossFlickControllers.remove(controller)
            }

            is TfbiInputController -> {
                controller.cancel()
                tfbiControllers.remove(controller)
            }

            is TapLongPressInputController -> {
                controller.cancel()
                tapLongPressControllers.remove(controller)
            }
        }
    }

    private fun updateKeyVisuals(view: View, keyData: KeyData) {
        when (view) {
            is AppCompatImageButton -> {
                KeyIconResolver.setImage(view, keyData)
                applyImageButtonTint(view, keyData)
                applyImageButtonSizing(view, keyData)
                view.contentDescription = keyData.label
                view.isPressed = keyData.isHiLighted
            }

            is AutoSizeButton -> {
                applyButtonText(view, keyData)
                view.isPressed = keyData.isHiLighted
            }
        }
    }


    /**
     * セットアップ用に、本当のキーボード（ユーザーの配置・割り当て）から
     * 対象キーを取り出す。座標はこの View 内のピクセル矩形と、
     * キーボード全体に対する正規化位置の両方を持つ。
     */
    fun calibrationTargets(): List<KeyShapeCalibration.CalibrationTarget> {
        val layout = currentLayout ?: return emptyList()
        if (width <= 0 || height <= 0) return emptyList()
        return keyInfos.mapNotNull { info ->
            val view = info.view
            if (view.visibility != View.VISIBLE || !view.isEnabled ||
                view.width <= 0 || view.height <= 0
            ) return@mapNotNull null
            val keyData = info.keyData
            // 本番で実際に使われる割り当て表だけを見る。キー種別を変えた後に
            // 残った古い表（十字キーの2段階表など）から提示すると、
            // 「設定してない文字をやれと言われる」ことになる。
            val keyType = keyData.keyType.toSupportedKeyType()
            val usesFlickMap = keyType == KeyType.CROSS_FLICK ||
                keyType == KeyType.PETAL_FLICK
            val usesTwoStepMap = keyType == KeyType.TWO_STEP_FLICK
            val flickMap = if (!usesFlickMap) null else
                keyData.keyId?.let { layout.flickKeyMaps[it] }?.firstOrNull()
                    ?: layout.flickKeyMaps[keyData.label]?.firstOrNull()
            fun flickOutput(direction: FlickDirection): String =
                when (val action = flickMap?.get(direction)) {
                    is FlickAction.Input -> action.char
                    is FlickAction.Action -> when (val a = action.action) {
                        is KeyAction.Text -> a.text
                        is KeyAction.InputText -> a.text
                        else -> ""
                    }
                    null -> ""
                }
            val twoStepMap = if (!usesTwoStepMap) null else
                keyData.keyId?.let { layout.twoStepFlickKeyMaps[it] }
                    ?: layout.twoStepFlickKeyMaps[keyData.label]
            fun tfbiCardinal(direction: TfbiFlickDirection): AdaptiveKeyShape.Cardinal? =
                when (direction) {
                    TfbiFlickDirection.UP -> AdaptiveKeyShape.Cardinal.TOP
                    TfbiFlickDirection.DOWN -> AdaptiveKeyShape.Cardinal.BOTTOM
                    TfbiFlickDirection.LEFT -> AdaptiveKeyShape.Cardinal.LEFT
                    TfbiFlickDirection.RIGHT -> AdaptiveKeyShape.Cardinal.RIGHT
                    TfbiFlickDirection.UP_RIGHT -> AdaptiveKeyShape.Cardinal.TOP_RIGHT
                    TfbiFlickDirection.DOWN_RIGHT -> AdaptiveKeyShape.Cardinal.BOTTOM_RIGHT
                    TfbiFlickDirection.DOWN_LEFT -> AdaptiveKeyShape.Cardinal.BOTTOM_LEFT
                    TfbiFlickDirection.UP_LEFT -> AdaptiveKeyShape.Cardinal.TOP_LEFT
                    TfbiFlickDirection.TAP -> null
                }
            val actionTapOutput = when (val action = keyData.action) {
                is KeyAction.Text -> action.text
                is KeyAction.InputText -> action.text
                else -> ""
            }
            // タップで実際に出る文字だけを提示する。フリック系は割り当て表の
            // TAP が正で、表に無いのに action の文字を提示しない
            // （表が無いキーだけは通常キーとして action を使う）。
            val tapOutput = when {
                usesFlickMap && flickMap != null -> flickOutput(FlickDirection.TAP)
                usesTwoStepMap && twoStepMap != null ->
                    twoStepMap[TfbiFlickDirection.TAP]?.get(TfbiFlickDirection.TAP).orEmpty()
                else -> actionTapOutput
            }
            val firstOutputs = mutableMapOf<AdaptiveKeyShape.Cardinal, String>()
            // 十字／花びらフリックは主軸4方向で判定される。
            // 左右は本番の解決順（far→near）と同じく、斜め割り当てしか
            // 無いキーでも左／右フリックで実際に出る文字を提示する。
            val cardinalMap = mapOf(
                AdaptiveKeyShape.Cardinal.LEFT to
                    listOf(FlickDirection.UP_LEFT_FAR, FlickDirection.UP_LEFT),
                AdaptiveKeyShape.Cardinal.TOP to listOf(FlickDirection.UP),
                AdaptiveKeyShape.Cardinal.RIGHT to
                    listOf(FlickDirection.UP_RIGHT_FAR, FlickDirection.UP_RIGHT),
                AdaptiveKeyShape.Cardinal.BOTTOM to listOf(FlickDirection.DOWN),
            )
            for ((cardinal, directions) in cardinalMap) {
                val output = directions.firstNotNullOfOrNull {
                    flickOutput(it).takeIf { text -> text.isNotBlank() }
                }
                if (output != null) firstOutputs[cardinal] = output
            }
            // 2段階キーは1段目だけでも入力できる（2段目=タップの出力）。
            if (twoStepMap != null) {
                for ((first, secondMap) in twoStepMap) {
                    val cardinal = tfbiCardinal(first) ?: continue
                    val output = secondMap[TfbiFlickDirection.TAP] ?: ""
                    if (output.isNotBlank()) firstOutputs.putIfAbsent(cardinal, output)
                }
            }
            val twoStepOutputs = mutableMapOf<
                Pair<AdaptiveKeyShape.Cardinal, AdaptiveKeyShape.Cardinal>, String,
                >()
            if (twoStepMap != null) {
                for ((first, secondMap) in twoStepMap) {
                    val firstCardinal = tfbiCardinal(first) ?: continue
                    for ((second, output) in secondMap) {
                        val slotCardinal = tfbiCardinal(second) ?: continue
                        if (output.isBlank()) continue
                        // 割り当て表の2段目は内部スロットで、実操作とは違う。
                        // RIGHT + DOWN_RIGHT は「右→右下」ではなく「右→下」。
                        // 同方向の組は曲げていない1段階フリックとして扱う。
                        val actualSecond = AdaptiveKeyShape.actualSecondDirection(
                            firstCardinal, slotCardinal,
                        )
                        if (actualSecond == null) {
                            firstOutputs.putIfAbsent(firstCardinal, output)
                        } else {
                            twoStepOutputs[firstCardinal to actualSecond] = output
                        }
                    }
                }
            }
            val target = KeyShapeCalibration.CalibrationTarget(
                keyId = adaptiveScopedKeyId(info),
                label = keyData.label.ifBlank { tapOutput },
                tapOutput = tapOutput,
                firstOutputs = firstOutputs,
                twoStepOutputs = twoStepOutputs,
                normalizedCenterX = (view.left + view.width / 2.0) / width,
                normalizedCenterY = (view.top + view.height / 2.0) / height,
                normalizedWidth = view.width.toDouble() / width,
                normalizedHeight = view.height.toDouble() / height,
                keyTypeName = keyData.keyType.toSupportedKeyType().name,
                legacyKeyId = adaptiveKeyId(keyData),
                leftPx = view.left,
                topPx = view.top,
                widthPx = view.width,
                heightPx = view.height,
            )
            target.takeIf { it.hasOutput }
        }
    }

    /**
     * A gesture must not depend on the IME window-local origin after ACTION_DOWN.
     *
     * Candidate-surface relayout can move the IME window origin between two input events even
     * though the keyboard remains at the same physical position. Keeping both the target and its
     * display-space origin makes the complete gesture independent from that transient relayout.
     */
    private data class MotionTarget(
        val view: View,
        val displayOriginX: Float,
        val displayOriginY: Float,
        val localOffsetX: Float = 0f,
        val localOffsetY: Float = 0f,
        val displayScaleX: Float = 1f,
        val displayScaleY: Float = 1f
    )

    private val motionTargets = mutableMapOf<Int, MotionTarget>()
    private val pointerDownTime = mutableMapOf<Int, Long>()

    // 打鍵証拠の記録口（既定オフ）: DOWN位置だけ保持し、UPで集計へ渡す。
    private data class EvidenceStart(val x: Float, val y: Float, val target: MotionTarget)
    private val evidenceStarts = mutableMapOf<Int, EvidenceStart>()

    private fun evidenceDown(pointerId: Int, displayX: Float, displayY: Float, target: MotionTarget?) {
        if (target == null) return
        if (!KeystrokeEvidenceRecorder.enabled &&
            AdaptiveKeyShape.mode == AdaptiveKeyShape.Mode.OFF &&
            !AdaptiveKeyShape.onlineLearning && !AdaptiveKeyShape.visualMorph
        ) return
        evidenceStarts[pointerId] = EvidenceStart(displayX, displayY, target)
    }

    private fun evidenceUp(pointerId: Int, displayX: Float, displayY: Float, durationMs: Long) {
        val start = evidenceStarts.remove(pointerId) ?: return
        if (!KeystrokeEvidenceRecorder.enabled &&
            AdaptiveKeyShape.mode == AdaptiveKeyShape.Mode.OFF &&
            !AdaptiveKeyShape.onlineLearning && !AdaptiveKeyShape.visualMorph
        ) return
        val view = start.target.view
        val w = (view.width * start.target.displayScaleX).coerceAtLeast(1f)
        val h = (view.height * start.target.displayScaleY).coerceAtLeast(1f)
        val centerX = start.target.displayOriginX + w / 2f
        val centerY = start.target.displayOriginY + h / 2f
        val info = keyInfos.firstOrNull { it.view == view }
        val keyData = info?.keyData
        val keyId = info?.let { adaptiveScopedKeyId(it) }
        val legacyKeyId = keyData?.let { adaptiveKeyId(it) }
        val normalizedCenterX =
            if (width > 0) (view.left + view.width / 2.0) / width else 0.5
        val normalizedCenterY =
            if (height > 0) (view.top + view.height / 2.0) / height else 0.5
        val keyTypeName = keyData?.keyType?.toSupportedKeyType()?.name
        KeystrokeEvidenceRecorder.record(
            keyId = keyId,
            dxNorm = (start.x - centerX) / w,
            dyNorm = (start.y - centerY) / h,
            flickDxNorm = (displayX - start.x) / w,
            flickDyNorm = (displayY - start.y) / h,
            durationMs = durationMs,
        )
        // 適応キー形状: 方向の反実仮想記録と、日常入力からの継続学習（既定オフ）。
        AdaptiveKeyShape.recordShadowDirection(
            dx = ((displayX - start.x) / w).toDouble(),
            dy = ((displayY - start.y) / h).toDouble(),
            threshold = 0.25,
            keyId = keyId,
            keyTypeName = keyTypeName,
            legacyKeyId = legacyKeyId,
        )
        AdaptiveKeyShape.learnFromGesture(
            keyId = keyId,
            dxNorm = ((start.x - centerX) / w).toDouble(),
            dyNorm = ((start.y - centerY) / h).toDouble(),
            flickDxNorm = ((displayX - start.x) / w).toDouble(),
            flickDyNorm = ((displayY - start.y) / h).toDouble(),
            normalizedCenterX = normalizedCenterX,
            normalizedCenterY = normalizedCenterY,
            keyTypeName = keyTypeName,
        )
        // 修正検出: かな打鍵→すぐ削除→隣キー/別方向で打ち直し、を強い教師にする。
        // 候補の選び直しや確定後の打ち直しはここに現れない（変換学習の仕事）。
        if (AdaptiveKeyShape.mode != AdaptiveKeyShape.Mode.OFF ||
            AdaptiveKeyShape.onlineLearning || AdaptiveKeyShape.visualMorph
        ) {
            val teacher = keyCorrectionDetector.onGesture(
                KeyCorrectionDetector.Gesture(
                    keyId = keyId,
                    // 配置・割り当て自由なので、文字を出すキー全般を修正検出の対象にする。
                    isKanaKey = keyData != null && !keyData.isSpecialKey && (
                        keyData.label.isNotBlank() ||
                            keyData.action is KeyAction.Text ||
                            keyData.action is KeyAction.InputText
                        ),
                    isDeleteKey = keyData?.keyId == "delete_key" ||
                        keyData?.label == "Del" ||
                        keyData?.action == KeyAction.Delete,
                    centerX = (centerX / w).toDouble(),
                    centerY = (centerY / h).toDouble(),
                    touchX = (start.x / w).toDouble(),
                    touchY = (start.y / h).toDouble(),
                    flickDx = ((displayX - start.x) / w).toDouble(),
                    flickDy = ((displayY - start.y) / h).toDouble(),
                    durationMs = durationMs,
                    upTimeMs = android.os.SystemClock.uptimeMillis(),
                    normalizedCenterX = normalizedCenterX,
                    normalizedCenterY = normalizedCenterY,
                    keyTypeName = keyTypeName,
                )
            )
            if (teacher != null) AdaptiveKeyShape.learnFromCorrection(teacher)
        }
    }
    private val TAG = "FlickKeyboardViewTouch"

    private fun cancelInputControllers() {
        controllerRebindPending = true
        crossFlickControllers.forEach { it.cancel() }
        crossFlickControllers.clear()
        tfbiControllers.forEach { it.cancel() }
        tfbiControllers.clear()
        tapLongPressControllers.forEach { it.cancel() }
        tapLongPressControllers.clear()
        keyInfos.forEach { it.controller = null }
    }

    /** Reconnect disposed handlers without replacing keys or resetting their dynamic state. */
    private fun restoreInputControllersIfNeeded() {
        if (!controllerRebindPending || currentLayout == null) return
        // A dynamic key may have been updated while hidden; dispose that partial binding too.
        cancelInputControllers()
        controllerRebindPending = false
        keyInfos.forEach { info ->
            info.controller = attachKeyBehavior(info.view, info.keyData, info.itemId)
        }
    }

    private fun cancelTrackedTouchState() {
        independentLastCoordinates.clear()
        independentTextPreviews.clear()
        cancelTextPreview()
        if (motionTargets.isEmpty() && pointerDownTime.isEmpty()) return

        val eventTime = SystemClock.uptimeMillis()
        motionTargets.toList().forEach { (trackedPointerId, target) ->
            var cancelEvent: MotionEvent? = null
            try {
                cancelEvent = MotionEvent.obtain(
                    pointerDownTime[trackedPointerId] ?: eventTime,
                    eventTime,
                    MotionEvent.ACTION_CANCEL,
                    target.view.width / 2f,
                    target.view.height / 2f,
                    0
                )
                target.view.dispatchTouchEvent(cancelEvent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to dispatch ACTION_CANCEL while clearing touch state", e)
            } finally {
                cancelEvent?.recycle()
            }

            try {
                target.view.cancelPendingInputEvents()
                target.view.isPressed = false
                target.view.isSelected = false
                target.view.refreshDrawableState()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to reset tracked touch target state", e)
            }
        }

        motionTargets.clear()
        pointerDownTime.clear()
    }

    private fun View.displayScale(): Pair<Float, Float> {
        var sx = scaleX; var sy = scaleY
        var ancestor = parent
        while (ancestor is View) {
            sx *= ancestor.scaleX; sy *= ancestor.scaleY
            ancestor = (ancestor as View).parent
        }
        return sx to sy
    }

    /**
     * 適応キー形状（既定オフ）。SHADOW は判定を変えず反実仮想だけ記録し、
     * STEALTH は見た目を変えず判定だけ適応させる。読みは常に1キーに決まる。
     */
    private fun findTargetView(displayX: Float, displayY: Float): MotionTarget? {
        val base = findTargetViewBase(displayX, displayY)
        if (AdaptiveKeyShape.mode == AdaptiveKeyShape.Mode.OFF) return base
        val location = IntArray(2)
        val candidates = mutableListOf<AdaptiveKeyShape.KeyCandidate>()
        val targets = HashMap<String, MotionTarget>()
        for (info in keyInfos) {
            val key = info.view
            val keyId = adaptiveScopedKeyId(info)
            if (key.visibility != View.VISIBLE || !key.isEnabled || key.width <= 0) continue
            key.getLocationOnScreen(location)
            val (sx, sy) = key.displayScale()
            candidates += AdaptiveKeyShape.KeyCandidate(
                keyId = keyId,
                centerX = location[0] + key.width * sx / 2.0,
                centerY = location[1] + key.height * sy / 2.0,
                width = key.width * sx.toDouble(),
                height = key.height * sy.toDouble(),
                normalizedCenterX = if (width > 0) {
                    (key.left + key.width / 2.0) / width
                } else 0.5,
                normalizedCenterY = if (height > 0) {
                    (key.top + key.height / 2.0) / height
                } else 0.5,
                normalizedWidth = if (width > 0) key.width.toDouble() / width else 0.2,
                normalizedHeight = if (height > 0) key.height.toDouble() / height else 0.2,
                keyTypeName = info.keyData.keyType.toSupportedKeyType().name,
                legacyKeyId = adaptiveKeyId(info.keyData),
            )
            targets[keyId] = MotionTarget(
                key, location[0].toFloat(), location[1].toFloat(),
                displayScaleX = sx, displayScaleY = sy,
            )
        }
        if (candidates.isEmpty()) return base
        val decision = AdaptiveKeyShape.decide(
            displayX.toDouble(), displayY.toDouble(), candidates,
        )
        val baseKeyId = base?.let { t ->
            keyInfos.firstOrNull { it.view == t.view }?.let { adaptiveScopedKeyId(it) }
        }
        AdaptiveKeyShape.recordShadow(baseKeyId, decision)
        if (AdaptiveKeyShape.mode != AdaptiveKeyShape.Mode.STEALTH) return base
        // 境界から遠い打鍵は適応で替えない（壊し防止のマージン条件）。
        val winner = decision.winnerKeyId ?: return base
        if (winner == baseKeyId) return base
        val winnerWidth = candidates.firstOrNull { it.keyId == winner }?.width ?: return base
        if (decision.margin < winnerWidth * 0.05) return base
        return targets[winner] ?: base
    }

    private fun findTargetViewBase(displayX: Float, displayY: Float): MotionTarget? {
        when (keyHitTestMode) {
            KeyHitTestMode.NEAREST_KEY -> return findNearestKeyTarget(displayX, displayY)
            KeyHitTestMode.NEAREST_KEY_IN_KEY_CELLS ->
                return findNearestKeyTarget(displayX, displayY, requireKeyCell = true)
            KeyHitTestMode.KEY_BOUNDS -> Unit
        }
        val location = IntArray(2)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility != View.VISIBLE || !child.isEnabled) continue
            child.getLocationOnScreen(location)
            val (sx, sy) = child.displayScale()
            hitRect.set(
                location[0],
                location[1],
                location[0] + (child.width * sx).toInt(),
                location[1] + (child.height * sy).toInt()
            )
            if (hitRect.contains(displayX.toInt(), displayY.toInt())) {
                return MotionTarget(
                    view = child,
                    displayOriginX = location[0].toFloat(),
                    displayOriginY = location[1].toFloat(),
                    displayScaleX = sx, displayScaleY = sy
                )
            }
        }

        return null
    }

    /**
     * Read current screen bounds at DOWN (also POINTER_DOWN), never cached layout geometry.
     * [requireKeyCell] keeps explicit blank grid cells and spacers untouchable while allowing
     * taps in the margins around a visible key.
     */
    private fun findNearestKeyTarget(
        displayX: Float,
        displayY: Float,
        requireKeyCell: Boolean = false
    ): MotionTarget? {
        if (!displayX.isFinite() || !displayY.isFinite() || visibility != View.VISIBLE || !isEnabled) {
            return null
        }
        val location = IntArray(2)
        getLocationOnScreen(location)
        val (surfaceScaleX, surfaceScaleY) = displayScale()
        if (displayX < location[0] || displayX >= location[0] + width * surfaceScaleX ||
            displayY < location[1] || displayY >= location[1] + height * surfaceScaleY
        ) return null

        var nearest: MotionTarget? = null
        var nearestDistance = Float.POSITIVE_INFINITY
        var isWithinKeyCell = false
        for (info in keyInfos) {
            val key = info.view
            if (key.visibility != View.VISIBLE || !key.isEnabled || key.width <= 0 || key.height <= 0) {
                continue
            }
            key.getLocationOnScreen(location)
            val left = location[0].toFloat()
            val top = location[1].toFloat()
            val (sx, sy) = key.displayScale()
            val margins = key.layoutParams as? ViewGroup.MarginLayoutParams
            val cellLeft = left - (margins?.leftMargin ?: 0) * sx
            val cellTop = top - (margins?.topMargin ?: 0) * sy
            val cellRight = left + (key.width + (margins?.rightMargin ?: 0)) * sx
            val cellBottom = top + (key.height + (margins?.bottomMargin ?: 0)) * sy
            if (displayX >= cellLeft && displayX < cellRight &&
                displayY >= cellTop && displayY < cellBottom
            ) {
                isWithinKeyCell = true
            }
            val screenWidth = key.width * sx
            val screenHeight = key.height * sy
            if (displayX >= left && displayX < left + screenWidth &&
                displayY >= top && displayY < top + screenHeight
            ) return MotionTarget(key, left, top, displayScaleX = sx, displayScaleY = sy)

            val dx = displayX - (left + screenWidth / 2f)
            val dy = displayY - (top + screenHeight / 2f)
            val distance = dx * dx + dy * dy
            // Strict comparison deliberately preserves layout order for equal distances.
            if (distance < nearestDistance) {
                nearestDistance = distance
                val localX = (displayX - left) / sx
                val localY = (displayY - top) / sy
                nearest = MotionTarget(
                    view = key,
                    displayOriginX = left,
                    displayOriginY = top,
                    localOffsetX = localX.coerceIn(0f, key.width - 1f) - localX,
                    localOffsetY = localY.coerceIn(0f, key.height - 1f) - localY,
                    displayScaleX = sx, displayScaleY = sy
                )
            }
        }
        if (requireKeyCell && !isWithinKeyCell) return null
        return nearest
    }

    private fun MotionEvent.displayX(pointerIndex: Int): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getRawX(pointerIndex)
        } else {
            getX(pointerIndex) + rawX - x
        }
    }

    private fun MotionEvent.displayY(pointerIndex: Int): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getRawY(pointerIndex)
        } else {
            getY(pointerIndex) + rawY - y
        }
    }

    private fun dispatchPointerEvent(
        source: MotionEvent,
        pointerIndex: Int,
        target: MotionTarget,
        action: Int,
        downTime: Long,
        eventTime: Long = source.eventTime
    ) {
        val displayX = source.displayX(pointerIndex)
        val displayY = source.displayY(pointerIndex)
        val childEvent = MotionEvent.obtain(
            downTime,
            eventTime,
            action,
            displayX,
            displayY,
            source.metaState
        )
        // A fixed local translation admits a margin-origin touch without changing raw screen
        // coordinates or movement deltas. Re-clamping MOVE would distort/cancel flick gestures.
        childEvent.offsetLocation(
            (displayX - target.displayOriginX) / target.displayScaleX + target.localOffsetX - displayX,
            (displayY - target.displayOriginY) / target.displayScaleY + target.localOffsetY - displayY
        )
        target.view.dispatchTouchEvent(childEvent)
        childEvent.recycle()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        val action = ev.actionMasked
        Log.d(TAG, "onInterceptTouchEvent: ${MotionEvent.actionToString(action)} $")

        if (action == MotionEvent.ACTION_DOWN) {
            Log.d(TAG, "-> Intercepting gesture from ACTION_DOWN. Returning true.")
            return true
        }

        if (motionTargets.isNotEmpty()) {
            return true
        }

        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            independentMultiTouchForCurrentGesture = runtimeGestureSettings.snapshot().independentMultiTouchEnabled
        }
        if (independentMultiTouchForCurrentGesture) {
            return if (isCursorMode) onIndependentCursorTouchEvent(event) else onIndependentTouchEvent(event)
        }
        val action = event.actionMasked
        val pointerIndex = event.actionIndex
        val pointerId = event.getPointerId(pointerIndex)

        if (isCursorMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cursorInitialX = event.x
                    cursorInitialY = event.y
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val threshold = 30f
                    val currentX = event.x
                    val currentY = event.y

                    val dx = currentX - cursorInitialX
                    val dy = currentY - cursorInitialY

                    if (abs(dx) > abs(dy) && abs(dx) > threshold) {
                        val action2 =
                            if (dx < 0f) KeyAction.MoveCursorLeft else KeyAction.MoveCursorRight
                        dispatchNonTapAction(action2, false)
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                    } else if (abs(dy) > abs(dx) && abs(dy) > threshold) {
                        val action2 =
                            if (dy < 0f) KeyAction.MoveCursorUp else KeyAction.MoveCursorDown
                        dispatchNonTapAction(action2, false)
                        cursorInitialX = currentX
                        cursorInitialY = currentY
                    }
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val actionToDispatch =
                        if (event.actionMasked == MotionEvent.ACTION_UP) {
                            MotionEvent.ACTION_UP
                        } else {
                            MotionEvent.ACTION_CANCEL
                        }

                    dispatchEndEventToTrackedTargets(event, actionToDispatch)

                    if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        listener?.onLongPressActionCanceled(KeyAction.Cancel)
                    }

                    setCursorMode(false)
                    crossFlickControllers.forEach { it.dismissAllPopups() }
                    clearSpaceKeyPressedState()

                    motionTargets.clear()
                    pointerDownTime.clear()

                    return true
                }
            }
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                motionTargets.clear()
                pointerDownTime.clear()

                pointerDownTime[pointerId] = event.downTime
                val targetView = findTargetView(
                    displayX = event.displayX(pointerIndex),
                    displayY = event.displayY(pointerIndex)
                )

                evidenceDown(pointerId, event.displayX(pointerIndex), event.displayY(pointerIndex), targetView)
                targetView?.let { target ->
                    motionTargets[pointerId] = target
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = MotionEvent.ACTION_DOWN,
                        downTime = event.downTime
                    )
                }
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (visibility != View.VISIBLE) {
                    return false
                }

                motionTargets.keys.toList().forEach { existingPointerId ->
                    val target = motionTargets[existingPointerId]
                    val downTime = pointerDownTime[existingPointerId]

                    Log.d(
                        "FlickKeyboardView",
                        "MotionEvent.ACTION_POINTER_DOWN called ${event.metaState} $target $downTime"
                    )

                    if (target != null && downTime != null) {
                        val existingPointerIndex = event.findPointerIndex(existingPointerId)
                        if (existingPointerIndex != -1) {
                            // A second finger starts a new key gesture; the first finger should be
                            // committed at its current position, not canceled.
                            dispatchPointerEvent(
                                source = event,
                                pointerIndex = existingPointerIndex,
                                target = target,
                                action = MotionEvent.ACTION_UP,
                                downTime = downTime
                            )
                        }
                    }

                    val matchingEntry =
                        dynamicKeyMap.entries.find { it.value.view == target?.view }
                    if (matchingEntry != null) {
                        val keyInfo = matchingEntry.value
                        Log.d(
                            TAG,
                            "ACTION_POINTER_DOWN: First finger (ID: $existingPointerId) is on a dynamic key. KeyInfo: $keyInfo"
                        )
                        if (keyInfo.keyData.action == KeyAction.InputText(text = "^_^") ||
                            keyInfo.keyData.keyId == "switch_next_ime"
                        ) {
                            return true
                        }
                    } else {
                        Log.d(
                            TAG,
                            "ACTION_POINTER_DOWN: First finger (ID: $existingPointerId) is on a non-dynamic key."
                        )
                    }
                }

                motionTargets.clear()
                pointerDownTime.clear()

                val newPointerId = event.getPointerId(pointerIndex)

                pointerDownTime[newPointerId] = event.eventTime
                val targetView = findTargetView(
                    displayX = event.displayX(pointerIndex),
                    displayY = event.displayY(pointerIndex)
                )

                targetView?.let { target ->
                    motionTargets[newPointerId] = target
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = MotionEvent.ACTION_DOWN,
                        downTime = event.eventTime
                    )
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val pId = event.getPointerId(i)
                    val target = motionTargets[pId]
                    val downTime = pointerDownTime[pId]

                    if (target != null && downTime != null) {
                        dispatchPointerEvent(
                            source = event,
                            pointerIndex = i,
                            target = target,
                            action = MotionEvent.ACTION_MOVE,
                            downTime = downTime
                        )
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (visibility != View.VISIBLE) {
                    return false
                }

                Log.d(
                    "FlickKeyboardView",
                    "ACTION_POINTER_UP: pointerId=$pointerId, index=$pointerIndex"
                )

                motionTargets[pointerId]?.let { target ->
                    val downTime = pointerDownTime[pointerId]!!

                    Log.d("FlickKeyboardView", "ACTION_POINTER_UP: Found target! $target")

                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = MotionEvent.ACTION_UP,
                        downTime = downTime
                    )
                } ?: run {
                    Log.e(
                        "FlickKeyboardView",
                        "ACTION_POINTER_UP: No target found for pointerId=$pointerId"
                    )
                }

                motionTargets.remove(pointerId)
                pointerDownTime.remove(pointerId)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val actionToDispatch =
                    if (action == MotionEvent.ACTION_UP) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL
                if (action == MotionEvent.ACTION_UP) {
                    evidenceUp(
                        pointerId,
                        event.displayX(pointerIndex),
                        event.displayY(pointerIndex),
                        event.eventTime - (pointerDownTime[pointerId] ?: event.eventTime),
                    )
                } else {
                    evidenceStarts.remove(pointerId)
                }

                motionTargets[pointerId]?.let { target ->
                    val downTime = pointerDownTime[pointerId]!!
                    dispatchPointerEvent(
                        source = event,
                        pointerIndex = pointerIndex,
                        target = target,
                        action = actionToDispatch,
                        downTime = downTime
                    )
                }

                if (action == MotionEvent.ACTION_CANCEL) {
                    listener?.onLongPressActionCanceled(KeyAction.Cancel)
                }

                motionTargets.clear()
                pointerDownTime.clear()
                return true
            }
        }

        return super.onTouchEvent(event)
    }

    private fun onIndependentCursorTouchEvent(event: MotionEvent): Boolean {
        val index = cursorPointerId?.let(event::findPointerIndex) ?: 0
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (index < 0) return true
                cursorPointerId = event.getPointerId(index)
                cursorInitialX = event.displayX(index)
                cursorInitialY = event.displayY(index)
            }
            MotionEvent.ACTION_MOVE -> {
                if (index < 0) return true
                val x = event.displayX(index); val y = event.displayY(index)
                val dx = x - cursorInitialX; val dy = y - cursorInitialY
                if (abs(dx) > abs(dy) && abs(dx) > 30f) {
                    dispatchNonTapAction(if (dx < 0f) KeyAction.MoveCursorLeft else KeyAction.MoveCursorRight, false)
                    cursorInitialX = x; cursorInitialY = y
                } else if (abs(dy) > abs(dx) && abs(dy) > 30f) {
                    dispatchNonTapAction(if (dy < 0f) KeyAction.MoveCursorUp else KeyAction.MoveCursorDown, false)
                    cursorInitialX = x; cursorInitialY = y
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.actionIndex) != cursorPointerId) return true
                dispatchEndEventToTrackedTargets(event, if (event.actionMasked == MotionEvent.ACTION_CANCEL) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) listener?.onLongPressActionCanceled(KeyAction.Cancel)
                setCursorMode(false)
                crossFlickControllers.forEach { it.dismissAllPopups() }
                clearSpaceKeyPressedState()
                motionTargets.clear(); pointerDownTime.clear()
                independentLastCoordinates.clear(); independentTextPreviews.clear()
            }
        }
        return true
    }

    private fun isIndependentExclusiveTarget(target: MotionTarget): Boolean {
        val key = dynamicKeyMap.values.firstOrNull { it.view === target.view }?.keyData ?: return false
        return key.keyId == "switch_next_ime" || key.action == KeyAction.InputText("^_^") ||
            key.action in setOf(
                KeyAction.ChangeInputMode, KeyAction.SwitchToNextIme, KeyAction.SwitchDirectMode,
                KeyAction.SwitchRomajiEnglish, KeyAction.SwitchToKanaLayout, KeyAction.SwitchToEnglishLayout, KeyAction.SwitchToNumberLayout,
                KeyAction.ShowEmojiKeyboard, KeyAction.MoveCustomKeyboardTab
            ) || key.action is KeyAction.MoveToCustomKeyboard
    }

    private fun onIndependentTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        val pointerId = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelTrackedTouchState()
                if (motionTargets.values.any(::isIndependentExclusiveTarget)) return true
                val target = findTargetView(event.displayX(index), event.displayY(index)) ?: return true
                // A controller has one gesture state; don't deliver a second DOWN to a held key.
                if (motionTargets.values.any { it.view === target.view }) return true
                if (isIndependentExclusiveTarget(target)) cancelTrackedTouchState()
                motionTargets[pointerId] = target
                pointerDownTime[pointerId] = event.eventTime
                independentLastCoordinates[pointerId] = event.displayX(index) to event.displayY(index)
                dispatchPointerEvent(event, index, target, MotionEvent.ACTION_DOWN, event.eventTime)
                if (motionTargets[pointerId] === target) target.view.isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                motionTargets.toList().forEach { (id, target) ->
                    val pointerIndex = event.findPointerIndex(id)
                    if (pointerIndex >= 0 && motionTargets[id] === target) {
                        val coordinates = event.displayX(pointerIndex) to event.displayY(pointerIndex)
                        if (independentLastCoordinates.put(id, coordinates) != coordinates) {
                            dispatchPointerEvent(event, pointerIndex, target, MotionEvent.ACTION_MOVE,
                                pointerDownTime[id] ?: event.downTime)
                        }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val target = motionTargets.remove(pointerId)
                val downTime = pointerDownTime.remove(pointerId)
                independentLastCoordinates.remove(pointerId)
                if (target != null && downTime != null) {
                    dispatchPointerEvent(event, index, target, MotionEvent.ACTION_UP, downTime)
                    target.view.isPressed = false
                    val key = dynamicKeyMap.values.firstOrNull { it.view === target.view }?.keyData
                    independentTextPreviews.remove(key)
                    restoreIndependentTextPreview()
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) cancelTrackedTouchState()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelTrackedTouchState()
                listener?.onLongPressActionCanceled(KeyAction.Cancel)
            }
        }
        return true
    }

    private fun restoreIndependentTextPreview() {
        val preview = independentTextPreviews.entries.lastOrNull() ?: return
        if (previewKeyData != preview.key) {
            previewKeyData = preview.key
            flickTextPreviewEmitter.begin(preview.value)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restoreInputControllersIfNeeded()
    }

    override fun onDetachedFromWindow() {
        doubleTapActionDispatcher.cancel()
        cancelTextPreview()
        cancelTrackedTouchState()
        super.onDetachedFromWindow()
        listener?.onLongPressActionCanceled(KeyAction.Cancel)
        cancelInputControllers()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView == this && visibility != View.VISIBLE) {
            doubleTapActionDispatcher.cancel()
            cancelTextPreview()
            cancelTrackedTouchState()
            cancelInputControllers()
            listener?.onLongPressActionCanceled(KeyAction.Cancel)
        } else if (changedView == this && visibility == View.VISIBLE) {
            restoreInputControllersIfNeeded()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
    }

    private fun Context.getColorFromAttr(@AttrRes attrRes: Int): Int {
        val typedValue = TypedValue()
        theme.resolveAttribute(attrRes, typedValue, true)
        return ContextCompat.getColor(this, typedValue.resourceId)
    }

    private fun spToPx(sp: Float): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            sp,
            resources.displayMetrics
        ).toInt()
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun dispatchEndEventToTrackedTargets(
        sourceEvent: MotionEvent,
        actionToDispatch: Int
    ) {
        motionTargets.toList().forEach { (trackedPointerId, target) ->
            val trackedPointerIndex = sourceEvent.findPointerIndex(trackedPointerId)
            if (trackedPointerIndex == -1) {
                target.view.isPressed = false
                target.view.isSelected = false
                target.view.refreshDrawableState()
                return@forEach
            }

            val downTime = pointerDownTime[trackedPointerId] ?: sourceEvent.downTime
            dispatchPointerEvent(
                source = sourceEvent,
                pointerIndex = trackedPointerIndex,
                target = target,
                action = actionToDispatch,
                downTime = downTime
            )
        }
    }

    private fun clearSpaceKeyPressedState() {
        dynamicKeyMap.values
            .filter { keyInfo ->
                keyInfo.keyData.action == KeyAction.Space ||
                    keyInfo.keyData.action == KeyAction.CommitAndInsertSpace
            }
            .forEach { keyInfo ->
                keyInfo.view.isPressed = false
                keyInfo.view.isSelected = false
                keyInfo.view.refreshDrawableState()
            }
    }

}
