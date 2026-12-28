package com.kazumaproject.markdownhelperkeyboard.setting_activity

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape
import com.kazumaproject.custom_keyboard.view.KeyShapeCalibration
import com.kazumaproject.markdownhelperkeyboard.R
import java.io.File
import kotlin.math.hypot

/**
 * キー判定セットアップ（キャリブレーション）の専用画面。
 *
 * 以前は設定画面上の小さいダイアログで、キーボードを出さないと
 * どこを押せばいいか分からず、範囲外タップで消えてしまった。
 * ここでは実キーボードに依存せず、画面下部に12キー配列を常時表示して
 * 提示キーを光らせる。タップで画面が消えることはなく、
 * 途中キャンセル・1つ戻る・最初からやり直しができる。
 *
 * 打鍵位置は提示キーの中心・寸法基準で正規化して
 * [KeyShapeCalibration] へ渡すだけ。保存するのはキー別パラメータのみ。
 */
class KeyShapeCalibrationActivity : AppCompatActivity() {

    private enum class Phase { INTRO, RUNNING, DONE }

    private var calibration = KeyShapeCalibration()
    private var phase = Phase.INTRO

    private lateinit var instruction: TextView
    private lateinit var progressText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var feedback: TextView
    private lateinit var grid: GridLayout
    private lateinit var primaryButton: Button
    private lateinit var undoButton: Button
    private lateinit var restartButton: Button
    private lateinit var cancelButton: Button
    private val cells = LinkedHashMap<String, TextView>()

