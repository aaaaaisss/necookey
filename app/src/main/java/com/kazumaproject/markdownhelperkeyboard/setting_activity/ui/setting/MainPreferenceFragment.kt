package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CorrectionLog
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.Phase1Diagnostics
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenContextStore
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.SumireLmTableStore
import com.kazumaproject.markdownhelperkeyboard.ime_service.screen_context.ScreenContextAccessibilityService
import com.kazumaproject.markdownhelperkeyboard.diagnostics.FreezeLogFile
import com.kazumaproject.markdownhelperkeyboard.diagnostics.FreezeWatchdog
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import javax.inject.Inject

/**
 * necookey の設定カテゴリ画面 (res/xml/pref_main.xml)。
 * 設定ホーム ([SettingMainFragment]) から rootKey = screen_* で開かれ、そのカテゴリの項目だけを表示する。
 * 行の見た目: Theme.Necookey.Settings の preferenceTheme（settings_pref_*）＋ [SettingsPreferenceAdapter]（角丸カード）。
 * 他カテゴリの項目は findPreference が null を返すので bind* は何もしない。
 */
@AndroidEntryPoint
class MainPreferenceFragment : AsyncPreferenceFragment() {

    override val preferencesXmlRes: Int = R.xml.pref_main

    @Inject
    lateinit var appPreference: AppPreference

    @Inject
    lateinit var nextWordRepository: NextWordRepository

    private lateinit var packageInfo: android.content.pm.PackageInfo

