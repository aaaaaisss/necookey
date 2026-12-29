package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.DynamicColors
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.custom_keyboard.view.KeyShapeCalibration
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.ime_service.resolveInitialCustomKeyboardSelection
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot

/**
 * キー判定セットアップ。
 *
 * 固定12キー配列の模擬画面ではなく、本当のキーボード
 * （ユーザーが自由に変えた配置・割り当てそのもの）を画面下部に表示する。
 * 押すキーは青く色付けし、フリック方向はキーの上ではなく
 * 画面中央のポップアップカードに「何を・どのキーで・どちらへ」を大きく出す。
 * 2段階フリックは手順を番号付きで示し、1段目を超えたら2段目を強調する。
 *
 * 学習は全キー総当たりではなく、代表キーから領域モデル＋個別残差を学ぶ
 * （[KeyShapeCalibration.promptsFor] / [AdaptiveKeyShape.calibrate]）。
 */
@AndroidEntryPoint
class KeyShapeCalibrationActivity : AppCompatActivity() {

    @Inject
    lateinit var keyboardRepository: KeyboardRepository

    @Inject
    lateinit var appPreference: AppPreference

    private enum class Phase { LOADING, INTRO, RUNNING, DONE }

    private var calibration: KeyShapeCalibration? = null
    private var targetsById: Map<String, KeyShapeCalibration.CalibrationTarget> = emptyMap()
    private var layoutName: String = ""
    private var phase = Phase.LOADING

    private lateinit var instruction: TextView
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var feedback: TextView
    private lateinit var popupCard: LinearLayout
    private lateinit var popupOutput: TextView
    private lateinit var popupSteps: TextView
    private lateinit var keyboardView: FlickKeyboardView
    private lateinit var highlightOverlay: HighlightOverlay
    private lateinit var touchOverlay: View
    private lateinit var primaryButton: Button
    private lateinit var undoButton: Button
    private lateinit var restartButton: Button
    private lateinit var cancelButton: Button

    // 普段のIMEと同じ位置に置くための基礎マージン（inset分は後から足す）。
    private var baseLeftMarginPx = 0
    private var baseRightMarginPx = 0
    private var baseBottomMarginPx = 0