    private var downX = 0f
    private var downY = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.st_adaptive_key_shape_calibration)
        loadExistingProfile()
        setContentView(buildLayout())
        showIntro()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildLayout(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        instruction = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            minHeight = dp(96)
        }
        root.addView(instruction)
        progressText = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.LTGRAY)
        }
        root.addView(progressText)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = calibration.total
        }
        root.addView(progressBar)
        feedback = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(255, 193, 7))
            minHeight = dp(28)
        }
        root.addView(feedback)

        // 12キー配列（実キーボードと同じ並び）。画面下部に寄せて指の動きを本番に近づける。
        root.addView(TextView(this), LinearLayout.LayoutParams(-1, 0, 1f))
        grid = GridLayout(this).apply {
            columnCount = 3
            rowCount = 4
        }
        for (label in KEY_LABELS) {
            val cell = TextView(this).apply {
                text = label
                textSize = 26f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
            }
            cells[label] = cell
            grid.addView(
                cell,
                GridLayout.LayoutParams(
                    GridLayout.spec(GridLayout.UNDEFINED, 1f),
                    GridLayout.spec(GridLayout.UNDEFINED, 1f),
                ).apply {
                    width = 0
                    height = dp(72)
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                },
            )
        }
        grid.setOnTouchListener { _, event -> onGridTouch(event) }
        root.addView(grid)

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        primaryButton = Button(this).apply { setOnClickListener { onPrimary() } }
        undoButton = Button(this).apply {
            text = getString(R.string.st_adaptive_key_shape_calibration_undo)
            setOnClickListener {
                if (phase == Phase.RUNNING && calibration.undo()) {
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
            setOnClickListener { finish() } // 保存せずに閉じる
        }
        for (b in listOf(primaryButton, undoButton, restartButton, cancelButton)) {
            buttons.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(buttons)
        return root
    }

    private fun onPrimary() {
        when (phase) {
            Phase.INTRO -> {
                phase = Phase.RUNNING
                refreshPrompt()
            }
            Phase.DONE -> finish()
            Phase.RUNNING -> Unit
        }
    }

    private fun restart() {
        calibration = KeyShapeCalibration()
        phase = Phase.RUNNING
        feedback.text = ""
        refreshPrompt()
    }

    private fun showIntro() {
        phase = Phase.INTRO
        instruction.text = getString(R.string.st_adaptive_key_shape_calibration_intro)
        progressText.text = getString(
            R.string.st_adaptive_key_shape_calibration_progress, 0, calibration.total,
        )
        progressBar.progress = 0
        feedback.text = ""
        primaryButton.text = getString(R.string.st_adaptive_key_shape_calibration_start)
        primaryButton.visibility = Button.VISIBLE
        undoButton.isEnabled = false
        restartButton.isEnabled = false
        highlight(null)
    }

    private fun refreshPrompt() {
        val prompt = calibration.nextPrompt()
        if (prompt == null) {
            finishCalibration()
            return
        }
        val dirLabel = directionLabel(prompt.direction)
        instruction.text = if (prompt.direction == AdaptiveKeyShape.Cardinal.TAP) {
            getString(R.string.st_adaptive_key_shape_calibration_prompt_tap, prompt.label)
        } else {
            getString(
                R.string.st_adaptive_key_shape_calibration_prompt_flick,
                prompt.label, dirLabel, directionArrow(prompt.direction),
            )
        }
        progressText.text = getString(
            R.string.st_adaptive_key_shape_calibration_progress,
            calibration.done + 1, calibration.total,
        )
        progressBar.progress = calibration.done
        primaryButton.visibility = Button.GONE
        undoButton.isEnabled = calibration.done > 0
        restartButton.isEnabled = true
        highlight(prompt)
    }

    private fun highlight(prompt: KeyShapeCalibration.Prompt?) {
        for ((label, cell) in cells) {
            val target = prompt != null && label == prompt.keyId
            cell.background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(if (target) Color.rgb(10, 132, 255) else Color.rgb(44, 44, 46))
                if (target) setStroke(dp(3), Color.WHITE)
            }
            cell.typeface = if (target) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            cell.text = if (target && prompt.direction != AdaptiveKeyShape.Cardinal.TAP) {
                "$label\n${directionArrow(prompt.direction)}"
            } else {
                label
            }
            cell.textSize = if (target) 30f else 26f
        }
    }

    private fun onGridTouch(event: MotionEvent): Boolean {
        if (phase != Phase.RUNNING) return true // 開始前・完了後は受け付けない（消えもしない）
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_UP -> recordGesture(event.x, event.y)
            MotionEvent.ACTION_CANCEL -> Unit
        }
        return true
    }

    private fun recordGesture(upX: Float, upY: Float) {
        val prompt = calibration.nextPrompt() ?: return
        val cell = cells[prompt.keyId] ?: return
        if (cell.width == 0 || cell.height == 0) return
        val centerX = cell.left + cell.width / 2f
        val centerY = cell.top + cell.height / 2f
        val dxNorm = ((downX - centerX) / cell.width).toDouble()
        val dyNorm = ((downY - centerY) / cell.height).toDouble()
        val flickDx = ((upX - downX) / cell.width).toDouble()
        val flickDy = ((upY - downY) / cell.height).toDouble()

        if (prompt.direction != AdaptiveKeyShape.Cardinal.TAP) {
            // フリック不足・方向違いは進めず、その場でやり直してもらう。
            val actual = AdaptiveKeyShape.fixedCardinal(flickDx, flickDy, FLICK_THRESHOLD)
            if (actual != prompt.direction) {
                feedback.text = getString(
                    R.string.st_adaptive_key_shape_calibration_retry_flick,
                    prompt.label, directionLabel(prompt.direction),
                    directionArrow(prompt.direction),
                )
                return
            }
        } else if (hypot(flickDx, flickDy) >= FLICK_THRESHOLD * 2) {
            feedback.text = getString(
                R.string.st_adaptive_key_shape_calibration_retry_tap, prompt.label,
            )
            return
        }
        feedback.text = ""
        calibration.record(dxNorm, dyNorm, flickDx, flickDy)
        refreshPrompt()
    }

    private fun finishCalibration() {
        phase = Phase.DONE
        val result = calibration.finish()
        progressBar.progress = calibration.total
        progressText.text = getString(
            R.string.st_adaptive_key_shape_calibration_progress,
            calibration.total, calibration.total,
        )
        highlight(null)
        instruction.text = if (result.accepted) {
            saveProfile()
            getString(
                R.string.st_adaptive_key_shape_calibration_done,
                result.keysCalibrated, "%.3f".format(result.meanOffset),
            ) + "\n" + getString(R.string.st_adaptive_key_shape_calibration_next)
        } else {
            getString(R.string.st_adaptive_key_shape_calibration_failed, result.reason)
        }
        primaryButton.text = getString(R.string.st_adaptive_key_shape_calibration_close)
        primaryButton.visibility = Button.VISIBLE
        undoButton.isEnabled = false
        restartButton.isEnabled = true
        cancelButton.visibility = Button.GONE
    }

    /** 既存プロファイルを読み込んでから上書き保存する（他キーの学習を消さない）。 */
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
        }
    )

    private fun directionArrow(dir: AdaptiveKeyShape.Cardinal): String = when (dir) {
        AdaptiveKeyShape.Cardinal.TAP -> ""
        AdaptiveKeyShape.Cardinal.LEFT -> "←"
        AdaptiveKeyShape.Cardinal.TOP -> "↑"
        AdaptiveKeyShape.Cardinal.RIGHT -> "→"
        AdaptiveKeyShape.Cardinal.BOTTOM -> "↓"
    }

    companion object {
        private const val PROFILE_FILE = "adaptive_key_shape_profile.txt"
        private const val FLICK_THRESHOLD = 0.25
        private val KEY_LABELS = listOf(
            "あ", "か", "さ",
            "た", "な", "は",
            "ま", "や", "ら",
            "小", "わ", "、",
        )
    }
}