    override suspend fun preparePreferenceData(context: android.content.Context) {
        packageInfo = settingsIo(SettingsLoadStage.PACKAGE_INFO) {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
    }

    private val exportLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@registerForActivityResult
            runCatching {
                writeTextToUri(uri, AppPreference.exportAllToJson())
            }.onSuccess {
                toast(getString(R.string.settings_backup_exported))
            }.onFailure {
                toast(getString(R.string.settings_backup_export_failed, it.message ?: ""))
            }
        }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val json = withContext(Dispatchers.IO) { readTextFromUri(uri) }
                    AppPreference.importAllFromJson(json, replaceAll = true)
                    AppPreference.migratePredictionLookaheadPreferenceIfNeeded()
                    toast(getString(R.string.settings_backup_imported))
                    requireActivity().recreate()
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    toast(getString(R.string.settings_backup_import_failed, e.message ?: ""))
                }
            }
        }

    /** 変換の表（リランカー）の zip を選ぶ（SAF）。展開は IO で、進み具合は行の説明に出す。 */
    private val sumireLmTableLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            importSumireLmTable(uri)
        }

    /** AI（S9）のモデル（kkc_lex*.bin・kkc_model*.bin）を選ぶ（SAF、複数可）。 */
    private val s9ModelLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            importS9Model(uris)
        }

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setDivider(null)
        listView.clipToPadding = false
        listView.itemAnimator = null
        listView.addItemDecoration(SettingsCardDecoration())
    }

    /** 行の背景（角丸カード・押下の波紋）と見出しの間隔を付けるアダプタ。 */
    override fun onCreateAdapter(preferenceScreen: androidx.preference.PreferenceScreen): androidx.recyclerview.widget.RecyclerView.Adapter<*> =
        SettingsPreferenceAdapter(preferenceScreen)

    /** 入れ子の PreferenceScreen（各カテゴリの「詳細設定」）を同じ画面クラスで開く。 */
    override fun onNavigateToScreen(preferenceScreen: androidx.preference.PreferenceScreen) {
        // 同じ destination への遷移なので navigateSafely（自己遷移を無視する）は使わない。
        runCatching {
            androidx.navigation.fragment.NavHostFragment.findNavController(this).navigate(
            R.id.categorySettingsFragment,
            androidx.core.os.bundleOf(
                androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT to preferenceScreen.key,
                ARG_TITLE to preferenceScreen.title?.toString().orEmpty(),
            ),
            settingsNavOptions,
            )
        }.onFailure { Timber.w(it, "Cannot open nested settings screen") }
    }

    override fun onPreferencesReady(savedInstanceState: Bundle?, rootKey: String?) {
        bindInputSection()
        bindCandidateSection()
        bindDictionarySection()
        bindClipboardSection()
        bindBackupAndAboutSection()
    }

    override fun onPreferencesResumed() {
        updateCursorMoveTargetPairsSummary()
        refreshNextWordSummary()
        refreshCorrectionLogSummary()
        refreshScreenContextStatus()
        refreshSumireLmTableSummary()
        refreshS9ModelSummary()
        promptScreenContextAccessibilityOnce()
    }

    override fun onDestroyView() {
        runCatching { listView.adapter = null }
        super.onDestroyView()
    }

    // ---- 画面の文脈（ユーザー補助、既定オフ） ----

    private fun bindScreenContextSection() {
        findPreference<Preference>(ScreenContextAccessibilityService.PREF_KEY)?.setOnPreferenceChangeListener { _, newValue ->
            if (newValue == true && !isScreenContextServiceEnabled()) {
                // ユーザー補助はアプリからオンにできないので設定画面を開く（そこで necookey の項目をオンにする）。
                openAccessibilitySettings()
            }
            if (newValue == false) ScreenContextStore.clearScreen()
            true
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            Timber.w(e, "accessibility settings not available")
        }
    }

    /**
     * 画面の文脈はアプリの設定では既定オン（2026-11-15）だが、ユーザー補助は Android の決まりでユーザーが端末の設定でオンにするしかない。
     * アプリの設定がオンでサービスが有効でなければ、1 回だけ説明して端末のユーザー補助の設定へ案内する（勝手には有効にしない）。
     * 「あとで」でも二度は出さない（状態の項目のタップでいつでも開ける）。
     */
    private fun promptScreenContextAccessibilityOnce() {
        val ctx = context ?: return
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
        if (prefs.getBoolean(PREF_SCREEN_CONTEXT_PROMPT_SHOWN, false)) return
        if (!prefs.getBoolean(ScreenContextAccessibilityService.PREF_KEY, true)) return
        if (isScreenContextServiceEnabled()) return
        prefs.edit().putBoolean(PREF_SCREEN_CONTEXT_PROMPT_SHOWN, true).apply()
        AlertDialog.Builder(ctx)
            .setTitle(R.string.st_screen_context_prompt_title)
            .setMessage(R.string.st_screen_context_prompt_message)
            .setPositiveButton(R.string.st_screen_context_prompt_open) { _, _ -> openAccessibilitySettings() }
            .setNegativeButton(R.string.st_screen_context_prompt_later, null)
            .show()
    }

    private fun isScreenContextServiceEnabled(): Boolean {
        val ctx = context ?: return false
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val name = ComponentName(ctx, ScreenContextAccessibilityService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == name }
    }

    // ---- 入力・キー操作 ----

    private fun bindInputSection() {
        bindScreenContextSection()

        findPreference<Preference>("delete_key_flick_left_targets_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.deleteKeyFlickTargetsFragment)
            true
        }

        findPreference<Preference>("cursor_move_after_commit_target_pairs_preference")?.apply {
            updateCursorMoveTargetPairsSummary()
            setOnPreferenceClickListener {
                navigateSafely(R.id.cursorMoveTargetPairsFragment)
                true
            }
        }
    }

    private fun updateCursorMoveTargetPairsSummary() {
        // 説明は今の記号だけ（例「「」 （）」）。未設定なら「未設定」
        findPreference<Preference>("cursor_move_after_commit_target_pairs_preference")?.summary =
            appPreference.cursor_move_after_commit_target_pairs_preference.joinToString(" ")
                .ifBlank { getString(R.string.cursor_move_target_pairs_not_set) }
    }

    // ---- 変換候補 ----

    private fun bindCandidateSection() {
        findPreference<Preference>("candidate_view_height_setting_fragment_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.candidateViewHeightSettingFragment)
            true
        }

    }

    // ---- 辞書・学習 ----

    private fun bindDictionarySection() {
        findPreference<Preference>("custom_keyboard_list_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.keyboardListFragment)
            true
        }
        findPreference<Preference>("keyboard_screen_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.keyboardSettingFragment)
            true
        }
        findPreference<Preference>("home_learn_dictionary_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.navigation_learn_dictionary)
            true
        }
        findPreference<Preference>("home_user_dictionary_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.navigation_user_dictionary)
            true
        }
        findPreference<Preference>("ng_word_list_preference")?.setOnPreferenceClickListener {
            navigateSafely(R.id.ngWordFragment)
            true
        }

        findPreference<Preference>("next_word_learning_view_preference")?.setOnPreferenceClickListener {
            showNextWordEntries()
            true
        }

        findPreference<Preference>("next_word_learning_clear_preference")?.setOnPreferenceClickListener {
            AlertDialog.Builder(requireContext())
                .setMessage(R.string.next_word_learning_clear_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        nextWordRepository.deleteAll()
                        refreshNextWordSummary()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
        refreshNextWordSummary()
        bindCorrectionLogSection()
        bindPhase1DiagnosticsSection()
        bindAdaptiveKeyShapeSection()
        bindSumireLmTableSection()
        bindS9ModelSection()
    }

    // ---- 変換ミスの記録・画面の文脈の状態 ----

    private fun correctionLogFile() = java.io.File(requireContext().filesDir, CorrectionLog.FILE_NAME)

    private fun bindCorrectionLogSection() {
        findPreference<Preference>("correction_log_view_preference")?.setOnPreferenceClickListener {
            showCorrectionLog()
            true
        }
        findPreference<Preference>("screen_context_status_preference")?.setOnPreferenceClickListener {
            // ユーザー補助が有効でなければ端末の設定を開く（画面の文脈を使うにはそこでオンにする）
            if (!isScreenContextServiceEnabled()) openAccessibilitySettings()
            refreshScreenContextStatus()
            true
        }
        refreshCorrectionLogSummary()
        refreshScreenContextStatus()
    }

    private fun refreshCorrectionLogSummary() {
        val pref = findPreference<Preference>("correction_log_view_preference") ?: return
        if (view == null) return
        val file = correctionLogFile()
        viewLifecycleOwner.lifecycleScope.launch {
            val n = withContext(Dispatchers.IO) { runCatching { CorrectionLog.read(file).size }.getOrDefault(0) }
            pref.title = getString(R.string.st_correction_log_view, n)
        }
    }

    private fun refreshScreenContextStatus() {
        val pref = findPreference<Preference>("screen_context_status_preference") ?: return
        val st = ScreenContextStore.stats(System.currentTimeMillis())
        pref.summary = getString(
            R.string.st_screen_context_status_summary,
            getString(if (st.serviceConnected) R.string.st_screen_context_connected else R.string.st_screen_context_not_connected),
            st.screenWords, st.editorWords, st.commitEntries, st.conversions, st.changedByContext,
        ) + "\n" + screenContextDetail()
    }

    /** 確認用の詳しい状態（2026-11-15）: ユーザー補助の直近の読み取り・直前の文脈ありの変換で加点した語・リランカーを止めた回数。 */
    private fun screenContextDetail(): String {
        val now = System.currentTimeMillis()
        val cap = ScreenContextStore.lastCapture
        val capText = if (cap == null) "なし" else
            "${(now - cap.time) / 1000} 秒前・${cap.pkg.ifEmpty { "-" }}・${cap.result}・語 ${cap.words}"
        val lat = ScreenContextStore.lastLattice
        val latText = if (lat == null) "なし" else {
            val l = lat.layers
            "「${lat.input}」加点した語: ${lat.words.joinToString("・").ifEmpty { "なし" }}（文脈の語 入力欄 ${l[1] ?: 0}・確定 ${l[2] ?: 0}・画面 ${l[4] ?: 0}・他アプリ ${l[8] ?: 0}）"
        }
        return "画面の直近の読み取り: $capText\n直前の文脈ありの変換: $latText\nリランカーが文脈の語の 1 位を守った: ${ScreenContextStore.rerankKeptContext} 回\n版: ${com.kazumaproject.markdownhelperkeyboard.BuildConfig.VERSION_NAME}"
    }

    /** 記録の一覧（新しい順）。全部コピー（読み・最初の変換・確定・直し方・ctx のタブ区切り、1 件 1 行）・消去。 */
    private fun showCorrectionLog() {
        val context = requireContext()
        val file = correctionLogFile()
        viewLifecycleOwner.lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { runCatching { CorrectionLog.read(file) }.getOrDefault(emptyList()) }
            if (!isAdded) return@launch
            // 2026-11-07 端末: 200 件を選択可能な 1 つの TextView に載せると開いた直後に約 9 秒固まった。
            // 行ごとの ListView（見える行だけ作る）にし、文字列は IO スレッドで作る。コピーは「全部コピー」で。
            val fmt = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.JAPAN)
            val rows = withContext(Dispatchers.Default) {
                if (entries.isEmpty()) listOf(getString(R.string.st_correction_log_empty)) else entries.map {
                    "${fmt.format(java.util.Date(it.time))} [${it.kind}${if (it.ctx) "・文脈" else ""}] ${it.reading}\n  ${it.shown} → ${it.chosen}"
                }
            }
            if (!isAdded) return@launch
            val padding = (12 * resources.displayMetrics.density).toInt()
            val scroll = android.widget.ListView(context).apply {
                adapter = object : android.widget.ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, rows) {
                    override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View =
                        (super.getView(position, convertView, parent) as TextView).apply {
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            setPadding(padding, padding / 2, padding, padding / 2)
                        }
                }
            }
            AlertDialog.Builder(context)
                .setTitle(R.string.st_correction_log_view_title)
                .setView(scroll)
                .setPositiveButton(R.string.st_correction_log_copy) { _, _ ->
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("necookey corrections", CorrectionLog.copyText(entries)))
                    Toast.makeText(context, R.string.st_correction_log_copied, Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton(R.string.st_correction_log_clear) { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { runCatching { CorrectionLog.clear(file) } }
                        if (isAdded) {
                            Toast.makeText(context, R.string.st_correction_log_cleared, Toast.LENGTH_SHORT).show()
                            refreshCorrectionLogSummary()
                        }
                    }
                }
                .setNegativeButton(R.string.st_correction_log_close, null)
                .show()
                .also { dialog ->
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = entries.isNotEmpty()
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = entries.isNotEmpty()
                }
        }
    }

    // ---- 第1期実機確認ログ（数字のみ、ファイル保存） ----

    /** 保存先は外部ファイル領域（Android/data/<package>/files/）、無ければ内部 files/。 */
    private fun phase1DiagnosticsFile(): java.io.File {
        val ctx = requireContext()
        val ext = java.io.File(ctx.getExternalFilesDir(null), Phase1Diagnostics.FILE_NAME)
        return if (ext.isFile) ext else java.io.File(ctx.filesDir, Phase1Diagnostics.FILE_NAME)
    }

    private fun bindPhase1DiagnosticsSection() {
        findPreference<Preference>("phase1_diagnostics_view_preference")?.setOnPreferenceClickListener {
            val context = requireContext()
            val file = phase1DiagnosticsFile()
            viewLifecycleOwner.lifecycleScope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching { if (file.isFile) file.readText() else "" }.getOrDefault("")
                }
                if (!isAdded) return@launch
                AlertDialog.Builder(context)
                    .setTitle(R.string.st_phase1_diagnostics_view)
                    .setMessage(text.ifBlank { getString(R.string.st_phase1_diagnostics_empty) })
                    .setPositiveButton(R.string.st_correction_log_copy) { _, _ ->
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(ClipData.newPlainText("necookey phase1 diagnostics", text))
                        Toast.makeText(context, R.string.st_phase1_diagnostics_copied, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(R.string.st_correction_log_close, null)
                    .show()
            }
            true
        }
    }

    // ---- キー判定の適応（キャリブレーション） ----

    /**
     * セットアップ: 提示キーを順にタップ／フリックしてもらい、打鍵位置のずれから
     * 判定形状を決める。保存するのはキー別パラメータだけで、文字列は残さない。
     */
    private fun bindAdaptiveKeyShapeSection() {
        findPreference<Preference>("adaptive_key_shape_calibration_preference")
            ?.setOnPreferenceClickListener {
                val context = requireContext()
                val calibration =
                    com.kazumaproject.custom_keyboard.view.KeyShapeCalibration()
                val promptView = TextView(context).apply {
                    textSize = 28f
                    gravity = android.view.Gravity.CENTER
                    setPadding(0, 48, 0, 48)
                }
                fun refreshPrompt() {
                    val prompt = calibration.nextPrompt()
                    promptView.text = if (prompt == null) "完了" else {
                        val dir = when (prompt.direction) {
                            com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Cardinal.TAP -> "タップ"
                            com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Cardinal.LEFT -> "左フリック"
                            com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Cardinal.TOP -> "上フリック"
                            com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Cardinal.RIGHT -> "右フリック"
                            com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Cardinal.BOTTOM -> "下フリック"
                        }
                        "「${prompt.label}」を$dir\n${calibration.done + 1} / ${calibration.total}"
                    }
                }
                refreshPrompt()
                var downX = 0f
                var downY = 0f
                promptView.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            downX = event.x; downY = event.y; true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            val w = view.width.coerceAtLeast(1).toFloat()
                            val h = view.height.coerceAtLeast(1).toFloat()
                            calibration.record(
                                dxNorm = ((downX - w / 2) / w).toDouble(),
                                dyNorm = ((downY - h / 2) / h).toDouble(),
                                flickDxNorm = ((event.x - downX) / w).toDouble(),
                                flickDyNorm = ((event.y - downY) / h).toDouble(),
                            )
                            if (calibration.isFinished) {
                                val result = calibration.finish()
                                if (result.accepted) {
                                    // パラメータだけを保存（IME側が読み込む）。
                                    runCatching {
                                        java.io.File(
                                            context.filesDir, "adaptive_key_shape_profile.txt",
                                        ).writeText(
                                            com.kazumaproject.custom_keyboard.view
                                                .AdaptiveKeyShape.serialize() + "\n"
                                        )
                                    }
                                    Toast.makeText(
                                        context,
                                        getString(
                                            R.string.st_adaptive_key_shape_calibration_done,
                                            result.keysCalibrated,
                                            "%.3f".format(result.meanOffset),
                                        ),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        getString(
                                            R.string.st_adaptive_key_shape_calibration_failed,
                                            result.reason,
                                        ),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                            refreshPrompt()
                            true
                        }
                        else -> false
                    }
                }
                AlertDialog.Builder(context)
                    .setTitle(R.string.st_adaptive_key_shape_calibration)
                    .setView(promptView)
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
    }

    // ---- AI の印（S9）のモデル ----

    private var s9Importing = false

    private fun bindS9ModelSection() {
        findPreference<Preference>("s9_model_import_preference")?.setOnPreferenceClickListener {
            if (!s9Importing) s9ModelLauncher.launch(arrayOf("application/octet-stream", "*/*"))
            true
        }
        findPreference<Preference>("s9_model_delete_preference")?.setOnPreferenceClickListener {
            val context = requireContext().applicationContext
            com.kazumaproject.markdownhelperkeyboard.s9.S9Engine.delete(context)
            toast(getString(R.string.st_s9_model_deleted))
            view?.postDelayed({ if (isAdded) refreshS9ModelSummary() }, 300)
            true
        }
        refreshS9ModelSummary()
    }

    private fun refreshS9ModelSummary() {
        val pref = findPreference<Preference>("s9_model_import_preference") ?: return
        if (view == null || s9Importing) return
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val (bytes, partial, bundled) = withContext(Dispatchers.IO) {
                val e = com.kazumaproject.markdownhelperkeyboard.s9.S9Engine
                val d = e.modelDir(context)
                val any = java.io.File(d, e.LEX).isFile || java.io.File(d, e.MODEL).isFile
                val b = e.installedBytes(context)
                Triple(b, b == null && any, e.bundled(context))
            }
            if (!isAdded) return@launch
            pref.summary = when {
                bytes != null -> getString(R.string.st_s9_model_loaded, formatBytes(bytes))
                partial -> getString(R.string.st_s9_model_partial)
                bundled -> getString(R.string.st_s9_model_bundled)
                else -> getString(R.string.st_s9_model_not_loaded)
            }
            findPreference<Preference>("s9_model_delete_preference")?.isEnabled = bytes != null || partial
        }
    }

    private fun importS9Model(uris: List<Uri>) {
        val context = requireContext().applicationContext
        val pref = findPreference<Preference>("s9_model_import_preference")
        s9Importing = true
        pref?.summary = getString(R.string.st_s9_model_importing)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    com.kazumaproject.markdownhelperkeyboard.s9.S9Engine.importFiles(
                        context,
                        uris.map { u -> { context.contentResolver.openInputStream(u) } },
                    )
                }
            }
            s9Importing = false
            if (!isAdded) return@launch
            result.onSuccess { toast(getString(R.string.st_s9_model_done)) }.onFailure { e ->
                Timber.w(e, "s9 model import failed")
                toast(
                    if (e is com.kazumaproject.markdownhelperkeyboard.s9.S9Engine.InvalidModelException) getString(R.string.st_s9_model_invalid)
                    else getString(R.string.st_s9_model_failed, e.message ?: e.javaClass.simpleName)
                )
            }
            refreshS9ModelSummary()
        }
    }

    // ---- 変換の表（リランカー） ----

    private var sumireLmImporting = false

    private fun bindSumireLmTableSection() {
        findPreference<Preference>("sumire_lm_table_import_preference")?.setOnPreferenceClickListener {
            if (!sumireLmImporting) sumireLmTableLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
            true
        }
        findPreference<Preference>("sumire_lm_table_delete_preference")?.setOnPreferenceClickListener {
            AlertDialog.Builder(requireContext())
                .setMessage(R.string.st_sumire_lm_table_delete_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val filesDir = requireContext().filesDir
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) { SumireLmTableStore.delete(filesDir) }
                        if (isAdded) {
                            toast(getString(R.string.st_sumire_lm_table_deleted))
                            refreshSumireLmTableSummary()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
        refreshSumireLmTableSummary()
    }

    private fun formatBytes(b: Long): String = String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)

    private fun refreshSumireLmTableSummary() {
        val pref = findPreference<Preference>("sumire_lm_table_import_preference") ?: return
        if (view == null || sumireLmImporting) return
        val filesDir = requireContext().filesDir
        viewLifecycleOwner.lifecycleScope.launch {
            val assets = requireContext().assets
            val (bytes, status) = withContext(Dispatchers.IO) {
                val b = runCatching { SumireLmTableStore.installedBytes(filesDir) }.getOrNull()
                val assetNames = runCatching { assets.list(SumireLmTableStore.DIR_NAME)?.toList().orEmpty() }.getOrDefault(emptyList())
                b to SumireLmTableStore.status(b, assetNames)
            }
            if (!isAdded) return@launch
            pref.summary = when (status) {
                SumireLmTableStore.Status.INSTALLED -> getString(R.string.st_sumire_lm_table_loaded, formatBytes(bytes ?: 0L))
                SumireLmTableStore.Status.BUNDLED -> getString(R.string.st_sumire_lm_table_bundled)
                SumireLmTableStore.Status.NONE -> getString(R.string.st_sumire_lm_table_not_loaded)
            }
            findPreference<Preference>("sumire_lm_table_delete_preference")?.isEnabled = bytes != null
        }
    }

    private fun importSumireLmTable(uri: Uri) {
        val context = requireContext().applicationContext
        val pref = findPreference<Preference>("sumire_lm_table_import_preference")
        sumireLmImporting = true
        pref?.summary = getString(R.string.st_sumire_lm_table_importing, 0)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val size = runCatching {
                        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                        } ?: -1L
                    }.getOrDefault(-1L)
                    val name = runCatching {
                        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                        }
                    }.getOrNull()
                    val input = context.contentResolver.openInputStream(uri) ?: error("cannot open")
                    input.use { ins ->
                        SumireLmTableStore.importZip(context.filesDir, ins.buffered(1 shl 16), size, name) { pct ->
                            main.post { if (isAdded) pref?.summary = getString(R.string.st_sumire_lm_table_importing, pct) }
                        }
                    }
                }
            }
            sumireLmImporting = false
            if (!isAdded) return@launch
            result.onSuccess { r ->
                toast(getString(R.string.st_sumire_lm_table_done, formatBytes(r.bytes)))
                if (!r.hashMatches) toast(getString(R.string.st_sumire_lm_table_hash_warning))
            }.onFailure { e ->
                Timber.w(e, "sumire-lm table import failed")
                toast(
                    if (e is SumireLmTableStore.InvalidTableException) getString(R.string.st_sumire_lm_table_invalid)
                    else getString(R.string.st_sumire_lm_table_failed, e.message ?: e.javaClass.simpleName)
                )
            }
            refreshSumireLmTableSummary()
        }
    }

    private fun refreshNextWordSummary() {
        if (view == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val count = nextWordRepository.count()
            findPreference<Preference>("next_word_learning_view_preference")?.summary =
                getString(R.string.st_next_word_count, count)
        }
    }

    private fun showNextWordEntries() {
        viewLifecycleOwner.lifecycleScope.launch {
            val entries = nextWordRepository.recent(NEXT_WORD_VIEW_LIMIT)
            if (!isAdded) return@launch
            if (entries.isEmpty()) {
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.next_word_learning_view_title)
                    .setMessage(R.string.next_word_learning_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.next_word_learning_view_title)
                .setItems(entries.map { it.label() }.toTypedArray()) { _, which ->
                    confirmDeleteNextWord(entries[which])
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun confirmDeleteNextWord(entry: NextWordEntity) {
        AlertDialog.Builder(requireContext())
            .setTitle(entry.label())
            .setMessage(R.string.next_word_learning_delete_entry_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    entry.id?.let { nextWordRepository.deleteById(it) }
                    refreshNextWordSummary()
                    showNextWordEntries()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun NextWordEntity.label(): String = "…$context → $output（$reading）×$usageCount"

    // ---- 記号・クリップボード ----

    private fun bindClipboardSection() {
        findPreference<Preference>("clipboard_history_preference_fragment")?.setOnPreferenceClickListener {
            navigateSafely(R.id.clipboardHistoryFragment)
            true
        }
    }

    // ---- バックアップ・アプリについて ----

    private fun bindBackupAndAboutSection() {
        findPreference<Preference>("pref_backup_export")?.setOnPreferenceClickListener {
            exportLauncher.launch("necookey_prefs_backup_${System.currentTimeMillis()}.json")
            true
        }
        findPreference<Preference>("pref_backup_import")?.setOnPreferenceClickListener {
            importLauncher.launch(arrayOf("application/json", "text/*"))
            true
        }
        findPreference<Preference>("preference_open_source")?.setOnPreferenceClickListener {
            navigateSafely(R.id.openSourceFragment)
            true
        }
        findPreference<Preference>("freeze_log_preference")?.setOnPreferenceClickListener {
            showFreezeLogDialog()
            true
        }
        findPreference<Preference>("app_version_preference")?.summary =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                "${packageInfo.versionName}（${packageInfo.longVersionCode}）"
            } else {
                @Suppress("DEPRECATION")
                "${packageInfo.versionName}（${packageInfo.versionCode}）"
            }
    }

    /** フリーズ記録（FreezeWatchdog）を表示する。ファイルの読み書きは IO で行う。 */
    private fun showFreezeLogDialog() {
        val context = requireContext()
        val file = FreezeWatchdog.logFile(context)
        viewLifecycleOwner.lifecycleScope.launch {
            val log = withContext(Dispatchers.IO) { runCatching { FreezeLogFile.read(file) }.getOrDefault("") }
            if (!isAdded) return@launch
            val padding = (16 * resources.displayMetrics.density).toInt()
            val textView = TextView(context).apply {
                text = log.ifEmpty { getString(R.string.freeze_log_empty) }
                setTextIsSelectable(true)
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(padding, padding, padding, padding)
            }
            val scroll = ScrollView(context).apply { addView(textView) }
            AlertDialog.Builder(context)
                .setTitle(R.string.freeze_log_title)
                .setView(scroll)
                .setPositiveButton(R.string.freeze_log_copy) { _, _ ->
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("necookey freeze log", log))
                    Toast.makeText(context, R.string.freeze_log_copied, Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton(R.string.freeze_log_clear) { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        runCatching { FreezeLogFile.clear(file) }
                    }
                    Toast.makeText(context, R.string.freeze_log_cleared, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.freeze_log_close, null)
                .show()
                .also { dialog ->
                    val empty = log.isEmpty()
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = !empty
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = !empty
                }
        }
    }

    private fun readTextFromUri(uri: Uri): String {
        val input = requireContext().contentResolver.openInputStream(uri)
            ?: error("Cannot open input stream")
        return BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readText() }
    }

    private fun writeTextToUri(uri: Uri, text: String) {
        val out = requireContext().contentResolver.openOutputStream(uri)
            ?: error("Cannot open output stream")
        OutputStreamWriter(out, Charsets.UTF_8).use { w ->
            w.write(text)
            w.flush()
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val NEXT_WORD_VIEW_LIMIT = 300
        /** 画面の文脈のユーザー補助の案内を出したか（1 回だけ）。 */
        private const val PREF_SCREEN_CONTEXT_PROMPT_SHOWN = "screen_context_accessibility_prompt_shown"

        /** ナビゲーション引数: ツールバーに出すカテゴリ名（mobile_navigation.xml の label="{title}"）。 */
        const val ARG_TITLE = "title"
    }
}