    private var downX = 0f
    private var downY = 0f
    private var firstStepDone = false
    /** 指の経路（ピクセル）。合否は経路全体で判定する。 */
    private val gesturePath = mutableListOf<Pair<Float, Float>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        // 設定画面・キーボードともダーク固定（端末がライトでも同じ見た目で測る）。
        delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_YES
        // IMEはナビゲーションバー領域まで描いて下端にinset分の余白を取る。
        // セットアップも edge-to-edge にして同じ余白を取らないと、
        // キーボードが普段より下（ジェスチャーバー側）にずれる。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        title = getString(R.string.st_adaptive_key_shape_calibration)
        setContentView(buildLayout())
        showLoading()
        loadRealKeyboard()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(): FrameLayout {
        val root = FrameLayout(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        instruction = TextView(this).apply {
            textSize = 20f
            gravity = Gravity.CENTER
            minHeight = dp(64)
        }
        column.addView(instruction)
        progressText = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
        }
        column.addView(progressText)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        column.addView(progressBar)
        feedback = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(230, 126, 0))
            minHeight = dp(28)
        }
        column.addView(feedback)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        primaryButton = Button(this).apply { setOnClickListener { onPrimary() } }
        undoButton = Button(this).apply {
            text = getString(R.string.st_adaptive_key_shape_calibration_undo)
            setOnClickListener {
                val current = calibration ?: return@setOnClickListener
                if (phase == Phase.RUNNING && current.undo()) {
                    feedback.text = ""
                    refreshPrompt()
                }
            }
        }
        restartButton = Button(this).apply {
            text = getString(R.string.st_adaptive_key_shape_calibration_restart)
            setOnClickListener { restart() }
        }
        cancelButton = Button(this).apply {
            text = getString(android.R.string.cancel)
            setOnClickListener { finish() }
        }
        for (button in listOf(primaryButton, undoButton, restartButton, cancelButton)) {
            buttons.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
        }
        column.addView(buttons)
        root.addView(
            column,
            FrameLayout.LayoutParams(-1, -2, Gravity.TOP),
        )

        // 本当のキーボードを、普段のIMEとまったく同じ位置・寸法で置く。
        // 学習値はキー寸法で正規化されるので計算上は位置に依らないが、
        // 指の届き方（ずれの癖）は画面下端からの絶対位置で変わるため、
        // 寄せ（左右）・マージン・高さの丸めまでIME側とそろえる。
        val isLandscape =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val keyboardHeightDp = (if (isLandscape) {
            appPreference.keyboard_height_landscape ?: 220
        } else {
            appPreference.keyboard_height ?: 220
        }).coerceIn(100, 420)
        val keyboardWidthPercent = if (isLandscape) {
            appPreference.keyboard_width_landscape ?: 100
        } else {
            appPreference.keyboard_width ?: 100
        }
        val positionIsEnd = if (isLandscape) {
            appPreference.keyboard_position_landscape ?: true
        } else {
            appPreference.keyboard_position ?: true
        }
        baseLeftMarginPx = dp(
            if (isLandscape) {
                appPreference.keyboard_margin_start_dp_landscape ?: 0
            } else {
                appPreference.keyboard_margin_start_dp ?: 0
            },
        )
        baseRightMarginPx = dp(
            if (isLandscape) {
                appPreference.keyboard_margin_end_dp_landscape ?: 0
            } else {
                appPreference.keyboard_margin_end_dp ?: 0
            },
        )
        // IME側は下マージン設定値をpxとしてそのまま使っているので、ここも合わせる。
        baseBottomMarginPx = if (isLandscape) {
            appPreference.keyboard_vertical_margin_bottom_landscape ?: 0
        } else {
            appPreference.keyboard_vertical_margin_bottom ?: 0
        }
        val keyboardContainer = FrameLayout(this)
        keyboardView = FlickKeyboardView(this).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            // 打鍵は外側のオーバーレイで受ける。キーごとの入力コントローラは作らない。
            setDisplayOnly(true)
            // 静止画としてキャッシュし、提示のたびに全キーを描き直さない。
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        configureKeyboardView(keyboardView)
        keyboardContainer.addView(
            keyboardView,
            FrameLayout.LayoutParams(-1, -1),
        )
        highlightOverlay = HighlightOverlay(this)
        keyboardContainer.addView(highlightOverlay, FrameLayout.LayoutParams(-1, -1))
        touchOverlay = View(this).apply {
            isClickable = true
            setOnTouchListener { _, event -> onKeyboardTouch(event) }
        }
        keyboardContainer.addView(touchOverlay, FrameLayout.LayoutParams(-1, -1))
        val screenWidth = resources.displayMetrics.widthPixels
        val keyboardWidthPx = if (keyboardWidthPercent == 100) {
            FrameLayout.LayoutParams.MATCH_PARENT
        } else {
            (screenWidth * (keyboardWidthPercent / 100f)).toInt()
        }
        root.addView(
            keyboardContainer,
            FrameLayout.LayoutParams(
                keyboardWidthPx,
                dp(keyboardHeightDp),
                Gravity.BOTTOM or if (positionIsEnd) Gravity.END else Gravity.START,
            ).apply {
                leftMargin = baseLeftMarginPx
                rightMargin = baseRightMarginPx
                bottomMargin = baseBottomMarginPx
            },
        )
        // システムバー／カットアウト分だけ、IMEと同じだけ内側へ寄せる。
        // 上部はアクションバー込みのinsetで説明欄が隠れないようにする。
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(0, bars.top, 0, 0)
            (keyboardContainer.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                val left = baseLeftMarginPx + bars.left
                val right = baseRightMarginPx + bars.right
                val bottom = baseBottomMarginPx + bars.bottom
                if (params.leftMargin != left || params.rightMargin != right ||
                    params.bottomMargin != bottom
                ) {
                    params.leftMargin = left
                    params.rightMargin = right
                    params.bottomMargin = bottom
                    keyboardContainer.layoutParams = params
                }
            }
            insets
        }

        // フリック方向のポップアップ。キーの上には何も描かず、ここに大きく出す。
        popupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.rgb(28, 28, 30))
                setStroke(dp(2), Color.rgb(10, 132, 255))
            }
            // 影（elevation）は文字が変わるたびに描き直しが重いので付けない。
            elevation = 0f
            minimumWidth = dp(280)
            visibility = View.GONE
        }
        popupOutput = TextView(this).apply {
            textSize = 44f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }
        popupSteps = TextView(this).apply {
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.25f)
        }
        popupCard.addView(popupOutput)
        popupCard.addView(popupSteps)
        root.addView(
            popupCard,
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply {
                bottomMargin = dp(keyboardHeightDp / 2)
            },
        )
        return root
    }

    private fun configureKeyboardView(view: FlickKeyboardView) {
        view.setPopupWindowAnchorProvider(null)
        view.applyKeyboardTheme(
            themeMode = appPreference.theme_mode,
            currentNightMode = resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK,
            isDynamicColorEnabled = DynamicColors.isDynamicColorAvailable(),
            customBgColor = appPreference.custom_theme_bg_color,
            customKeyColor = appPreference.custom_theme_key_color,
            customSpecialKeyColor = appPreference.custom_theme_special_key_color,
            customKeyTextColor = appPreference.custom_theme_key_text_color,
            customSpecialKeyTextColor = appPreference.custom_theme_special_key_text_color,
            liquidGlassEnable = appPreference.liquid_glass_preference,
            customBorderEnable = appPreference.custom_theme_border_enable,
            customBorderColor = appPreference.custom_theme_border_color,
            liquidGlassKeyAlphaEnable = appPreference.liquid_glass_key_alpha,
            borderWidth = appPreference.custom_theme_border_width,
        )
        view.applyKeySizing(
            keyWidthScalePercent = appPreference.flick_key_width_scale_percent ?: 160,
            keyHeightScalePercent = appPreference.flick_key_height_scale_percent ?: 160,
            iconScalePercent = appPreference.flick_key_icon_scale_percent ?: 80,
            textSizeSp = appPreference.flick_key_text_size_sp ?: 16.0f,
            specialKeyTextSizeSp = appPreference.flick_special_key_text_size_sp ?: 16.0f,
        )
        view.setFlickGuideEnabled(
            enabled = appPreference.flick_keymap_guide_layout ?: false,
            allowMultiCharacterLabels = false,
        )
        view.setOnKeyboardActionListener(object : FlickKeyboardView.OnKeyboardActionListener {
            override fun onPress(action: KeyAction) = Unit
            override fun onAction(action: KeyAction, isFlick: Boolean) = Unit
            override fun onActionLongPress(action: KeyAction) = Unit
            override fun onActionUpAfterLongPress(action: KeyAction) = Unit
            override fun onFlickDirectionChanged(direction: FlickDirection) = Unit
            override fun onFlickActionLongPress(action: KeyAction) = Unit
            override fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean) = Unit
            override fun onLongPressActionCanceled(action: KeyAction) = Unit
        })
    }

    /** 普段使っているレイアウト（配置・割り当てそのもの）を読み込む。 */
    private fun loadRealKeyboard() {
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                loadExistingProfile()
                runCatching {
                    val layouts = keyboardRepository.getLayoutsNotFlowEnsuringStableIds()
                    val selection = resolveInitialCustomKeyboardSelection(
                        layouts = layouts,
                        rememberLast = appPreference.remember_last_custom_keyboard_preference
                            ?: false,
                        savedStableId = appPreference.last_used_custom_keyboard_stable_id,
                    )
                    val meta = selection?.let { layouts.getOrNull(it.index) }
                    if (meta == null) {
                        null
                    } else {
                        val dbLayout = keyboardRepository.getFullLayout(meta.layoutId).first()
                        meta.name to keyboardRepository.convertLayout(dbLayout)
                    }
                }.getOrNull()
            }
            val (name, layout) = loaded ?: (
                getString(R.string.st_adaptive_key_shape_calibration_default_layout) to
                    KeyboardDefaultLayouts.createFlickKanaTemplateLayout(isDefaultKey = true)
                )
            layoutName = name
            keyboardView.setKeyboard(layout)
            keyboardView.post {
                val targets = keyboardView.calibrationTargets()
                targetsById = targets.associateBy { it.keyId }
                val prompts = KeyShapeCalibration.promptsFor(targets)
                calibration = KeyShapeCalibration(prompts)
                if (prompts.isEmpty()) {
                    showNoTargets()
                } else {
                    showIntro()
                }
            }
        }
    }

    private fun showLoading() {
        phase = Phase.LOADING
        instruction.text = getString(R.string.st_adaptive_key_shape_calibration_loading)
        progressText.text = ""
        primaryButton.isEnabled = false
        undoButton.isEnabled = false
        restartButton.isEnabled = false
        popupCard.visibility = View.GONE
        highlightOverlay.setTarget(null)
    }

    private fun showNoTargets() {
        phase = Phase.DONE
        instruction.text = getString(R.string.st_adaptive_key_shape_calibration_no_targets)
        primaryButton.text = getString(R.string.st_adaptive_key_shape_calibration_close)
        primaryButton.isEnabled = true
        primaryButton.visibility = View.VISIBLE
        popupCard.visibility = View.GONE
        highlightOverlay.setTarget(null)
    }

    private fun showIntro() {
        val current = calibration ?: return
        phase = Phase.INTRO
        instruction.text = getString(
            R.string.st_adaptive_key_shape_calibration_intro_real,
            layoutName, current.total,
        )
        progressText.text = getString(
            R.string.st_adaptive_key_shape_calibration_progress, 0, current.total,
        )
        progressBar.max = current.total
        progressBar.progress = 0
        feedback.text = ""
        primaryButton.text = getString(R.string.st_adaptive_key_shape_calibration_start)
        primaryButton.isEnabled = true
        primaryButton.visibility = View.VISIBLE
        undoButton.isEnabled = false
        restartButton.isEnabled = false
        popupCard.visibility = View.GONE
        highlightOverlay.setTarget(null)
    }

    private fun onPrimary() {
        when (phase) {
            Phase.INTRO -> {
                phase = Phase.RUNNING
                refreshPrompt()
            }
            Phase.DONE -> finish()
            else -> Unit
        }
    }

    private fun restart() {
        val targets = targetsById.values.toList()
        if (targets.isEmpty()) return
        calibration = KeyShapeCalibration(KeyShapeCalibration.promptsFor(targets))
        phase = Phase.RUNNING
        feedback.text = ""
        refreshPrompt()
    }

    private fun TextView.setTextIfChanged(newText: CharSequence) {
        if (text?.toString() != newText.toString()) text = newText
    }

    private fun refreshPrompt() {
        val current = calibration ?: return
        val prompt = current.nextPrompt()
        if (prompt == null) {
            finishCalibration()
            return
        }
        firstStepDone = false
        instruction.setTextIfChanged(
            getString(
                R.string.st_adaptive_key_shape_calibration_prompt_output,
                prompt.outputLabel,
            ),
        )
        progressText.setTextIfChanged(
            getString(
                R.string.st_adaptive_key_shape_calibration_progress,
                current.done + 1, current.total,
            ) + if (prompt.repeatCount > 1) {
                " " + getString(
                    R.string.st_adaptive_key_shape_calibration_repeat,
                    prompt.repeatIndex + 1, prompt.repeatCount,
                )
            } else {
                ""
            },
        )
        progressBar.max = current.total
        progressBar.progress = current.done
        primaryButton.visibility = View.GONE
        undoButton.isEnabled = current.done > 0
        restartButton.isEnabled = true
        highlightOverlay.setTarget(targetsById[prompt.keyId])
        showPopup(prompt)
    }

    /** ポップアップに「何を・青いどのキーで・どちらへ」を番号付きで出す。 */
    private fun showPopup(prompt: KeyShapeCalibration.Prompt) {
        popupOutput.setTextIfChanged("「${prompt.outputLabel}」")
        val second = prompt.secondDirection
        popupSteps.setTextIfChanged(when {
            prompt.direction == AdaptiveKeyShape.Cardinal.TAP -> getString(
                R.string.st_adaptive_key_shape_calibration_step_tap, prompt.label,
            )
            second != null && !firstStepDone -> getString(
                R.string.st_adaptive_key_shape_calibration_step_flick2_first,
                prompt.label,
                directionLabel(prompt.direction), directionArrow(prompt.direction),
                directionLabel(second), directionArrow(second),
            )
            second != null -> getString(
                R.string.st_adaptive_key_shape_calibration_step_flick2_second,
                directionLabel(second), directionArrow(second),
            )
            else -> getString(
                R.string.st_adaptive_key_shape_calibration_step_flick,
                prompt.label,
                directionLabel(prompt.direction), directionArrow(prompt.direction),
            )
        })
        if (popupCard.visibility != View.VISIBLE) popupCard.visibility = View.VISIBLE
    }

    private fun onKeyboardTouch(event: MotionEvent): Boolean {
        if (phase != Phase.RUNNING) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                gesturePath.clear()
                gesturePath += event.x to event.y
                firstStepDone = false
            }
            MotionEvent.ACTION_MOVE -> {
                gesturePath += event.x to event.y
                trackIntermediate(event.x, event.y)
            }
            MotionEvent.ACTION_UP -> {
                gesturePath += event.x to event.y
                recordGesture(event.x, event.y)
            }
            MotionEvent.ACTION_CANCEL -> {
                gesturePath.clear()
                firstStepDone = false
                calibration?.nextPrompt()?.let { showPopup(it) }
            }
        }
        return true
    }

    private fun trackIntermediate(x: Float, y: Float) {
        if (firstStepDone) return
        val prompt = calibration?.nextPrompt() ?: return
        if (!prompt.isTwoStep) return
        val target = targetsById[prompt.keyId] ?: return
        if (target.widthPx <= 0 || target.heightPx <= 0) return
        val dx = ((x - downX) / target.widthPx).toDouble()
        val dy = ((y - downY) / target.heightPx).toDouble()
        // どの方向へ動いても進めるのではなく、1段目の方向へ進んだときだけ
        // 2段目の案内へ切り替える。
        val angle = Math.toRadians(AdaptiveKeyShape.baseAngleDeg(prompt.direction))
        val projection = dx * kotlin.math.cos(angle) + dy * kotlin.math.sin(angle)
        if (projection >= FLICK_THRESHOLD) {
            firstStepDone = true
            showPopup(prompt)
        }
    }

    private fun recordGesture(upX: Float, upY: Float) {
        val current = calibration ?: return
        val prompt = current.nextPrompt() ?: return
        val target = targetsById[prompt.keyId] ?: return
        if (target.widthPx <= 0 || target.heightPx <= 0) return
        val centerX = target.leftPx + target.widthPx / 2f
        val centerY = target.topPx + target.heightPx / 2f
        val dxNorm = ((downX - centerX) / target.widthPx).toDouble()
        val dyNorm = ((downY - centerY) / target.heightPx).toDouble()
        // 青いキーから大きく外れた打鍵は、意図が読めないので教師にしない。
        if (hypot(dxNorm, dyNorm) > MAX_DOWN_OFFSET) {
            feedback.text = getString(
                R.string.st_adaptive_key_shape_calibration_retry_wrong_key, prompt.label,
            )
            firstStepDone = false
            showPopup(prompt)
            return
        }
        // 合否は経路全体で、本番判定より狭くない基準で見る
        // （KeyShapeCalibration.analyzeGesture）。
        val points = gesturePath.map { (x, y) ->
            AdaptiveKeyShape.Pt(
                ((x - downX) / target.widthPx).toDouble(),
                ((y - downY) / target.heightPx).toDouble(),
            )
        }
        gesturePath.clear()
        val verdict = KeyShapeCalibration.analyzeGesture(prompt, points)
        if (!verdict.accepted) {
            val second = prompt.secondDirection
            feedback.text = when (verdict.reject) {
                KeyShapeCalibration.GestureReject.TOO_SMALL -> getString(
                    R.string.st_adaptive_key_shape_calibration_retry_too_small,
                )
                KeyShapeCalibration.GestureReject.TAP_MOVED -> getString(
                    R.string.st_adaptive_key_shape_calibration_retry_tap, prompt.label,
                )
                KeyShapeCalibration.GestureReject.SECOND_DIRECTION ->
                    if (second != null) {
                        getString(
                            R.string.st_adaptive_key_shape_calibration_retry_second,
                            directionLabel(second), directionArrow(second),
                        )
                    } else {
                        getString(
                            R.string.st_adaptive_key_shape_calibration_retry_flick,
                            prompt.label, directionLabel(prompt.direction),
                            directionArrow(prompt.direction),
                        )
                    }
                else -> if (second != null) {
                    getString(
                        R.string.st_adaptive_key_shape_calibration_retry_flick2,
                        prompt.label, directionLabel(prompt.direction),
                        directionLabel(second),
                        directionArrow(prompt.direction) + directionArrow(second),
                    )
                } else {
                    getString(
                        R.string.st_adaptive_key_shape_calibration_retry_flick,
                        prompt.label, directionLabel(prompt.direction),
                        directionArrow(prompt.direction),
                    )
                }
            }
            firstStepDone = false
            showPopup(prompt)
            return
        }
        feedback.text = ""
        current.record(
            dxNorm, dyNorm,
            verdict.flickDxNorm, verdict.flickDyNorm,
            verdict.secondDxNorm, verdict.secondDyNorm,
        )
        refreshPrompt()
    }

    private fun finishCalibration() {
        val current = calibration ?: return
        phase = Phase.DONE
        val result = current.finish()
        progressBar.progress = current.total
        progressText.text = getString(
            R.string.st_adaptive_key_shape_calibration_progress,
            current.total, current.total,
        )
        popupCard.visibility = View.GONE
        highlightOverlay.setTarget(null)
        instruction.text = if (result.accepted) {
            lifecycleScope.launch(Dispatchers.IO) { saveProfile() }
            getString(
                R.string.st_adaptive_key_shape_calibration_done,
                result.keysCalibrated, "%.3f".format(result.meanOffset),
            ) + "\n" + getString(R.string.st_adaptive_key_shape_calibration_next)
        } else {
            getString(R.string.st_adaptive_key_shape_calibration_failed, result.reason)
        }
        primaryButton.text = getString(R.string.st_adaptive_key_shape_calibration_close)
        primaryButton.isEnabled = true
        primaryButton.visibility = View.VISIBLE
        undoButton.isEnabled = false
        restartButton.isEnabled = true
        cancelButton.visibility = View.GONE
    }

    private fun loadExistingProfile() {
        runCatching {
            val file = File(filesDir, PROFILE_FILE)
            if (file.isFile) AdaptiveKeyShape.deserialize(file.readText())
        }
    }

    private fun saveProfile() {
        runCatching {
            File(filesDir, PROFILE_FILE).writeText(AdaptiveKeyShape.serialize() + "\n")
        }
    }

    private fun directionLabel(dir: AdaptiveKeyShape.Cardinal): String = getString(
        when (dir) {
            AdaptiveKeyShape.Cardinal.TAP -> R.string.st_adaptive_key_shape_dir_tap
            AdaptiveKeyShape.Cardinal.LEFT -> R.string.st_adaptive_key_shape_dir_left
            AdaptiveKeyShape.Cardinal.TOP -> R.string.st_adaptive_key_shape_dir_top
            AdaptiveKeyShape.Cardinal.RIGHT -> R.string.st_adaptive_key_shape_dir_right
            AdaptiveKeyShape.Cardinal.BOTTOM -> R.string.st_adaptive_key_shape_dir_bottom
            AdaptiveKeyShape.Cardinal.TOP_LEFT -> R.string.st_adaptive_key_shape_dir_top_left
            AdaptiveKeyShape.Cardinal.TOP_RIGHT -> R.string.st_adaptive_key_shape_dir_top_right
            AdaptiveKeyShape.Cardinal.BOTTOM_LEFT -> R.string.st_adaptive_key_shape_dir_bottom_left
            AdaptiveKeyShape.Cardinal.BOTTOM_RIGHT -> R.string.st_adaptive_key_shape_dir_bottom_right
        }
    )

    private fun directionArrow(dir: AdaptiveKeyShape.Cardinal): String = when (dir) {
        AdaptiveKeyShape.Cardinal.TAP -> ""
        AdaptiveKeyShape.Cardinal.LEFT -> "←"
        AdaptiveKeyShape.Cardinal.TOP -> "↑"
        AdaptiveKeyShape.Cardinal.RIGHT -> "→"
        AdaptiveKeyShape.Cardinal.BOTTOM -> "↓"
        AdaptiveKeyShape.Cardinal.TOP_LEFT -> "↖"
        AdaptiveKeyShape.Cardinal.TOP_RIGHT -> "↗"
        AdaptiveKeyShape.Cardinal.BOTTOM_LEFT -> "↙"
        AdaptiveKeyShape.Cardinal.BOTTOM_RIGHT -> "↘"
    }

    /** 押すキーを青く色付けするオーバーレイ。キー上に矢印は描かない。 */
    private class HighlightOverlay(context: android.content.Context) : View(context) {
        private var target: KeyShapeCalibration.CalibrationTarget? = null
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 10, 132, 255)
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(10, 132, 255)
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }

        fun setTarget(newTarget: KeyShapeCalibration.CalibrationTarget?) {
            val old = target
            if (old == newTarget) return
            target = newTarget
            // 全面ではなく、消える矩形と出る矩形だけ描き直す。
            old?.let { invalidate(it.leftPx, it.topPx, it.leftPx + it.widthPx, it.topPx + it.heightPx) }
            newTarget?.let {
                invalidate(it.leftPx, it.topPx, it.leftPx + it.widthPx, it.topPx + it.heightPx)
            }
            if (old == null && newTarget == null) invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val current = target ?: return
            val rect = RectF(
                current.leftPx.toFloat(),
                current.topPx.toFloat(),
                (current.leftPx + current.widthPx).toFloat(),
                (current.topPx + current.heightPx).toFloat(),
            )
            val radius = 16f * resources.displayMetrics.density
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
        }
    }

    companion object {
        private const val PROFILE_FILE = "adaptive_key_shape_profile.txt"
        private const val FLICK_THRESHOLD = 0.25
        private const val MAX_DOWN_OFFSET = 0.85
    }
}
