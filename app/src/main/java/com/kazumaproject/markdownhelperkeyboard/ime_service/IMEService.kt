package com.kazumaproject.markdownhelperkeyboard.ime_service

import com.kazumaproject.markdownhelperkeyboard.converter.graph.SystemDictionaryErrata
import com.kazumaproject.markdownhelperkeyboard.converter.path_algorithm.LatticeLmCost
import android.annotation.SuppressLint
import android.Manifest
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.icu.text.BreakIterator as AndroidBreakIterator
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Spannable
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.ColorInt
import androidx.annotation.RequiresApi
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.view.ContextThemeWrapper
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.google.android.material.tabs.TabLayout
import com.kazumaproject.android.flexbox.FlexDirection
import com.kazumaproject.android.flexbox.FlexboxLayoutManager
import com.kazumaproject.android.flexbox.JustifyContent
import com.kazumaproject.core.domain.skin.KeyboardSkinId
import com.kazumaproject.core.ui.KeyboardColors
import com.kazumaproject.core.ui.KeyboardCornerRadius
import com.kazumaproject.core.ui.NormalKeyColors
import com.kazumaproject.core.ui.SpecialKeyColors
import com.kazumaproject.core.ui.createKeyBackgroundDrawable
import com.kazumaproject.core.ui.skin.KeyboardSkinRegistry
import com.kazumaproject.core.data.clicked_symbol.SymbolMode
import com.kazumaproject.core.data.clipboard.ClipboardItem
import com.kazumaproject.core.data.floating_candidate.CandidateItem
import com.kazumaproject.core.data.popup.FlickPopupViewStyleSet
import com.kazumaproject.core.data.popup.PopupViewStyle
import com.kazumaproject.core.data.popup.QwertyPopupViewStyleSet
import com.kazumaproject.core.data.popup.TfbiPopupPresentationMode
import com.kazumaproject.core.domain.extensions.dpToPx
import com.kazumaproject.core.domain.extensions.getThemeColorOrFallback
import com.kazumaproject.core.domain.extensions.hiraganaToKatakana
import com.kazumaproject.core.domain.extensions.isAsciiDigitForRomajiQwerty
import com.kazumaproject.core.domain.extensions.isAsciiSymbolForRomajiQwerty
import com.kazumaproject.core.domain.extensions.kanjiCount
import com.kazumaproject.core.domain.extensions.setDrawableAlpha
import com.kazumaproject.core.domain.extensions.setDrawableSolidColor
import com.kazumaproject.core.domain.extensions.setLayerTypeSolidColor
import com.kazumaproject.core.domain.extensions.toHankakuAlphabet
import com.kazumaproject.core.domain.extensions.toHankakuKatakana
import com.kazumaproject.core.domain.extensions.toHankakuKigou
import com.kazumaproject.core.domain.extensions.toHiragana
import com.kazumaproject.core.domain.extensions.toRomajiQwertyOutputChar
import com.kazumaproject.core.domain.extensions.toZenkaku
import com.kazumaproject.core.domain.extensions.toZenkakuAlphabet
import com.kazumaproject.core.domain.extensions.toZenkakuKatakana
import com.kazumaproject.core.domain.flick.FlickThresholdShape
import com.kazumaproject.core.domain.flick.FlickTextPreviewListener
import com.kazumaproject.core.domain.flick.MutableRuntimeGestureSettingsSource
import com.kazumaproject.core.domain.flick.RuntimeGestureSettings
import com.kazumaproject.core.domain.flick.TfbiDiagonalRecognitionMode
import com.kazumaproject.core.domain.key.Key
import com.kazumaproject.core.domain.listener.FlickListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelListener
import com.kazumaproject.core.domain.listener.KeyTouchCancelReason
import com.kazumaproject.core.domain.listener.LongPressListener
import com.kazumaproject.core.domain.listener.QWERTYKeyListener
import com.kazumaproject.core.domain.listener.QwertyKeyTouchCancelListener
import com.kazumaproject.core.domain.physical_keyboard.FloatingCandidateComposition
import com.kazumaproject.core.domain.physical_keyboard.PhysicalCandidateCompositionSession
import com.kazumaproject.core.domain.physical_keyboard.PhysicalCandidateCommit
import com.kazumaproject.core.domain.physical_keyboard.FloatingCandidateTailResolver
import com.kazumaproject.core.domain.physical_keyboard.KanaDakutenComposer
import com.kazumaproject.core.domain.physical_keyboard.PhysicalKanaMapper
import com.kazumaproject.core.domain.qwerty.QWERTYKey
import com.kazumaproject.core.domain.state.GestureType
import com.kazumaproject.core.domain.state.InputMode
import com.kazumaproject.core.domain.state.QWERTYMode
import com.kazumaproject.core.domain.state.TenKeyQWERTYMode
import com.kazumaproject.core.domain.state.TwoStateNumberReturnTarget
import com.kazumaproject.core.domain.state.toInputMode
import com.kazumaproject.core.domain.state.toTwoStateNumberReturnTargetOrNull
import com.kazumaproject.core.domain.window.getScreenHeight
import com.kazumaproject.custom_keyboard.data.FlickDirection
import com.kazumaproject.custom_keyboard.data.KeyAction
import com.kazumaproject.custom_keyboard.data.KeyActionMapper
import com.kazumaproject.custom_keyboard.data.KeyCharacterCase
import com.kazumaproject.custom_keyboard.data.KeyboardInputMode
import com.kazumaproject.custom_keyboard.data.KeyboardLayout
import com.kazumaproject.custom_keyboard.data.KeyboardLayoutUsageMode
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts.DeleteKeyFlickSettings
import com.kazumaproject.custom_keyboard.view.FlickKeyboardView
import com.kazumaproject.custom_keyboard.view.KeyHitTestMode
import com.kazumaproject.data.clicked_symbol.ClickedSymbol
import com.kazumaproject.data.emoji.Emoji
import com.kazumaproject.data.emoticon.Emoticon
import com.kazumaproject.data.symbol.Symbol
import com.kazumaproject.domain.EmojiSkinToneSupport
import com.kazumaproject.listeners.ClipboardHistoryToggleListener
import com.kazumaproject.listeners.ClipboardItemAction
import com.kazumaproject.listeners.DeleteButtonSymbolViewClickListener
import com.kazumaproject.listeners.DeleteButtonSymbolViewLongClickListener
import com.kazumaproject.listeners.ReturnToTenKeyButtonClickListener
import com.kazumaproject.listeners.SymbolRecyclerViewItemClickListener
import com.kazumaproject.listeners.SymbolRecyclerViewItemLongClickListener
import com.kazumaproject.markdownhelperkeyboard.BuildConfig
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem
import com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ItemType
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.BunsetsuCandidateResult
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SumireLmGate
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CorrectionLog
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CorrectionTypeStats
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ContextLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.graph.ScreenNames
import com.kazumaproject.markdownhelperkeyboard.converter.graph.S9DiffLexicon
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenContextStore
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateReranker
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.CandidateRerankers
import com.kazumaproject.markdownhelperkeyboard.converter.sumirelm.SumireLmTableStore
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.BunsetsuAnalysis
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.BunsetsuAnalyzer
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.BunsetsuRangeEditor
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CANDIDATE_TYPE_CHIP_CANDIDATE
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CANDIDATE_TYPE_CHIP_UNDO
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CANDIDATE_TYPE_CHIP_ADD_WORD
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CANDIDATE_TYPE_CHIP_FULL_ALTERNATIVE
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.Chip
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipBarModel
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipBarPresenter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipBarState
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.AiMarks
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.AiMark
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.S9ContextFeeding
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.S9Discriminator
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.NotationLayer
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.Phase1Diagnostics
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.FullTextCheck
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.CANDIDATE_TYPE_FULL_TEXT_CHECK
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.PredictionRanker
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TailPrediction
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ExpressionBank
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ZeroQuerySuccessorPolicy
import com.kazumaproject.markdownhelperkeyboard.zeroquery.PackedZeroQueryNgramDictionary
import com.kazumaproject.markdownhelperkeyboard.zeroquery.ZERO_QUERY_NGRAM_ASSET_PATH
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.StructuredScreenContext
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenRole
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ScreenSide
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipWord
import com.kazumaproject.markdownhelperkeyboard.s9.S9Engine
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipSegmentation
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.LearnedChipSplit
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.S9MarkController
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipContext
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipConverter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.ChipConversion
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.LowerRow
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.MemoChipConverter
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.SeededChipConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidatebar.ChipStripView
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidatebar.FloatingCandidateBand
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.NecookeyCandidateBarConfig
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TwoRowCandidateBar
import com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TwoRowCandidateBarPlanner
import com.kazumaproject.markdownhelperkeyboard.learning.session.BunsetsuLearningSplitter
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearnedBunsetsu
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningReadingGuard
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_LEARNED_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_TIME
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CANDIDATE_TYPE_USER_DICTIONARY
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.KanaCandidateOrder
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.Candidate
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.CandidateConversionSegment
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.ExactInputCandidatePromotionPolicy
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.QWERTY_GLIDE_CANDIDATE_TYPE
import com.kazumaproject.markdownhelperkeyboard.converter.candidate.buildRomajiCandidates
import com.kazumaproject.markdownhelperkeyboard.converter.engine.EnglishEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.KanaKanjiEngine
import com.kazumaproject.markdownhelperkeyboard.converter.engine.PredictionConfig
import com.kazumaproject.markdownhelperkeyboard.converter.ngram.SystemNgramRuntime
import com.kazumaproject.markdownhelperkeyboard.converter.session.CandidateQueryMode
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiConversionSession
import com.kazumaproject.markdownhelperkeyboard.diagnostics.FreezeWatchdog
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryRequest
import com.kazumaproject.markdownhelperkeyboard.converter.session.KanaKanjiQueryResult
import com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.CustomKeyboardLayout
import com.kazumaproject.markdownhelperkeyboard.databinding.MainLayoutBinding
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryBinaryReader
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategory
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryCategoryLoadState
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideStore
import com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionarySourceResolver
import com.kazumaproject.core.ui.font.KeyboardFontApplicator
import com.kazumaproject.core.ui.font.KeyboardFontGlyphDrawable
import com.kazumaproject.core.ui.font.KeyboardFontSnapshot
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.GridSpacingItemDecoration
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.ShortcutAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.SuggestionAdapter
import com.kazumaproject.markdownhelperkeyboard.ime_service.adapters.resolveCandidateEmptyPopupThemeColors
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContent
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripContentResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateStripInputState
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateQueryModeResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshRequest
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRefreshTransitionPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestToken
import com.kazumaproject.markdownhelperkeyboard.ime_service.candidate.CandidateRequestTracker
import com.kazumaproject.markdownhelperkeyboard.ime_service.clipboard.ClipboardUtil
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.containsHentaigana
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.correctReading
import com.kazumaproject.markdownhelperkeyboard.ime_service.editor.EditorEnterAction
import com.kazumaproject.markdownhelperkeyboard.ime_service.editor.EditorEnterPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.getCurrentInputTypeForIME2
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.getEnterKeyIndexSumire
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.getLastCharacterAsString
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.getQWERTYReturnTextInEn
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.getQWERTYReturnTextInJp
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllEnglishLetters
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isAllHiraganaWithSymbols
import com.kazumaproject.markdownhelperkeyboard.ime_service.extensions.isPassword
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.ComposingTextArbiter
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.FlickInputPreviewCoordinator
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.FlickPreviewContext
import com.kazumaproject.markdownhelperkeyboard.ime_service.flick_preview.FlickPreviewSource
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.DirectCommitHandler
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.DirectCommitTransition
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.InputBehaviorResolver
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.KeyInputBehaviorDispatcher
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.QwertyEnglishDirectInputPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.ResolvedInputBehavior
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.RuntimeInputBehaviorPolicy
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.RuntimeInputBehaviorSafetyState
import com.kazumaproject.markdownhelperkeyboard.ime_service.input_behavior.TypeNullInputBehaviorSetting
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditConstraints
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditController
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditOrientation
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditOverlayView
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditState
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditSurface
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditTarget
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.KeyboardLayoutEditValues
import com.kazumaproject.markdownhelperkeyboard.ime_service.keyboard_layout_edit.NormalKeyboardLayoutEditSurface
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.CandidateShowFlag
import com.kazumaproject.markdownhelperkeyboard.ime_service.models.SymbolKeyboardState
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.CustomRomajiScreenConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.romaji_kana.RomajiKanaConverter
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.CandidateTab
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.InputTypeForIME
import com.kazumaproject.markdownhelperkeyboard.ime_service.state.KeyboardType
import com.kazumaproject.markdownhelperkeyboard.learning.LearningFeedbackPlan
import com.kazumaproject.markdownhelperkeyboard.learning.RetypeCorrection
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity
import com.kazumaproject.markdownhelperkeyboard.learning.database.LearningScorePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordEntity
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordPolicy
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordHomophonePolicy
import com.kazumaproject.markdownhelperkeyboard.learning.nextword.NextWordRepository
import com.kazumaproject.markdownhelperkeyboard.learning.session.ConversionLearningSession
import com.kazumaproject.markdownhelperkeyboard.learning.session.LearningFragment
import com.kazumaproject.markdownhelperkeyboard.ng_word.NgWordMatcher
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord
import com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWordMatchMode
import com.kazumaproject.markdownhelperkeyboard.repository.ClickedSymbolRepository
import com.kazumaproject.markdownhelperkeyboard.repository.ClipboardHistoryRepository
import com.kazumaproject.markdownhelperkeyboard.repository.DeleteKeyFlickDeleteTargetRepository
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import com.kazumaproject.markdownhelperkeyboard.repository.LearnRepository
import com.kazumaproject.markdownhelperkeyboard.repository.NgWordRepository
import com.kazumaproject.markdownhelperkeyboard.repository.RomajiMapRepository
import com.kazumaproject.markdownhelperkeyboard.repository.ShortcutRepository
import com.kazumaproject.markdownhelperkeyboard.repository.UserDictionaryRepository
import com.kazumaproject.markdownhelperkeyboard.setting_activity.AppPreference
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.keyboard_selection.getKeyboardDisplayName
import com.kazumaproject.markdownhelperkeyboard.setting_activity.MainActivity
import com.kazumaproject.markdownhelperkeyboard.short_cut.ShortcutType
import com.kazumaproject.markdownhelperkeyboard.variant.AppVariantConfig
import com.kazumaproject.symbol_keyboard.CustomSymbolKeyboardView
import com.kazumaproject.core.domain.extensions.getDakutenFlickLeft
import com.kazumaproject.core.domain.extensions.getDakutenFlickRight
import com.kazumaproject.core.domain.extensions.getDakutenFlickTop
import com.kazumaproject.core.domain.extensions.getDakutenSmallChar
import com.kazumaproject.core.domain.extensions.getNextInputChar
import com.kazumaproject.core.domain.extensions.getNextReturnInputChar
import com.kazumaproject.core.domain.extensions.isHiragana
import com.kazumaproject.core.domain.extensions.isLatinAlphabet
import com.kazumaproject.core.domain.extensions.toggleDakutenWithSeion
import com.kazumaproject.core.domain.extensions.toggleHandakutenWithSeion
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.LearnedSpanMatcher
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistory
import com.kazumaproject.markdownhelperkeyboard.learning.history.UserHistoryStage
import com.kazumaproject.markdownhelperkeyboard.converter.hybrid.ScreenPairSelector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import com.kazumaproject.markdownhelperkeyboard.converter.graph.LearnedBoundaries
import java.io.FileOutputStream
import java.io.IOException
import java.text.BreakIterator
import java.util.ArrayDeque
import kotlin.math.roundToInt
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.Executors
import java.util.function.Consumer
import javax.inject.Inject
import androidx.appcompat.R as AppCompatR
import com.google.android.material.R as MaterialR

@AndroidEntryPoint
class IMEService : InputMethodService(), LifecycleOwner, InputConnection,
    ClipboardHistoryToggleListener {

    private sealed class CandidateLongPressAction {
        object ForgetLearnedEntry : CandidateLongPressAction()
        object HideWord : CandidateLongPressAction()

        object Close : CandidateLongPressAction()
    }

    private enum class SuggestionProgressReason {
        VoiceInput,
        QwertyGlideDecode
    }

    private data class BunsetsuConversionSession(
        val rawInput: String,
        val conversionInput: String,
        val segments: List<BunsetsuSegmentState>,
        val generation: Long,
        val conversionSnapshot: BunsetsuConversionSnapshot?,
        val tailText: String = "",
        val focusedIndex: Int = 0,
        val splitPatterns: List<List<Int>> = emptyList(),
        val activeSplitPatternIndex: Int = 0
    )

    private sealed class BunsetsuDisplayedSelection {
        data class SegmentCandidate(
            val segmentIndex: Int,
            val candidate: Candidate
        ) : BunsetsuDisplayedSelection()
    }

    private data class ReconversionEntry(
        val committedText: String,
        val reading: String
    )

    private data class BunsetsuReconversionDraft(
        val originalReading: String,
        val committedText: String = ""
    )


    private data class ConversionContext(
        val leftContext: String,
        /** リランカー用の左文脈（同じ行の最大 maxLeftContextChars 字。従来の leftContext は最大 8 字前後で学習と同じまま）。 */
        val rerankLeftContext: String = leftContext,
    )

    private data class SuggestionLayoutKey(
        val isPortrait: Boolean,
        val columnNum: String,
        val layoutKind: SuggestionLayoutKind,
    )

    private enum class SuggestionLayoutKind {
        LinearHorizontal,
        GridHorizontal
    }

    @Inject
    lateinit var appPreference: AppPreference

    @Inject
    lateinit var inputMethodManager: InputMethodManager

    @Inject
    lateinit var kanaKanjiEngineProvider: Lazy<KanaKanjiEngine>

    private lateinit var kanaKanjiEngine: KanaKanjiEngine
    private val kanaKanjiEngineReady = CompletableDeferred<KanaKanjiEngine>()


    @Inject
    lateinit var dictionarySourceResolver: DictionarySourceResolver

    @Inject
    lateinit var dictionaryOverrideStore: DictionaryOverrideStore

    @Inject
    lateinit var dictionaryBinaryReader: DictionaryBinaryReader

    @Inject
    lateinit var englishEngine: EnglishEngine

    @Inject
    lateinit var learnRepository: LearnRepository

    @Inject
    lateinit var nextWordRepository: NextWordRepository

    @Inject
    lateinit var userDictionaryRepository: UserDictionaryRepository



    @Inject
    lateinit var clickedSymbolRepository: ClickedSymbolRepository

    @Inject
    lateinit var deleteKeyFlickDeleteTargetRepository: DeleteKeyFlickDeleteTargetRepository

    @Inject
    lateinit var clipboardHistoryRepository: ClipboardHistoryRepository

    @Inject
    lateinit var keyboardRepository: KeyboardRepository

    @Inject
    lateinit var romajiMapRepository: RomajiMapRepository

    @Inject
    lateinit var ngWordRepository: NgWordRepository

    @Inject
    lateinit var shortCurRepository: ShortcutRepository

    @Inject
    lateinit var clipboardUtil: ClipboardUtil

    private var shortcutAdapter: ShortcutAdapter? = null

    private var romajiConverter: RomajiKanaConverter? = null
    private var customRomajiScreenConverter: CustomRomajiScreenConverter? = null
    private val customScreenCandidateResult = MutableStateFlow<Pair<String, List<Candidate>>?>(null)

    private fun convertScreenQwerty(converter: RomajiKanaConverter, text: String): String =
        if (isDefaultRomajiHenkanMap) converter.convertQWERTYZenkaku(text)
        else customRomajiScreenConverter?.convert(text) ?: text

    private fun flushCustomScreenComposition() {
        if (isDefaultRomajiHenkanMap || isHenkan.get() ||
            currentInputModeForSession != InputMode.ModeJapanese) return
        val screenRomaji = false ||
            (qwertyMode.value == TenKeyQWERTYMode.Custom && isCustomLayoutRomajiMode)
        if (!screenRomaji) return
        val before = inputString.value
        val after = customRomajiScreenConverter?.flush(before) ?: before
        if (after != before) {
            _inputString.value = after
            setComposingText(after + stringInTail.get(), 1)
        }
    }

    private lateinit var clipboardManager: ClipboardManager

    private var isClipboardHistoryFeatureEnabled: Boolean = false
    private val clipboardMutex = Mutex()
    private val clipboardPreviewRequestId = AtomicLong(0L)
    private var clipboardPreviewLoadJob: Job? = null
    @Volatile
    private var cachedClipboardPreviewItem: ClipboardItem = ClipboardItem.Empty
    @Volatile
    private var cachedClipboardPreviewSensitive: Boolean = false
    private var tenkeyUseThreeStateKeyboard: Boolean = true
    private var tenkeyNumberSymbolKeyGapDp: Int = 4
    private var customKeymapGuidePreference: Boolean = false
    private var flickGuideTextSizeSpPreference: Int? = 9
    private var flickGuideMaxCharactersPreference: Int? = 1

    private val inkRootLocation = IntArray(2)
    private var isKeyboardRounded: Boolean? = true
    private var keyboardCornerRadiusDp: Int = KeyboardCornerRadius.OUTER_DP
    private var keyboardCornerTopLeft: Boolean = true
    private var keyboardCornerTopRight: Boolean = true
    private var keyboardCornerBottomLeft: Boolean = true
    private var keyboardCornerBottomRight: Boolean = true
    private var reconversionEnabledPreference: Boolean = false
    private var bunsetsuPositionList: List<Int>? = emptyList()
    private var bunsetsuSplitPatterns: List<List<Int>> = emptyList()
    private var bunsetsuConversionSession: BunsetsuConversionSession? = null
    private var latestBunsetsuConversionSnapshot: BunsetsuConversionSnapshot? = null
    private var bunsetsuSessionGeneration = 0L
    private val bunsetsuOperationMutex = Mutex()
    private var pendingReconversionEntry: ReconversionEntry? = null
    private var pendingReconversionValid: Boolean = false
    private val reconversionValidationRequestId = AtomicLong(0L)
    private var bunsetsuReconversionDraft: BunsetsuReconversionDraft? = null
    private var preserveBunsetsuReconversionDraftOnNextProcessInput = false
    private var isRestoringReconversionInput = false

    private var henkanPressedWithBunsetsuDetect: Boolean = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false


    /**
     * クリップボードの内容が変更されたときに呼び出されるリスナー。
     */
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        ioScope.launch {
            // 現在クリップボードにあるアイテムを取得 (ClipboardItem.Text or Image)
            val newItem = clipboardUtil.getPrimaryClipContent()
            val isSensitive = clipboardUtil.isPrimaryClipSensitive()
            clipboardMutex.withLock {
                if (newItem is ClipboardItem.Empty || isSensitive) return@withLock

                // 2. DBに保存されている最新のメタデータを取得
                val lastSavedItem = clipboardHistoryRepository.getLatestItem()

                // 3. 重複チェック
                // 最新の実データを取得して比較 (テキストのみ。画像はパス比較などで代用検討)
                val isDuplicate = if (lastSavedItem == null) {
                    false
                } else {
                    when {
                        newItem is ClipboardItem.Text && lastSavedItem.itemType == ItemType.TEXT -> {
                            // DBのpreviewではなくファイルの実体と、現在のクリップボードを比較
                            val lastFullText = clipboardHistoryRepository.getFullText(lastSavedItem)
                            newItem.text == lastFullText
                        }

                        else -> false // 画像の厳密な比較はコストが高いため、一旦 false
                    }
                }

                // 4. 重複していなければ保存
                if (!isDuplicate) {
                    if (isClipboardHistoryFeatureEnabled) {
                        Timber.d("Saving new clipboard item to file and DB.")
                        // ここで Repository の新メソッドを呼ぶ (ファイル保存 + DB挿入)
                        clipboardHistoryRepository.insertFromClipboard(newItem)
                        cleanupExpiredClipboardItemsIfNeededNow()
                    }
                }
            }
            withContext(Dispatchers.Main.immediate) {
                cachedClipboardPreviewItem = newItem
                cachedClipboardPreviewSensitive = isSensitive
                if (newItem is ClipboardItem.Empty) {
                    clearSelectedTextClipboardPreviewRefresh()
                } else {
                    markClipboardPreviewRefreshAfterPrimaryClipChanged()
                }
                updateClipboardPreview()
            }
            refreshClipboardPreviewSnapshot()
        }
    }

    private var suggestionAdapter: SuggestionAdapter? = null
    private var suggestionAdapterFull: SuggestionAdapter? = null
    private var currentCandidateStripCandidates: List<Candidate> = emptyList()
    private var currentCandidateStripFullCandidates: List<Candidate> = emptyList()
    private var currentCandidateStripContent: CandidateStripContent = CandidateStripContent.Empty

    private var configuredShortcutItems: List<ShortcutType> = emptyList()
    private var currentShortcutItems: List<ShortcutType> = emptyList()
    private var candidateStripIncognitoIconDrawable: Drawable? = null
    private var candidateStripIncognitoVisible: Boolean = false
    private var integratedShortcutEntryExpanded: Boolean = false
    private var lastSuggestionLayoutKey: SuggestionLayoutKey? = null
    private var mainSuggestionGridSpacingDecoration: RecyclerView.ItemDecoration? = null

    private data class ClipboardPreviewSnapshot(
        val text: String,
        val bitmap: Bitmap?,
        val textIsLastPasted: Boolean,
    )

    private var selectedTextClipboardPreviewRefreshText: String? = null
    /**
     * Selection state used by candidate-strip rendering.
     *
     * InputConnection is a remote Binder connection for most editors.  Reading selected text
     * synchronously from the main thread can therefore stall the whole IME while the editor
     * responds.  Keep the range state immediately and refresh the text snapshot off-main.
     */
    private var editorTextSelected: Boolean = false
    private var selectedEditorText: String = ""
    private val selectedEditorTextRequestId = AtomicLong(0L)
    private val editorConnectionReadMutex = Mutex()
    private val horizontalCursorSelectionRevision = AtomicLong(0L)
    private var systemUserDictionaryLoadJob: Job? = null
    private var kanaKanjiEngineLoadJob: Job? = null
    private var kanaKanjiEngineActivationJob: Job? = null

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val horizontalCursorMoveHandler by lazy {
        HorizontalCursorMoveHandler(
            scope = scope,
            currentConnection = { currentInputConnection },
            currentRevision = { editorMutationRevision.current() },
            currentSelectionRevision = { horizontalCursorSelectionRevision.get() },
            canCollapseSelection = { !selectMode.value },
            readMutex = editorConnectionReadMutex,
            setSelection = { connection, start, end ->
                if (currentInputConnection !== connection) false else setSelection(start, end)
            },
            sendDpad = { direction ->
                sendDownUpKeyEvents(
                    if (direction == HorizontalCursorMoveHandler.Direction.Left) {
                        KeyEvent.KEYCODE_DPAD_LEFT
                    } else {
                        KeyEvent.KEYCODE_DPAD_RIGHT
                    }
                )
            },
        )
    }
    private val forwardDeleteCoordinator by lazy {
        ForwardDeleteCoordinator(
            scope = scope,
            currentConnection = { currentInputConnection },
            currentRevision = { editorMutationRevision.current() },
            canDelete = { inputString.value.isEmpty() && stringInTail.get().isEmpty() },
            delete = { selectionWasActive -> performForwardDelete(selectionWasActive) },
            recordDeletion = { deletedText ->
                pushEditHistoryEntry(
                    EditHistoryEntry.DeleteCommittedText(deletedText, DeleteDirection.AfterCursor)
                )
            },
        )
    }
    private val kanaKanjiConversionDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
                runnable.run()
            },
            "KanaKanjiConversion",
        ).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var imeWindowManager: WindowManager? = null
    private var crossWindowBlurEnabled: Boolean = false
    private var crossWindowBlurListenerRegistered: Boolean = false
    private val crossWindowBlurEnabledListener = Consumer<Boolean> { enabled ->
        if (Looper.myLooper() == Looper.getMainLooper()) {
            crossWindowBlurEnabled = enabled
            updateImeWindowBlurForCurrentMode()
        } else {
            mainHandler.post {
                crossWindowBlurEnabled = enabled
                updateImeWindowBlurForCurrentMode()
            }
        }
    }
    private val runtimeGestureSettingsSource = MutableRuntimeGestureSettingsSource(
        RuntimeGestureSettings()
    )
    private lateinit var runtimeInputSharedPreferences: SharedPreferences
    private var runtimeInputPreferenceListenerRegistered = false
    private val runtimeInputPreferenceKeys = setOf(
        AppPreference.TFBI_DIAGONAL_RECOGNITION_MODE_KEY,
        AppPreference.TENKEY_USE_THREE_STATE_KEY,
        AppPreference.TENKEY_NUMBER_SYMBOL_KEY_GAP_KEY,
        AppPreference.CUSTOM_KEYMAP_GUIDE_KEY,
        AppPreference.CUSTOM_KEYBOARD_INPUT_IN_EMPTY_AREAS_KEY,
        AppPreference.FLICK_TFBI_POPUP_PRESENTATION_KEY,
        AppPreference.FLICK_TFBI_FLICK_START_POSITION_KEY,
    )
    private val runtimeInputPreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key in runtimeInputPreferenceKeys) {
                runOnMainThread {
                    syncRuntimeInputPreferences()
                }
            }
        }

    private fun assertMainThread(functionName: String) {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "$functionName must be called on the main thread."
        }
    }

    private fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post {
                action()
            }
        }
    }

    private fun resetEditorSelectionSnapshot() {
        selectedEditorTextRequestId.incrementAndGet()
        editorTextSelected = false
        selectedEditorText = ""
    }

    private fun refreshClipboardPreviewSnapshot() {
        val requestId = clipboardPreviewRequestId.incrementAndGet()
        clipboardPreviewLoadJob?.cancel()
        clipboardPreviewLoadJob = ioScope.launch {
            val item = runCatching {
                clipboardUtil.getPrimaryClipPreviewContent()
            }.getOrDefault(ClipboardItem.Empty)
            val isSensitive = runCatching {
                clipboardUtil.isPrimaryClipSensitive()
            }.getOrDefault(false)
            withContext(Dispatchers.Main.immediate) {
                if (clipboardPreviewRequestId.get() != requestId) return@withContext
                cachedClipboardPreviewItem = item
                cachedClipboardPreviewSensitive = isSensitive
                updateClipboardPreview()
            }
        }
    }

    private fun updateEditorSelectionSnapshot(newSelStart: Int, newSelEnd: Int) {
        val hasSelection =
            newSelStart >= 0 && newSelEnd >= 0 && newSelStart != newSelEnd
        editorTextSelected = hasSelection
        selectedEditorText = ""
        val requestId = selectedEditorTextRequestId.incrementAndGet()
        if (!hasSelection) return

        val connection = currentInputConnection ?: return
        ioScope.launch {
            val text = runCatching {
                connection.getSelectedText(0)?.toString().orEmpty()
            }.getOrDefault("")
            runOnMainThread {
                if (selectedEditorTextRequestId.get() != requestId || !editorTextSelected) {
                    return@runOnMainThread
                }
                selectedEditorText = text
                if (text.isNotEmpty()) {
                    handleSelectedTextSelection(text)
                } else {
                    clearSelectedTextClipboardPreviewRefresh()
                }
                refreshCandidateStripContent()
            }
        }
    }

    private fun setSuggestionAdapterSuggestionsOnMain(candidates: List<Candidate>) {
        runOnMainThread {
            measureDebugSection("IMEService.setSuggestionAdapterSuggestionsOnMain") {
                collapseShortcutEntryExpansion(refreshContent = false)
                currentCandidateStripCandidates = candidates
                refreshCandidateStripContent()
            }
        }
    }

    private fun setSuggestionAdaptersOnMain(
        candidates: List<Candidate>,
        fullCandidates: List<Candidate> = candidates
    ) {
        runOnMainThread {
            measureDebugSection("IMEService.setSuggestionAdaptersOnMain") {
                collapseShortcutEntryExpansion(refreshContent = false)
                currentCandidateStripCandidates = candidates
                currentCandidateStripFullCandidates = fullCandidates
                refreshCandidateStripContent()
            }
        }
    }

    /**
     * 本家 #1656: 確定・文節確定の途中で、残りの読みの結果がすぐ来るときは候補欄を空にせず表示中の行を残す
     * （押せないようにして、次の結果で差し替える）。内部の候補一覧は従来どおり空にする。
     */
    private fun retainSuggestionRowsUntilNextResult() {
        runOnMainThread {
            collapseShortcutEntryExpansion(refreshContent = false)
            currentCandidateStripCandidates = emptyList()
            currentCandidateStripFullCandidates = emptyList()
            val main = suggestionAdapter
            if (main == null) {
                refreshCandidateStripContent()
            } else {
                main.retainRowsUntilNextResult()
                suggestionAdapterFull?.retainRowsUntilNextResult()
            }
        }
    }

    private suspend fun updateSuggestionAdaptersOnMain(
        candidates: List<Candidate>,
        insertString: String,
        fullCandidates: List<Candidate> = candidates,
        token: CandidateRequestToken? = null,
    ) = measureDebugStage("IMEService.updateSuggestionAdaptersOnMain") {
        withContext(Dispatchers.Main.immediate) {
            if (!shouldApplyCandidateResult(insertString, token)) return@withContext
            collapseShortcutEntryExpansion(refreshContent = false)
            currentCandidateStripCandidates = candidates
            currentCandidateStripFullCandidates = fullCandidates
            refreshCandidateStripContent()
            customScreenCandidateResult.value = insertString to candidates
        }
    }

    private fun refreshCandidateStripContent(
        candidatesShown: Boolean = shortcutToolbarHiddenForCandidates,
        resetCandidateTabSelection: Boolean = false
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnMainThread {
                refreshCandidateStripContent(
                    candidatesShown = candidatesShown,
                    resetCandidateTabSelection = resetCandidateTabSelection
                )
            }
            return
        }

        // CandidateShowFlag.Updating can be emitted once with an empty input while the
        // editor/IME is being recreated (for example, after hiding and showing the keyboard).
        // That event must not make the empty strip behave like an active conversion strip.
        val effectiveCandidatesShown = isCandidateStripActive(
            candidatesShown = candidatesShown,
            inputStringEmpty = inputString.value.isEmpty(),
            suggestionsSuppressed = suppressSuggestions
        )

        val content = resolveCandidateStripContent(
            candidates = currentCandidateStripCandidates,
            candidatesShown = effectiveCandidatesShown
        )
        val fullContent = resolveCandidateStripContent(
            candidates = currentCandidateStripFullCandidates,
            candidatesShown = effectiveCandidatesShown
        )
        currentCandidateStripContent = content
        suggestionAdapter?.submitContent(content)
        syncNecookeyPredictionRow(effectiveCandidatesShown)
        mainLayoutBinding?.let { binding ->
            setMainSuggestionColumn(binding)
        }
        // The full candidate view is hidden during normal composing. Submitting to its
        // AsyncListDiffer on every keystroke still calculates a complete DiffUtil diff even
        // though the user cannot see it. Keep the state current, but submit only when that
        // view is actually visible; the visibility transition below refreshes it once.
        if (isFullCandidateViewVisible()) {
            suggestionAdapterFull?.submitContent(fullContent)
        }
        val presentation = resolveCandidateStripPresentation(
            candidatesShown = effectiveCandidatesShown,
            resetCandidateTabSelection = resetCandidateTabSelection,
            content = content
        )
        applyCandidateStripPresentation(presentation)
    }

    private fun isFullCandidateViewVisible(): Boolean {
        return mainLayoutBinding?.candidatesRowView?.isVisible == true
    }

    private fun resolveCandidateStripContent(
        candidates: List<Candidate>,
        candidatesShown: Boolean,
    ): CandidateStripContent {
        val state = buildCandidateStripInputState(
            candidates = candidates,
            candidatesShown = candidatesShown,
        )
        return CandidateStripContentResolver.resolve(state)
    }

    private fun buildCandidateStripInputState(
        candidates: List<Candidate>,
        candidatesShown: Boolean,
    ): CandidateStripInputState {
        val clipboardPreview = resolveClipboardPreviewSnapshot()
        val shouldSuppressClipboardPreviewForSelectedText =
            editorTextSelected &&
                (selectedEditorText.isEmpty() ||
                    selectedTextClipboardPreviewRefreshText != selectedEditorText)
        val hasUndoHistory = isEditHistoryEnabled() && deletedBuffer.hasUndoHistory()
        val hasRedoHistory = isEditHistoryEnabled() && deletedBuffer.hasRedoHistory()
        return CandidateStripInputState(
            candidates = candidates,
            inputStringEmpty = inputString.value.isEmpty(),
            tailEmpty = stringInTail.get().isEmpty(),
            candidatesShown = candidatesShown,
            symbolKeyboardShown = keyboardSymbolViewState.value.isShown,
            customLayoutPickerShown = isCustomLayoutPickerShownForCandidateStrip(),
            customLayouts = customLayouts,
            editorTextSelected = shouldSuppressClipboardPreviewForSelectedText,
            clipboardPreviewEnabled = clipboardPreviewVisibility == true,
            clipboardPreviewDescriptionShown = clipboardPreviewTapToDelete != true,
            clipboardPreviewTapToDelete = clipboardPreviewTapToDelete == true,
            clipboardText = clipboardPreview.text,
            clipboardBitmap = clipboardPreview.bitmap,
            clipboardTextIsLastPasted = clipboardPreview.textIsLastPasted,
            incognitoVisible = candidateStripIncognitoVisible,
            undoEnabled = hasUndoHistory,
            redoEnabled = hasRedoHistory,
            reconvertEnabled = shouldShowReconversionButton(),
            undoText = if (hasUndoHistory) {
                getString(com.kazumaproject.core.R.string.undo_action_label)
            } else {
                ""
            },
            redoText = if (hasRedoHistory) {
                getString(com.kazumaproject.core.R.string.redo_action_label)
            } else {
                ""
            },
            shortcutToolbarVisible = shortcutTollbarVisibility == true,
            shortcutToolbarIntegratedInSuggestion = shortcutToolbarIntegratedInSuggestion == true,
            integratedShortcutEntryExpanded = integratedShortcutEntryExpanded,
            shortcutItems = currentShortcutItems,
        )
    }

    private fun resolveClipboardPreviewSnapshot(): ClipboardPreviewSnapshot {
        return when (val item = cachedClipboardPreviewItem) {
            is ClipboardItem.Image -> {
                if (cachedClipboardPreviewSensitive) {
                    ClipboardPreviewSnapshot(
                        text = getSensitiveClipboardPreviewText(),
                        bitmap = null,
                        textIsLastPasted = false
                    )
                } else {
                    ClipboardPreviewSnapshot(
                        text = "",
                        bitmap = item.bitmap,
                        textIsLastPasted = false
                    )
                }
            }

            is ClipboardItem.Text -> {
                ClipboardPreviewSnapshot(
                    text = getClipboardPreviewText(item.text),
                    bitmap = null,
                    textIsLastPasted =
                        appPreference.last_pasted_clipboard_text_preference == item.text
                )
            }

            is ClipboardItem.Empty -> {
                ClipboardPreviewSnapshot(
                    text = "",
                    bitmap = null,
                    textIsLastPasted = false
                )
            }
        }
    }

    // 候補欄のキーボード一覧表示は廃止（後続語・ゼロクエリ候補を常に優先）
    private fun isCustomLayoutPickerShownForCandidateStrip(): Boolean = false

    private suspend fun applyFirstSuggestionOnMainIfCurrent(
        insertString: String,
        candidate: Candidate?
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!shouldApplyCandidateResult(insertString)) return@withContext false
        isContinuousTapInputEnabled.set(true)
        lastFlickConvertedNextHiragana.set(true)
        if (!hasConvertedKatakana) {
            if (
                candidate != null
            ) {
                applyFirstSuggestion(candidate)
            } else {
                applyRawComposingFallback(insertString)
            }
        }
        if (BuildConfig.DEBUG && shouldStartLiveConversion(insertString)) {
            val request = candidateRefreshCoordinator.requests.value
            if (request.input == insertString) {
                Timber.d(
                    "liveConversionLatency inputLength=%d revision=%d requestToApplied=%.2fms",
                    insertString.length,
                    request.revision,
                    (System.nanoTime() -
                        request.publishedAtNanos) / 1_000_000.0,
                )
            }
        }
        true
    }

    private suspend fun updateBunsetsuSpaceKeyIfNeededOnMain(
        mainView: MainLayoutBinding,
        candidates: List<Candidate>,
        insertString: String
    ) {
        withContext(Dispatchers.Main.immediate) {
            if (!shouldApplyCandidateResult(insertString)) return@withContext
            updateBunsetsuSpaceKeyIfNeeded(mainView, candidates, insertString)
        }
    }

    @Volatile
    private var lastAppliedDictionaryOverrideRevision: Long = Long.MIN_VALUE

    @Volatile
    private var lastAppliedEnglishReadingEnabled: Boolean? = null

    @Volatile
    private var dictionaryOverrideApplyJob: Job? = null

    private var cachedEmoji: List<Emoji>? = null
    private var cachedEmoticons: List<Emoticon>? = null
    private var cachedSymbols: List<Symbol>? = null
    private var cachedClickedSymbolHistory: List<ClickedSymbol>? = null
    private var currentClipboardItems: List<ClipboardItem> = emptyList()

    private var deleteLongPressJob: Job? = null
    private val deleteLongPressConversionGate = DeleteLongPressConversionGate()
    private var rightLongPressJob: Job? = null
    private var leftLongPressJob: Job? = null

    private var mainLayoutBinding: MainLayoutBinding? = null
    private var lastKeyboardLayoutRootView: View? = null
    private var lastKeyboardLayoutOrientation: Int? = null
    private var consumeKeyboardSelectionPopupBackKeyUp: Boolean = false
    private var keyboardSelectionPopupBackKeyTarget: PopupWindow? = null
    private var keyboardSelectionPopupBackInvokedCallback: OnBackInvokedCallback? = null
    private var isKeyboardSelectionPopupBackInvokedCallbackRegistered: Boolean = false
    private val suggestionProgressReasons = mutableSetOf<SuggestionProgressReason>()
    private var isInputViewActive: Boolean = false
    private val _inputString = MutableStateFlow("")
    private val inputString = _inputString.asStateFlow()
    private var stringInTail = AtomicReference("")
    private var functionKeyConversionSource: String? = null
    private var suppressedSelectionCleanupCount = 0
    private var preservePreEditOnNextSelectionUpdate: String? = null
    private val _dakutenPressed = MutableStateFlow(false)
    private val candidateRefreshCoordinator = CandidateRefreshCoordinator()
    private val candidateRefreshRequests = candidateRefreshCoordinator.requests
    private var defaultInputFinalizeJob: Job? = null
    private val _suggestionViewStatus = MutableStateFlow(true)
    private val suggestionViewStatus = _suggestionViewStatus.asStateFlow()
    private val _keyboardSymbolViewState = MutableStateFlow(SymbolKeyboardState())
    private val keyboardSymbolViewState: StateFlow<SymbolKeyboardState> =
        _keyboardSymbolViewState.asStateFlow()
    private val _keyboardLayoutEditState =
        MutableStateFlow<KeyboardLayoutEditState>(KeyboardLayoutEditState.Disabled)
    private val keyboardLayoutEditState: StateFlow<KeyboardLayoutEditState> =
        _keyboardLayoutEditState.asStateFlow()
    private var keyboardLayoutEditController: KeyboardLayoutEditController? = null
    private val _tenKeyQWERTYMode = MutableStateFlow<TenKeyQWERTYMode>(TenKeyQWERTYMode.Custom)
    private val qwertyMode = _tenKeyQWERTYMode.asStateFlow()

    private var currentInputType: InputTypeForIME = InputTypeForIME.Text
    private var baselineInputBehavior: ResolvedInputBehavior = ResolvedInputBehavior.COMPOSING_TEXT
    private var shortcutInputBehaviorOverride: ResolvedInputBehavior? = null
    private var currentInputBehavior: ResolvedInputBehavior = ResolvedInputBehavior.COMPOSING_TEXT
    private val inputBehaviorResolver by lazy {
        InputBehaviorResolver {
            TypeNullInputBehaviorSetting.fromPreferenceValue(
                appPreference.type_null_input_behavior_preference
            )
        }
    }
    private val directCommitHandler = DirectCommitHandler()
    private val keyInputBehaviorDispatcher = KeyInputBehaviorDispatcher(directCommitHandler)
    private val lastFlickConvertedNextHiragana = AtomicBoolean(false)
    private val isContinuousTapInputEnabled = AtomicBoolean(false)
    private val englishSpaceKeyPressed = AtomicBoolean(false)
    private var suggestionClickNum = 0
    private val isHenkan = AtomicBoolean(false)
    private val onLeftKeyLongPressUp = AtomicBoolean(false)
    private val onRightKeyLongPressUp = AtomicBoolean(false)
    private val onDeleteLongPressUp = AtomicBoolean(false)
    private var onKeyboardSwitchLongPressUp = false
    private val deleteKeyLongKeyPressed = AtomicBoolean(false)
    private val rightCursorKeyLongKeyPressed = AtomicBoolean(false)
    private val leftCursorKeyLongKeyPressed = AtomicBoolean(false)
    private var isFlickOnlyMode: Boolean? = false
    private var flickEditorPreviewPreference: Boolean = false
    private var flickEditorPreviewDelayMillis: Int = 0
    private var flickPreviewEditorSessionId: Long = 0L
    private val composingTextArbiter = ComposingTextArbiter(
        writeComposingText = { text, cursorPosition ->
            currentInputConnection?.setComposingText(text, cursorPosition) ?: false
        },
        finishComposingText = {
            currentInputConnection?.finishComposingText() ?: false
        },
        copyText = { text -> SpannableString(text) },
    )
    private val flickInputPreviewCoordinator = FlickInputPreviewCoordinator(
        composingTextArbiter = composingTextArbiter,
        createPreviewText = ::createFlickPreviewComposingText,
        schedulePreviewRender = { delayMillis, render ->
            val handler = Handler(Looper.getMainLooper())
            val callback = Runnable { render() }
            handler.postDelayed(callback, delayMillis)
            val cancel: () -> Unit = { handler.removeCallbacks(callback) }
            cancel
        },
        isContextCurrent = { context ->
            context.editorSessionId == flickPreviewEditorSessionId &&
                    context.inputConnectionToken === currentInputConnection
        },
    )
    private val tenKeyFlickTextPreviewListener = FlickTextPreviewListener { event ->
        flickInputPreviewCoordinator.onEvent(
            event = event,
            context = currentFlickPreviewContext(FlickPreviewSource.TENKEY),
        )
    }
    private val sumireFlickTextPreviewListener = FlickTextPreviewListener { event ->
        flickInputPreviewCoordinator.onEvent(
            event = event,
            context = currentFlickPreviewContext(FlickPreviewSource.SUMIRE),
        )
    }
    private var delayTime: Int? = 1000
    private var isLearnDictionaryMode: Boolean? = false
    private var isUserDictionaryEnable: Boolean? = false
    private var suppressHentaiganaCandidates: Boolean = false
    private var hankakuPreference: Boolean? = false
    private var isLiveConversionEnable: Boolean? = false
    private var liveConversionStartLength: Int = 1
    private var showLiveConversionCandidateYomi: Boolean = false
    private var nBest: Int? = 4
    private var conversionBeamWidth: Int = 20
    private var flickSensitivityPreferenceValue: Int? = 100
    private var flickThresholdShapePreferenceValue: FlickThresholdShape =
        FlickThresholdShape.Radial
    private var tfbiDiagonalRecognitionMode = TfbiDiagonalRecognitionMode.LEGACY
    private var longPressTimeoutPreferenceValue: Int? = 300
    private var deleteLongPressConversionBehavior =
        DeleteLongPressConversionBehavior.Default
    private var activeDeleteLongPressConversionBehavior:
        DeleteLongPressConversionBehavior? = null
    private var deleteLongPressFinalRefreshRequested = false
    private var tenkeyShowIMEButtonPreference: Boolean? = true
    private var defaultEmojiSkinTonePreference: String = EmojiSkinToneSupport.DEFAULT_SKIN_TONE
    private var tenkeySpaceFlickPreference = true
    private var qwertyEnableZenkakuSpacePreference: Boolean? = false
    private var qwertyRomajiHankakuNumberPreference: Boolean? = false
    private var qwertyRomajiHankakuSymbolPreference: Boolean? = false
    private var showCandidateInPasswordPreference: Boolean? = true
    private var mozcUTPersonName: Boolean? = false
    private var mozcUTPlaces: Boolean? = false
    private var mozcUTWiki: Boolean? = false
    private var mozcUTNeologd: Boolean? = false
    private var mozcUTWeb: Boolean? = false
    private var shortcutTollbarVisibility: Boolean? = false
    private var shortcutToolbarIntegratedInSuggestion: Boolean? = false
    private var shortcutToolbarHeightDp: Int = AppPreference.SHORTCUT_TOOLBAR_HEIGHT_DEFAULT_DP
    private var shortcutToolbarIconSizeDp: Int =
        AppPreference.SHORTCUT_TOOLBAR_ICON_SIZE_DEFAULT_DP
    private var shortcutToolbarHiddenForCandidates: Boolean = false
    private var clipboardPreviewVisibility: Boolean? = true
    private var clipboardPreviewTapToDelete: Boolean? = false
    private var isDeleteLeftFlickPreference: Boolean? = true
    private var isDeleteUpFlickPreference: Boolean? = false
    private var isDeleteDownFlickPreference: Boolean? = false

    @Volatile
    private var deleteKeyFlickTargetChars: Set<Char> = DEFAULT_DELETE_KEY_FLICK_TARGETS
    private var tenkeyHeightPreferenceValue: Int? = 280
    private var tenkeyWidthPreferenceValue: Int? = 100
    private var candidateViewHeightPreferenceValue: Int? = 60
    private var candidateViewHeightEmptyPreferenceValue: Int? = 60
    private var tenkeyPositionPreferenceValue: Boolean? = true
    private var tenkeyBottomMarginPreferenceValue: Int? = 0

    private var tenkeyHeightLandScapePreferenceValue: Int? = 280
    private var tenkeyWidthLandScapePreferenceValue: Int? = 100
    private var candidateViewLandScapeHeightPreferenceValue: Int? = 60
    private var candidateViewLandScapeHeightEmptyPreferenceValue: Int? = 60
    private var tenkeyLandScapePositionPreferenceValue: Boolean? = true
    private var tenkeyLandScapeBottomMarginPreferenceValue: Int? = 0

    private var tenkeyStartMarginPreferenceValue: Int? = 0
    private var tenkeyEndMarginPreferenceValue: Int? = 0

    private var tenkeyLandScapeStartMarginPreferenceValue: Int? = 0
    private var tenkeyLandScapeEndMarginPreferenceValue: Int? = 0

    private var enableShowLastShownKeyboardInRestart: Boolean? = false
    private var lastSavedKeyboardPosition: Int? = 0



    private var keyboardSkinId = KeyboardSkinId.DEFAULT
    private var keyboardThemeMode: String? = "dark"
    private var customThemeBgColor: Int? = KeyboardColors.BACKGROUND
    private var customThemeKeyColor: Int? = NormalKeyColors.BACKGROUND
    private var customThemeSpecialKeyColor: Int? = SpecialKeyColors.BACKGROUND
    private var customThemeKeyTextColor: Int? = NormalKeyColors.TEXT
    private var customThemeSpecialKeyTextColor: Int? = SpecialKeyColors.TEXT
    private var customThemeCandidateTextColor: Int? = NormalKeyColors.TEXT
    private var customThemeCandidateItemBgColor: Int? = Color.TRANSPARENT
    private var customThemeCandidateItemPressedBgColor: Int? = NormalKeyColors.PRESSED
    private var customThemeCandidateEmptyPopupBgColor: Int? = SpecialKeyColors.BACKGROUND
    private var customThemeCandidateEmptyPopupTextColor: Int? = SpecialKeyColors.TEXT
    private var customThemeShortcutIconColor: Int? = NormalKeyColors.TEXT

    private var liquidGlassThemePreference: Boolean? = false
    private var liquidGlassBlurRadiousPreference: Int? = 220
    private var liquidGlassKeyBlurRadiousPreference: Int? = 255

    private var customKeyBorderEnablePreference: Boolean? = false
    private var customKeyBorderEnableColor: Int? = Color.BLACK

    private var customComposingTextPreference: Boolean? = false

    private var inputCompositionBackgroundColor: Int? = "#440099CC".toColorInt()
    private var inputCompositionAfterBackgroundColor: Int? = "#770099CC".toColorInt()
    private var inputCompositionTextColor: Int? = Color.WHITE

    private var inputConversionBackgroundColor: Int? = "#55FF8800".toColorInt()
    private var inputConversionTextColor: Int? = Color.WHITE


    @Deprecated(
        message = "Use the new input key type management system instead. This field is kept only for backward compatibility."
    )
    private var candidateColumns: String? = "1"
    private var candidateColumnsLandscape: String? = "1"
    private var candidateViewHeight: String? = "2"
    private var candidateTabVisibility: Boolean? = false
    private var predictionConfig: PredictionConfig = PredictionConfig()
    @Volatile
    private var kanaKanjiConversionSession: KanaKanjiConversionSession? = null
    @Volatile
    private var lastKanaKanjiQueryRequest: KanaKanjiQueryRequest? = null
    private val candidateRequestTracker = CandidateRequestTracker()
    private val editorMutationRevision = EditorMutationRevision()
    private var symbolKeyboardFirstItem: SymbolMode? = SymbolMode.EMOJI
    private var userDictionaryPrefixMatchNumber: Int? = 2
    private var isTablet: Boolean? = false
    private var isNgWordEnable: Boolean? = false
    private var deleteKeyHighLight: Boolean? = true
    private var customKeyboardSuggestionPreference: Boolean? = true

    private var conversionCandidatesRomajiEnablePreference: Boolean? = false

    private var learnFirstCandidateDictionaryPreference: Boolean? = false
    private var learnDictionaryAllowMixedSymbolsNumbersPreference: Boolean = true
    private var enablePredictionSearchLearnDictionaryPreference: Boolean? = false
    private var learnPredictionPreference: Int? = 2
    private var userDictionaryPredictionCandidateLimit: Int = 4
    private var learnDictionaryPredictionCandidateLimit: Int = 4
    private val conversionLearningSession = ConversionLearningSession()
    private var learningPausedForSession: Boolean = false

    private var customKeyBorderWidth: Int? = 1




    private val _ngWordsList = MutableStateFlow<List<NgWord>>(emptyList())
    private val ngWordsList: StateFlow<List<NgWord>> = _ngWordsList
    private var isPrivateMode = false
    private var incognitoModeDetectionPreference: Boolean = true
    private var showLearnedCandidatesInIncognitoPreference: Boolean = true

    private var keyboardContainer: FrameLayout? = null
    private var dockedCandidateContainerActive = false
    /** 浮いた候補帯としてコンテナに出している候補欄（null = 従来どおりキーボードのルートの中）。 */
    private var floatingBandView: View? = null
    private var floatingBandRootIndex = 1
    private var floatingBandSavedParams: FrameLayout.LayoutParams? = null
    /** 物理キーボード用の候補だけの表示（キーボードを隠している）。浮いた候補帯にしない。 */
    private var physicalKeyboardCandidateOnlyMode = false

    private var isSpaceKeyLongPressed = false
    private var suppressSpaceConvertTapUntilUptimeMillis = 0L
    private val _selectMode = MutableStateFlow(false)
    private val selectMode: StateFlow<Boolean> = _selectMode

    private val _cursorMoveMode = MutableStateFlow(false)
    private val cursorMoveMode: StateFlow<Boolean> = _cursorMoveMode
    private var hasConvertedKatakana = false

    private val deletedBuffer = EditHistoryBuffer()
    private var activeDeleteHistoryBatch: DeleteHistoryBatch? = null

    private var keyboardOrder: List<KeyboardType> = emptyList()
    private var candidateTabOrder: List<CandidateTab> = emptyList()

    private var customLayouts: List<CustomKeyboardLayout> = emptyList()
    private var currentCustomKeyboardStableId: String? = null
    private var customKeyboardRenderJob: Job? = null
    private var numberKeyboardRenderJob: Job? = null

    private var currentNightMode: Int = 0

    private lateinit var lifecycleRegistry: LifecycleRegistry


    private val cachedSpaceDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.baseline_space_bar_24
        )
    }
    private val cachedLogoDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.language_24dp
        )
    }
    private val cachedKanaDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            applicationContext,
            com.kazumaproject.core.R.drawable.kana_small,
            KeyboardFontApplicator.processSnapshot,
        )
    private val cachedHenkanDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            applicationContext,
            com.kazumaproject.core.R.drawable.henkan,
            KeyboardFontApplicator.processSnapshot,
        )

    private val cachedNumberDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            applicationContext,
            com.kazumaproject.core.R.drawable.number_small,
            KeyboardFontApplicator.processSnapshot,
        )

    private val cachedArrowDropDownDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.outline_arrow_drop_down_24
        )
    }

    private val cachedArrowDropUpDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.outline_arrow_drop_up_24
        )
    }

    private val cachedArrowRightDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.baseline_arrow_right_alt_24
        )
    }

    private val cachedReturnDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.baseline_keyboard_return_24
        )
    }

    private val cachedTabDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.keyboard_tab_24px
        )
    }

    private val cachedCheckDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.baseline_check_24
        )
    }

    private val cachedSearchDrawable: Drawable? by lazy {
        ContextCompat.getDrawable(
            applicationContext, com.kazumaproject.core.R.drawable.baseline_search_24
        )
    }

    private val cachedEnglishDrawable: Drawable?
        get() = KeyboardFontGlyphDrawable.create(
            applicationContext,
            com.kazumaproject.core.R.drawable.english_small,
            KeyboardFontApplicator.processSnapshot,
        )

    companion object {
        private const val LIVE_COMPOSING_WATCHDOG_MS = 600L
        /** 確定履歴の保存をまとめる（h1213 N2）。false で従来どおり確定ごとに書く。 */
        @JvmStatic
        @Volatile
        var USER_HISTORY_SAVE_DEBOUNCE_ENABLED: Boolean = true
        const val USER_HISTORY_SAVE_DEBOUNCE_MS = 3_000L
        /** 辞書の不良項目表を最初の変換の前に待ち、ラティス LM が読み終わったらバーを出し直す（h1213 N3）。false で従来どおり。 */
        @JvmStatic
        @Volatile
        var AWAIT_ERRATA_BEFORE_CONVERSION: Boolean = true
        /** 変換の文脈で、左文脈を画面文脈と同じ 1 回の読み取りから作る（h1213 S4）。false で従来どおり別に読む。 */
        @JvmStatic
        @Volatile
        var CONVERSION_CONTEXT_SINGLE_READ: Boolean = true
        /** true で従来どおり確定ごとに（メインで）学習削除の印を見る。既定は表示時と保存時だけ（h1213 N7）。 */
        @JvmStatic
        @Volatile
        var USER_HISTORY_CLEAR_CHECK_PER_COMMIT: Boolean = false
        /** Learned following word (後続語) from the next-word table. */
        const val CANDIDATE_TYPE_NEXT_WORD: Byte = 53
        /** 文脈絵文字の事前スコア（モデルごとに一度だけ計算）の保存先。 */

        /** SUMIRE-LM の表（tools/sumire_lm/export_od.py の出力）を置くディレクトリ名（外部ファイル領域 / 内部 / アセット）。 */
        private const val SUMIRE_LM_TABLE_DIR = "sumire_lm"
        /** 表が見つからなかったときに次に探すまでの間隔。 */
        private const val SUMIRE_LM_RETRY_MS = 30_000L
        /** 案2 ラティス辺コスト表（LatticeLmCost、SLC2）のアセット。ビルド時に lm-data から取得（無ければ従来どおり）。 */
        private const val LATTICE_LM_ASSET = "lattice_lm/lc_np1m.slc"
        private const val NEXT_WORD_CANDIDATE_LIMIT = 10

        /** 予測の上から何個を「上位に出した」とみなすか（使われなければ弱める）。 */
        private const val LEARNING_FEEDBACK_PREDICTION_SLOTS = 2
        /** 文の途中の予測を予測行の先頭に置く最大件数。 */
        private const val TAIL_PREDICTION_SLOTS = 4
        private const val LONG_DELAY_TIME = 64L
        private const val DEFAULT_DELAY_MS = 1000L
        /**
         * ちらつき対策（[ComposingTextGate]、2026-12-11）のつまみ。true: 並べ替えが走る入力では、ラティスの 1 位を
         * 入力欄にすぐ書かず、候補欄にも出さず、並べ替えが終わってから最終 1 位だけを 1 回書く（期限なし、
         * 2026-12-14）。並べ替えが失敗・使えない・1 位が変わらないならラティスの結果を 1 回出す。false: 従来どおり
         * （ラティスの 1 位を書き、並べ替えの 1 位が違えばもう一度書き換える）。
         */
        private const val RERANK_COMPOSING_GATE_ENABLED = true

        /** 門の安全弁（ms）。並べ替えがこれを超えたときだけ持っていたラティスの結果を先に出す（2026-12-14 に通常の期限は外した経緯あり。凍結防止のみ）。 */
        private const val RERANK_HOLD_DEADLINE_MS = 250L
        private const val PAGE_SIZE: Int = 5
        /** Height of necookey's bottom (prediction) candidate row. */
        private const val NECOOKEY_PREDICTION_ROW_HEIGHT_DP = 44
        /** チップの再変換でエンジンに頼む候補数（リランカーの並べ替え元にもなる）。 */
        private const val CHIP_RECONVERT_N_BEST = 20
        private const val CHIP_EXACT_WORDS_CACHE = 64
        private const val CHIP_EXACT_WORDS_MAX = 300
        /** スペースを押したときにチップ状態ができるのを待つ上限（間に合わなければ従来のスペース変換）。 */
        private const val CHIP_SPACE_WAIT_MS = 600L
        private const val CHIP_STATE_POLL_MS = 16L
        /** AI の印: 打つ手がこれだけ止まったら S9 を走らせる（2026-12-15）。 */
        private const val S9_MARK_PAUSE_MS = 0L
        /** S9 の判定から守る学習・履歴の語の使用回数の下限（1 回だけの確定は守らない）。 */
        private const val S9_PROTECT_MIN_USES = 2
        /** チップ確定の学習で使う候補スコア（文節セッションの既定と同じ）。 */
        private const val CHIP_LEARNING_CANDIDATE_SCORE = 3000
        /** 打ち直しで書く新しい表記の候補スコア（候補順 1 扱い）。 */
        private const val RETYPE_LEARNING_CANDIDATE_SCORE = 3000
        /** チップで直した区切りの学習（[LearnedBoundaries]）の保存先（filesDir 内）。 */
        private const val LEARNED_BOUNDARIES_FILE = "learned_boundaries.tsv"
        private val DEFAULT_DELETE_KEY_FLICK_TARGETS =
            DeleteKeyFlickDeleteTargetRepository.DEFAULT_TARGET_SYMBOLS.toSet()
        private val ALWAYS_DELETE_KEY_FLICK_BOUNDARIES = setOf(' ', '　', '\n')

        private val passwordTypes = setOf(
            InputTypeForIME.TextWebPassword,
            InputTypeForIME.TextPassword,
            InputTypeForIME.NumberPassword,
            InputTypeForIME.TextVisiblePassword,
        )

        private val passwordTypesWithOutNumber = setOf(
            InputTypeForIME.TextWebPassword,
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextVisiblePassword,
        )

        private val numberTypes = setOf(
            InputTypeForIME.Number,
            InputTypeForIME.NumberDecimal,
            InputTypeForIME.NumberPassword,
            InputTypeForIME.NumberSigned,
            InputTypeForIME.Phone,
            InputTypeForIME.Date,
            InputTypeForIME.Datetime,
            InputTypeForIME.Time,
        )

    }

    private var currentHighlightIndex: Int = RecyclerView.NO_POSITION

    private var modeSwitchAwaitingCursorPosition = false

    private var dismissJob: Job? = null

    private var currentCustomKeyboardPosition = 0

    private var currentEnterKeyIndex: Int = 0 // 0:改行, 1:確定,
    private var currentDakutenKeyIndex: Int = 0 // 0:^_^, 1:゛゜
    private var currentSpaceKeyIndex: Int = 0 // 0: Space, 1: Convert
    private var currentKatakanaKeyIndex: Int = 0 // 0: SiwtchToNumber, 1: Katakana
    private var currentInputModeForSession: InputMode = InputMode.ModeJapanese
    private var currentQwertyRomajiModeForSession: Boolean = true

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var systemBottomInset = 0

    /**
     * Android 9 introduced the IME navigation-bar extension behavior that lets the
     * keyboard window draw into the navigation-bar area. Older releases keep the
     * legacy IME window bounds, so adding a navigation inset there would double-count
     * space that is already excluded from the window.
     */
    private val supportsNavbarExtension: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    private var suppressSuggestions: Boolean = false

    private var countToggleKatakana = 0

    private var hardKeyboardShiftPressd = false
    private var softwareQwertyShiftPressed = false
    /**
     * Software Caps Lock is kept separately from the one-shot/romaji Shift latch.
     * The latter intentionally lives until the current composition boundary, while
     * Caps Lock must survive committing that composition.
     */
    private val isRomajiShiftPressed: Boolean
        get() = hardKeyboardShiftPressd || softwareQwertyShiftPressed

    private var isDefaultRomajiHenkanMap = false

    private var bunsetusMultipleDetect = false

    private var lastCandidate: String? = ""

    private val lastLocalUpdatedInput = MutableStateFlow("")

    private var addUserDictionaryPopup: PopupWindow? = null

    private var filteredCandidateList: List<Candidate>? = emptyList()
    private var rerankJob: Job? = null
    private var rerankRequestToken: Long = 0L

    /** ちらつき対策: 並べ替えの最終 1 位を待つ間、ラティスの 1 位を入力欄に書かずに持つ（[ComposingTextGate]）。 */
    private val composingGate = ComposingTextGate<Candidate>()
    /** ちらつき対策: 並べ替えが終わるまで出さずに持つ候補欄（ラティスの結果）。並べ替えが変えなければこれを 1 回出す。 */
    private val heldCandidateUi = HeldCandidateUi<suspend () -> Unit>()
    /** Main. 門が自分で入力欄を書いている間 true（[setComposingText] が待ちを捨てないように）。 */
    private var composingGateWriting = false

    // necookey: two-row candidate bar + SUMIRE-LM rerank of Sumire's draft.
    private val necookeyCandidateBarConfig = NecookeyCandidateBarConfig.DEFAULT
    private var necookeyRerankJob: Job? = null

    /** Rerank cache key of [necookeyRerankJob]; a repeat request for the same key keeps the running job. */
    private var necookeyRerankJobKey: String? = null
    private var necookeyRerankJobInput: String? = null
    /** Newest candidate token for [necookeyRerankJobInput]; the running job publishes with it. */
    private var necookeyRerankLatestToken: CandidateRequestToken? = null
    /** Bunsetsu analysis + paths of the latest two-row conversion; used to learn per bunsetsu. */
    /** Editor text left of the composition, captured for [necookeyLeftContextInput]. */
    @Volatile
    private var necookeyLeftContext: String = ""
    @Volatile
    private var necookeyLeftContextInput: String = ""
    /** Left context of the conversion the current learning session started with. */
    private var learningSessionLeftContext: String? = null

    /**
     * 候補欄に出した上位（変換の先頭・予測の上位 [LEARNING_FEEDBACK_PREDICTION_SLOTS] 個）と、そのうち後続語が支えた表記。
     * 確定で別の候補が選ばれたら、上位に出した学習語・後続語を弱める（docs/LEARNING.md）。
     */
    private class ShownForLearningFeedback(
        val input: String,
        val primary: String?,
        val topPredictions: List<Candidate>,
        val nextWords: Map<String, NextWordEntity>,
    )

    /** 今の読みに出している上位（[publishNecookeyTwoRowBar] で更新）。 */
    private var necookeyShownForFeedback: ShownForLearningFeedback? = null

    /** 今の予測に混ぜた後続語（表記 → 後続語）。[setCandidatesNecookeyTwoRow] で更新。 */
    private var necookeyShownNextWords: Map<String, NextWordEntity> = emptyMap()

    /** 末尾予測の由来（確定文字列 → 由来、診断の数え分け用。メモリ内だけ、保存しない）。 */
    private var tailPredictionSources: Map<String, Phase1Diagnostics.PredSource> = emptyMap()

    /** 学習セッション開始時（最初の確定時）に出ていた上位。 */
    private var learningSessionShown: ShownForLearningFeedback? = null
    /** Output of the last bunsetsu learned; the context of the next commit's first bunsetsu. */
    private var lastLearnedBunsetsuOutput: String? = null

    /**
     * 直前の確定で書いた学習（取り消し用）。確定直後（カーソルがそのまま・入力なし）の後退で書く前に戻す。
     * 書き込みは裏で走るので、取り消しは [jobs] の終了を待ってから行う。
     */
    private class LearningRevert(
        val committedText: String,
        val previousBunsetsuOutput: String?,
        val committedReading: String = "",
        val segments: List<Pair<String, String>> = emptyList(),
    ) {
        val jobs: MutableList<Job> = java.util.Collections.synchronizedList(ArrayList())
        @Volatile var learned: List<Pair<LearnEntity, LearnEntity?>> = emptyList()
        @Volatile var nextWords: List<Pair<NextWordEntity, NextWordEntity?>> = emptyList()
    }

    private var pendingLearningRevert: LearningRevert? = null

    /** 確定直後の後退で取り消した確定（打ち直しの検出用、[RetypeCorrection]）と、その取り消しの書き込み。 */
    private var retypeMemory: RetypeCorrection.Memory? = null
    private var retypeRevertJob: Job? = null

    /** 確定後に最初に報告されたカーソル位置。ここから動いたら取り消しの対象から外す。 */
    private var learningRevertAnchor: Int = -1

    /** Reading the visible two-row top row was built for (it is not hidden while stale). */
    private var necookeyTopRowInput: String = ""
    /** Set only while a top-row candidate commit is being processed; see [recordCandidateLearning]. */
    private var learningCandidateListInput: String? = null
    @Volatile
    private var necookeyLearningAnalysis: BunsetsuAnalysis? = null
    @Volatile
    private var necookeyLearningSegmentsByString: Map<String, List<CandidateConversionSegment>> =
        emptyMap()
    private var necookeyPredictionAdapter: SuggestionAdapter? = null
    /** Input the bottom row currently belongs to; the row hides itself for any other input. */
    private var necookeyPredictionRowInput: String = ""
    private var necookeyPredictionRowCandidates: List<Candidate> = emptyList()
    // 未入力時の後続候補（下段）。上段は戻す／クリップボード等の空状態のまま。
    private var zeroQuerySuccessorCandidates: List<Candidate> = emptyList()
    private var zeroQuerySuccessorLeftContext: String = ""
    private var zeroQuerySuccessorJob: Job? = null
    private val zeroQuerySuccessorRequestId = AtomicLong(0L)
    // 修正コスト実測: 下段表示件数の重複記録防止キー（読み・選択・総数・表示数）。
    private var lastLowerVisibleKey: String? = null

    // ---- 文節チップ候補欄（docs/CHIP_BAR.md「組み込み」）。2段候補バーの上段をチップ列に替える。 ----
    /** 今の読みのチップ状態（Main で読み書き）。読みが変わったら作り直す。 */
    @Volatile
    private var chipBarState: ChipBarState? = null
    private var lastChipStripRenderKey: List<Any?>? = null

    /** 長押しの区切りポップアップで最後に指定した区切り（読み、区切り、選択）。[ChipStripView.Listener.onSegmentation]。 */
    @Volatile
    private var chipBarSegmentTarget: Triple<String, Set<Int>, Int?>? = null
    private var chipBarModel: ChipBarModel? = null
    /**
     * 直前の区切りの変更（変えた後の状態, 変える前の状態）。今の状態が「変えた後」のままの間だけ下段に「戻す」を出す
     * （docs/CHIP_BAR.md「2026-11-07 端のハンドル・戻す」）。Main。
     */
    private var chipBarUndo: Pair<ChipBarState, ChipBarState>? = null
    /** 下段の予測（2段バーの予測と同じもの）。チップ非選択のとき下段に出す。 */
    private var chipBarPredictions: List<Candidate> = emptyList()
    private var chipBarLowerRow: LowerRow? = null
    /** 候補欄の更新で取った変換（チップの元）。[setCandidatesNecookeyTwoRow] で更新。 */
    private class ChipBarSource(
        val input: String,
        val conversion: List<Candidate>,
        val segmentsByString: Map<String, List<CandidateConversionSegment>>,
        val splitPatternByCandidateString: Map<String, List<Int>>,
        val editorLeftContext: String,
    )
    @Volatile
    private var chipBarSource: ChipBarSource? = null
    /** 再変換のときリランカーに渡す入力欄の左文脈（チップ左側の表記はこの後ろに足す）。 */
    @Volatile
    private var chipBarEditorLeftContext: String = ""

    // ---- Hark案D「送信前の全文チェック」（既定オフ）。詳細は FullTextCheck。 ----
    /** 確定済みの塊（読み・表記）の追跡。メモリ内だけ、保存しない。 */
    private val fullTextTracker = FullTextCheck.Tracker()
    private var fullTextCheckJob: Job? = null

    /** 下段に出している提示と、その時点の追跡表記全体（置換前の照合用）。 */
    private var fullTextShown: List<FullTextCheck.Suggestion> = emptyList()
    private var fullTextShownSurface: String = ""
    private val chipBarOpMutex = Mutex()
    private var chipStripDecorated = false
    /** 打ち足し・後退の前にチップを変えていた状態（新しい読みへまだ引き継げていないとき。Main）。 */
    private var chipBarCarryFrom: ChipBarState? = null
    /** (文脈, 読み, sumire 最良) -> リランカーの結果（変更なしは override = null）。 */
    private data class RerankCacheEntry(val override: Candidate?, val fallback: Candidate? = null)
    private val necookeyRerankOverrideCache =
        object : LinkedHashMap<String, RerankCacheEntry>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, RerankCacheEntry>?,
            ): Boolean = size > 32
        }
    @Volatile
    private var latestCandidateSegmentInput: String = ""
    @Volatile
    private var latestCandidateSegmentsByString:
        Map<String, List<CandidateConversionSegment>> = emptyMap()

    private var currentKeyboardOrder = 0

    private data class ImeItem(
        val id: String,                 // imeId (InputMethodInfo.getId())
        val packageName: String,
        val settingsActivity: String?,   // 例: "com.example.ime.SettingsActivity"
        val label: CharSequence
    )

    private sealed class RowItem {
        data class Internal(val type: KeyboardType, val title: String) : RowItem()
        data class External(val ime: ImeItem) : RowItem()
    }

    private enum class DeleteDirection {
        BeforeCursor,
        AfterCursor
    }

    private sealed interface EditHistoryEntry {
        val previewText: String

        data class DeleteCommittedText(
            val deletedText: String,
            val direction: DeleteDirection = DeleteDirection.BeforeCursor
        ) : EditHistoryEntry {
            override val previewText: String = deletedText
        }

        data class CompositionChange(
            val beforeInput: String,
            val beforeTail: String,
            val afterInput: String,
            val afterTail: String,
            override val previewText: String
        ) : EditHistoryEntry

        data class ReplaceCommittedText(
            val beforeText: String,
            val afterText: String
        ) : EditHistoryEntry {
            override val previewText: String = beforeText
        }

    }

    private class EditHistoryBuffer {
        private val undoStack = ArrayDeque<EditHistoryEntry>()
        private val redoStack = ArrayDeque<EditHistoryEntry>()

        fun push(entry: EditHistoryEntry) {
            undoStack.addLast(entry)
            redoStack.clear()
        }

        fun popUndo(): EditHistoryEntry? {
            return if (undoStack.isEmpty()) null else undoStack.removeLast()
        }

        fun popRedo(): EditHistoryEntry? {
            return if (redoStack.isEmpty()) null else redoStack.removeLast()
        }

        fun pushRedo(entry: EditHistoryEntry) {
            redoStack.addLast(entry)
        }

        fun pushUndoFromRedo(entry: EditHistoryEntry) {
            undoStack.addLast(entry)
        }

        fun clear() {
            undoStack.clear()
            redoStack.clear()
        }

        fun isEmpty(): Boolean = undoStack.isEmpty() && redoStack.isEmpty()

        fun isNotEmpty(): Boolean = !isEmpty()

        fun hasUndoHistory(): Boolean = undoStack.isNotEmpty()

        fun hasRedoHistory(): Boolean = redoStack.isNotEmpty()

        fun peekUndoPreviewText(): String = undoStack.peekLast()?.previewText.orEmpty()

        fun peekRedoPreviewText(): String = redoStack.peekLast()?.previewText.orEmpty()
    }

    private data class DeleteHistoryBatch(
        val initialInput: String,
        val initialTail: String,
        val deletesCommittedText: Boolean,
        val deletedText: StringBuilder = StringBuilder()
    )

    // 設定値を保持するためのデータクラス
    private data class KeyboardSizePreferences(
        val heightPref: Int,
        val widthPref: Int,
        val bottomMargin: Int,
        val positionIsEnd: Boolean, // true: End, false: Start
        val candidateHeight: Int,
        val candidateEmptyHeight: Int,
        val keyboardMarginStart: Int,
        val keyboardMarginEnd: Int,
    )


    private data class KeyboardSurface(
        val rootView: View,
        val customLayout: FlickKeyboardView?,
        val suggestionRecyclerView: RecyclerView?,
        val symbolKeyboard: CustomSymbolKeyboardView?
    )

    private fun startKanaKanjiEngineLoad() {
        if (kanaKanjiEngineReady.isCompleted || kanaKanjiEngineLoadJob?.isActive == true) return
        kanaKanjiEngineLoadJob = ioScope.launch {
            val startedAt = System.nanoTime()
            try {
                val engine = kanaKanjiEngineProvider.get()
                withContext(Dispatchers.Main.immediate) {
                    kanaKanjiEngine = engine
                }
                kanaKanjiEngineReady.complete(engine)
                Timber.d(
                    "KanaKanjiEngine core dictionary load complete: " +
                        "elapsed_ms=${(System.nanoTime() - startedAt) / 1_000_000.0} " +
                        "thread=${Thread.currentThread().name}"
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                Timber.e(throwable, "Failed to load core dictionaries asynchronously")
                kanaKanjiEngineReady.completeExceptionally(throwable)
            }
        }
    }

    private suspend fun awaitKanaKanjiEngineOrNull(): KanaKanjiEngine? = try {
        kanaKanjiEngineReady.await()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (throwable: Throwable) {
        Timber.e(throwable, "KanaKanjiEngine is unavailable")
        null
    }

    private fun activateKanaKanjiEngineWhenReady(
        preferences: ImePreferencesSnapshot,
        inputSessionId: Long,
    ) {
        kanaKanjiEngineActivationJob?.cancel()
        kanaKanjiEngineActivationJob = scope.launch {
            if (awaitKanaKanjiEngineOrNull() == null) return@launch
            if (inputSessionId != flickPreviewEditorSessionId) return@launch
            if (kanaKanjiConversionSession == null) {
                startKanaKanjiConversionSession()
            }
            initializeMozcDictionaries(preferences)
            refreshCandidateStripContent()
        }
    }

    override fun onCreate() {
        super.onCreate()
        FreezeWatchdog.onImeCreated()
        window.window?.let { imeWindow ->
            if (supportsNavbarExtension) {
                WindowCompat.setDecorFitsSystemWindows(imeWindow, false)
            }
        }
        Timber.d("onCreate")
        registerCrossWindowBlurListener()
        syncLatticeLmCost()
        // 画面文脈をラティスと予測に（ContextLexicon、変換のたびに引く。作り直しは文脈が変わったときだけ）
        ContextLexicon.provider = { screenContextLexicon() }
        lifecycleRegistry = LifecycleRegistry(this)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        runtimeInputSharedPreferences =
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
        runtimeInputSharedPreferences.registerOnSharedPreferenceChangeListener(
            runtimeInputPreferenceListener
        )
        runtimeInputPreferenceListenerRegistered = true
        syncRuntimeInputPreferences()
        startKanaKanjiEngineLoad()
        loadLearnedBoundaries()
        loadUserHistory()

        observeDeleteKeyFlickTargets()

        suggestionAdapter = SuggestionAdapter().apply {
            onListUpdated = {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    updateMainCandidateStripAfterListUpdated()
                } else {
                    mainHandler.post {
                        updateMainCandidateStripAfterListUpdated()
                    }
                }
            }
            onStartAnchoredContentCommitted = {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    anchorActiveSuggestionStripStartForLeadingContent()
                } else {
                    mainHandler.post {
                        anchorActiveSuggestionStripStartForLeadingContent()
                    }
                }
            }
        }
        suggestionAdapterFull = SuggestionAdapter()
        necookeyPredictionAdapter = SuggestionAdapter()
        shortcutAdapter = ShortcutAdapter()
        keyboardLayoutEditController = KeyboardLayoutEditController(this)
        currentNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        clipboardManager =
            applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(clipboardListener)
        isClipboardHistoryFeatureEnabled = appPreference.clipboard_history_enable ?: false
        cleanupExpiredClipboardItemsIfNeeded()

        ioScope.launch {
            val initialCustomLayouts = keyboardRepository.getLayoutsNotFlowEnsuringStableIds()
            withContext(Dispatchers.Main) {
                customLayouts = initialCustomLayouts
                currentCustomKeyboardStableId = customLayouts
                    .getOrNull(currentCustomKeyboardPosition)
                    ?.stableId
                    ?.takeIf { it.isNotBlank() }
            }
            shortCurRepository.initDefaultShortcutsIfNeeded()
        }

        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        setSuggestionProgressVisible(
                            reason = SuggestionProgressReason.VoiceInput,
                            visible = true
                        )
                    }

                    override fun onBeginningOfSpeech() {

                    }

                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        setSuggestionProgressVisible(
                            reason = SuggestionProgressReason.VoiceInput,
                            visible = false
                        )
                    }

                    override fun onError(error: Int) {
                        isListening = false
                        setSuggestionProgressVisible(
                            reason = SuggestionProgressReason.VoiceInput,
                            visible = false
                        )
                    }

                    override fun onResults(results: Bundle?) {
                        isListening = false
                        val matches =
                            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull() ?: return
                        _inputString.update { text }
                        setSuggestionProgressVisible(
                            reason = SuggestionProgressReason.VoiceInput,
                            visible = false
                        )
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val matches =
                            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull() ?: return
                        _inputString.update { text }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
    }

    private fun observeDeleteKeyFlickTargets() {
        ioScope.launch {
            deleteKeyFlickDeleteTargetRepository.ensureDefaultTargets()
            deleteKeyFlickDeleteTargetRepository.observeAll().collect { targets ->
                deleteKeyFlickTargetChars = targets.mapNotNull { target ->
                    target.symbol.singleOrNull()
                }.toSet()
            }
        }
    }

    private var dockedFullCandidateLayoutManager: RecyclerView.LayoutManager? = null

    private fun resolveCandidatePanelColors(): com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors {
        val context = mainLayoutBinding?.root?.context ?: this
        val custom = if (keyboardThemeMode == "custom") com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors(
            customThemeBgColor ?: KeyboardColors.BACKGROUND,
            customThemeCandidateItemBgColor ?: Color.TRANSPARENT,
            customThemeCandidateTextColor ?: NormalKeyColors.TEXT,
            customThemeCandidateItemPressedBgColor ?: NormalKeyColors.PRESSED,
            customThemeCandidateItemPressedBgColor ?: NormalKeyColors.PRESSED,
            customThemeCandidateTextColor ?: NormalKeyColors.TEXT,
            customThemeShortcutIconColor ?: NormalKeyColors.TEXT,
        ) else null
        return com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors.resolve(
            context,
            KeyboardSkinRegistry.find(keyboardSkinId)?.palette,
            custom,
            cupertinoClassic = keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC,
        )
    }

    private var dictionaryInputConnection: InputConnection? = null
    private var dictionaryInputEditor: EditText? = null
    private var dictionaryEditorInfo: EditorInfo? = null
    private var dictionaryConfigurationChanging = false

    override fun getCurrentInputConnection(): InputConnection? =
        dictionaryInputConnection ?: super.getCurrentInputConnection()

    override fun getCurrentInputEditorInfo(): EditorInfo? =
        dictionaryEditorInfo ?: super.getCurrentInputEditorInfo()

    /**
     * [keepAppComposition] = アプリの入力欄の変換中の文字を確定せずに残す（チップの「＋辞書に登録」: 閉じたら
     * [restoreChipBarAfterAddWord] が読み・チップを戻す）。アプリ → ポップアップへ移るときだけ効く。
     */
    private fun switchDictionaryInputTarget(editor: EditText?, keepAppComposition: Boolean = false) {
        if (ngWordRegistrationPopup != null && editor !in ngWordRegistrationEditors) {
            ngWordRegistrationPopup?.dismiss()
        }
        if (chipAddWordPopup != null && editor !in chipAddWordEditors) {
            chipAddWordPopup?.dismiss()
        }
        val targetChanged = dictionaryInputEditor !== editor
        if (targetChanged) {
            keyboardPopupRequests.invalidate()
            // Undo entries contain editor text and must never cross input targets.
            deletedBuffer.clear()
            activeDeleteHistoryBatch = null
        }
        forwardDeleteCoordinator.cancel()
        // Finish the old composition before changing targets; never transfer it to another field.
        flickInputPreviewCoordinator.cancel(restore = true)
        if (keepAppComposition && dictionaryInputConnection == null && editor != null) {
            clearComposingGate()
        } else {
            finishComposingText()
        }
        candidateRequestTracker.invalidate()
        candidateRefreshCoordinator.invalidate()
        zeroQuerySuccessorRequestId.incrementAndGet()
        zeroQuerySuccessorJob?.cancel()
        zeroQuerySuccessorCandidates = emptyList()
        zeroQuerySuccessorLeftContext = ""
        defaultInputFinalizeJob?.cancel()
        defaultInputFinalizeJob = null
        clearDirectCommitCompositionState("dictionary input target")
        dictionaryInputConnection?.closeConnection()
        dictionaryInputConnection = null
        dictionaryEditorInfo = null
        dictionaryInputEditor = editor
        if (editor != null) {
            val info = EditorInfo().apply { packageName = this@IMEService.packageName }
            dictionaryInputConnection = editor.onCreateInputConnection(info)
            dictionaryEditorInfo = info
        }
        editorMutationRevision.advance()
        // App selection may have changed while its callbacks were ignored. Let the
        // next extracted-text read establish it instead of reusing a stale range.
        forwardDeleteCoordinator.reset(editor?.selectionStart ?: -1, editor?.selectionEnd ?: -1)
        resetEditorSelectionSnapshot()
        currentInputType = getCurrentInputTypeForIME2(currentInputEditorInfo)
        suppressSuggestions = showCandidateInPasswordPreference == true && currentInputType.isPassword()
        if (targetChanged) {
            setCurrentInputModeForSession(defaultInputModeFor(currentInputType))
        }
        resetRuntimeInputBehaviorForCurrentInput()
        if (targetChanged) refreshEditHistoryUi()
    }

    private fun onDictionaryEditorSelectionChanged(editor: EditText, start: Int, end: Int) {
        if (dictionaryInputEditor !== editor) return
        horizontalCursorSelectionRevision.incrementAndGet()
        forwardDeleteCoordinator.onSelectionChanged(start, end)
    }

    override fun onCreateInputView(): View? {
        Timber.d("onCreateInputView")
        // もしコンテナがすでに存在している場合、システムが再追加できるように
        // 古い親から切り離す。
        keyboardContainer?.let {
            (it.parent as? ViewGroup)?.removeView(it)
        }

        // もしコンテナがまだ一度も作成されていない場合（初回起動時）のみ、
        // 作成とセットアップを行う。
        if (keyboardContainer == null) {
            isTablet = resources.getBoolean(com.kazumaproject.core.R.bool.isTablet)
            keyboardContainer = FrameLayout(this)

            // コンテナの内部にキーボードのUIをセットアップする
            setupKeyboardView()
            // 初回のみ実行したい他のセットアップ処理

            mainLayoutBinding?.let { mainView ->
                if (lifecycle.currentState == Lifecycle.State.CREATED) {
                    startScope(mainView)
                } else {
                    scope.coroutineContext.cancelChildren()
                    startScope(mainView)
                }
            }
        } else {
            scope.coroutineContext.cancelChildren()
            mainLayoutBinding?.let { mainView ->
                rebindMainKeyboardInputListeners(mainView)
                scheduleMainKeyboardInputListenerRebind(mainView)
                startScope(mainView)
            }
        }
        return keyboardContainer
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        // 前の欄の未確定文（送信して次の欄・同じ欄の再開等）は、捨てる前に
        // 見えていた変換を受け入れたものとして学習・教師へ流す。新しい欄へは書かない。
        learnVisibleComposingAsAccepted("start_input")
        // Hark案D: 前の欄の追跡と提示は持ち越さない。
        fullTextCheckJob?.cancel()
        clearFullTextShown(countRejected = true)
        fullTextTracker.clear()
        dismissKeyboardSelectionPopups()
        clearComposingGate()
        heldCandidateUi.clear()
        super.onStartInput(attribute, restarting)
        // 別の欄・キーボードの切り替え: 入力欄の前後は読み直す（onStartInputView・onUpdateSelection で変換中でないときに読む）
        ScreenContextStore.markEditorStale()
        forwardDeleteCoordinator.reset(attribute?.initialSelStart ?: -1, attribute?.initialSelEnd ?: -1)
        resetEditorSelectionSnapshot()
        flickPreviewEditorSessionId += 1L
        flickInputPreviewCoordinator.resetForEditorSession()
        Timber.d("onStartInput: ${Build.MANUFACTURER}")
        Timber.d("onUpdate onStartInput called $restarting ${attribute?.imeOptions}")
        isTablet = resources.getBoolean(com.kazumaproject.core.R.bool.isTablet)
        resetAllFlags()
        shortcutToolbarHiddenForCandidates = false
        modeSwitchAwaitingCursorPosition = false
        _suggestionViewStatus.update { true }
        val preferences = ImePreferencesSnapshot.from(
            appPreference = appPreference,
            dictionarySourceResolver = dictionarySourceResolver,
        )
        applyImePreferences(preferences)
        kanaKanjiConversionSession = null
        editorMutationRevision.restart()
        candidateRequestTracker.restart(
            editorMutationRevision = editorMutationRevision.current(),
        )
        candidateRefreshCoordinator.restart()
        activateKanaKanjiEngineWhenReady(
            preferences = preferences,
            inputSessionId = flickPreviewEditorSessionId,
        )
        applyCandidateAppearance()
        applySymbolKeyboardAppearance()
        resetKeyboard()
        refreshClipboardPreviewSnapshot()
        syncCustomKeyboardSuggestionPreference()
        refreshCandidateStripContent()
    }

    private fun startKanaKanjiConversionSession() {
        kanaKanjiConversionSession = KanaKanjiConversionSession(engine = kanaKanjiEngine)
        candidateRequestTracker.restart(
            editorMutationRevision = editorMutationRevision.current(),
        )
        candidateRefreshCoordinator.restart()
    }

    private fun syncCustomKeyboardSuggestionPreference() {
        val latestPreference = appPreference.custom_keyboard_suggestion_preference ?: true
        customKeyboardSuggestionPreference = latestPreference
        suggestionAdapter?.updateCustomTabVisibility(latestPreference)
    }

    private fun syncNgramDictionaryPreferences() {
        SystemNgramRuntime.setEnabled(
            this,
            appPreference.system_ngram_dictionary_enable_preference,
        )
    }

    /**
     * Keeps settings that users expect to take effect immediately in sync with every
     * already-inflated keyboard surface. The same AppPreference keys used by the settings
     * screen are read here; no second preference store is involved.
     */
    private fun syncRuntimeInputPreferences() {
        assertMainThread("syncRuntimeInputPreferences")

        val readingTextSize = appPreference.live_conversion_candidate_yomi_size.toFloat()
        listOfNotNull(suggestionAdapter, suggestionAdapterFull)
            .forEach { it.setCandidateYomiTextSize(readingTextSize) }





        val sensitivity = (appPreference.flick_sensitivity_preference ?: 100).coerceIn(1, 200)
        val thresholdShape = FlickThresholdShape.fromPreferenceValue(
            appPreference.flick_threshold_shape_preference
        )
        val diagonalMode = appPreference.tfbi_diagonal_recognition_mode_preference
        val longPressTimeout =
            (appPreference.long_press_timeout_preference ?: 300).coerceIn(100, 2000)
        val tfbiPopupPresentationMode = appPreference.flick_tfbi_popup_presentation
        val tfbiFlickStartPositionMode = appPreference.flick_tfbi_flick_start_position

        flickSensitivityPreferenceValue = sensitivity
        flickThresholdShapePreferenceValue = thresholdShape
        tfbiDiagonalRecognitionMode = diagonalMode
        longPressTimeoutPreferenceValue = longPressTimeout
        flickEditorPreviewPreference = appPreference.flick_editor_preview_preference
        flickEditorPreviewDelayMillis = appPreference.flick_editor_preview_delay_ms
        deleteLongPressConversionBehavior =
            DeleteLongPressConversionBehavior.fromPreferenceValue(
                appPreference.delete_long_press_conversion_behavior
            )
        val latestTenkeyUseThreeStateKeyboard =
            appPreference.tenkey_use_three_state_keyboard_preference
        val latestTenkeyNumberSymbolKeyGapDp =
            appPreference.tenkey_number_symbol_key_gap_preference
        if (
            latestTenkeyUseThreeStateKeyboard != tenkeyUseThreeStateKeyboard ||
            latestTenkeyNumberSymbolKeyGapDp != tenkeyNumberSymbolKeyGapDp
        ) {
            tenkeyUseThreeStateKeyboard = latestTenkeyUseThreeStateKeyboard
            tenkeyNumberSymbolKeyGapDp = latestTenkeyNumberSymbolKeyGapDp
        }
        customKeymapGuidePreference = appPreference.flick_keymap_guide_layout ?: false
        runtimeGestureSettingsSource.update(
            flickSensitivity = sensitivity,
            flickThresholdShape = thresholdShape,
            tfbiDiagonalRecognitionMode = diagonalMode,
            independentMultiTouchEnabled = appPreference.independent_multi_touch_preference,
            longPressTimeoutMillis = longPressTimeout.toLong()
        )

        mainLayoutBinding?.apply {
            applyCurrentFlickGuidePreference(customLayoutDefault)
            customLayoutDefault.setTfbiPopupPresentationMode(tfbiPopupPresentationMode)
            customLayoutDefault.setTfbiFlickStartPositionMode(tfbiFlickStartPositionMode)
        }
        applyIndependentMultiTouchPreference()
        syncCustomKeyboardHitTestPreference()
    }

    private fun applyIndependentMultiTouchPreference() {
    }

    private fun customKeyboardHitTestMode(): KeyHitTestMode =
        if (appPreference.custom_keyboard_input_in_empty_areas_preference) {
            KeyHitTestMode.NEAREST_KEY
        } else {
            KeyHitTestMode.NEAREST_KEY_IN_KEY_CELLS
        }

    private fun syncCustomKeyboardHitTestPreference() {
        val hitTestMode = customKeyboardHitTestMode()

        val isCustomLayoutActive = qwertyMode.value == TenKeyQWERTYMode.Custom ||
            (qwertyMode.value == TenKeyQWERTYMode.Number &&
                numberUsageCustomKeyboardLayoutOrNull() != null)
        if (isCustomLayoutActive) {
            getActiveKeyboardSurface()?.customLayout
                ?.takeIf { it.activeKeyHitTestMode != KeyHitTestMode.KEY_BOUNDS }
                ?.setKeyHitTestMode(hitTestMode)
        }
    }

    private fun applyImePreferences(savedPreferences: ImePreferencesSnapshot) {
        val preferences = savedPreferences.withKeyboardSkinAppearance()
        keyboardSkinId = preferences.keyboardSkin
        val deleteKeyFlickPreferencesChanged =
            isDeleteLeftFlickPreference != preferences.isDeleteLeftFlickPreference ||
                    isDeleteUpFlickPreference != preferences.isDeleteUpFlickPreference ||
                    isDeleteDownFlickPreference != preferences.isDeleteDownFlickPreference

        keyboardOrder = preferences.keyboardOrder
        candidateTabOrder = preferences.candidateTabOrder
        predictionConfig = preferences.predictionConfig
        mozcUTPersonName = preferences.mozcUTPersonName
        mozcUTPlaces = preferences.mozcUTPlaces
        // 地名辞書は予測の地名候補でしか使わない: 設定がオフなら読まない・オンになったら読む（lean-1211）
        if (::kanaKanjiEngine.isInitialized && kanaKanjiEngine.placesDictionaryWanted != (mozcUTPlaces == true)) {
            kanaKanjiEngine.placesDictionaryWanted = mozcUTPlaces == true
            ioScope.launch { runCatching { kanaKanjiEngine.syncPlacesDictionary() } }
        }
        mozcUTWiki = preferences.mozcUTWiki
        mozcUTNeologd = preferences.mozcUTNeologd
        mozcUTWeb = preferences.mozcUTWeb
        isFlickOnlyMode = preferences.isFlickOnlyMode
        flickEditorPreviewPreference = preferences.flickEditorPreviewPreference
        flickEditorPreviewDelayMillis = preferences.flickEditorPreviewDelayMillis
        delayTime = preferences.delayTime
        isLearnDictionaryMode = preferences.isLearnDictionaryMode
        incognitoModeDetectionPreference = preferences.incognitoModeDetectionPreference
        showLearnedCandidatesInIncognitoPreference =
            preferences.showLearnedCandidatesInIncognitoPreference
        isUserDictionaryEnable = preferences.isUserDictionaryEnable
        SystemNgramRuntime.setEnabled(this, preferences.systemNgramDictionaryEnabled)
        listOfNotNull(suggestionAdapter, suggestionAdapterFull).forEach { adapter ->
            adapter.setShowDictionaryCandidateLabels(preferences.showDictionaryCandidateLabels)
        }
        suppressHentaiganaCandidates = preferences.suppressHentaiganaCandidates
        hankakuPreference = preferences.hankakuPreference
        isLiveConversionEnable = preferences.isLiveConversionEnable
        liveConversionStartLength = preferences.liveConversionStartLength.coerceIn(1, 10)
        showLiveConversionCandidateYomi = preferences.showLiveConversionCandidateYomi
        val shouldShowLiveConversionCandidateYomi =
            preferences.isLiveConversionEnable && preferences.showLiveConversionCandidateYomi
        listOfNotNull(suggestionAdapter, suggestionAdapterFull).forEach { adapter ->
            adapter.setCandidateYomiMode(preferences.liveConversionCandidateYomiMode)
            adapter.setCandidateYomiTextSize(preferences.liveConversionCandidateYomiTextSize.toFloat())
            adapter.setShowCandidateYomiForLiveConversion(shouldShowLiveConversionCandidateYomi)
        }
        nBest = preferences.nBest
        conversionBeamWidth = preferences.conversionBeamWidth
        flickSensitivityPreferenceValue = preferences.flickSensitivityPreferenceValue
        flickThresholdShapePreferenceValue = FlickThresholdShape.fromPreferenceValue(
            preferences.flickThresholdShapePreferenceValue
        )
        tfbiDiagonalRecognitionMode = TfbiDiagonalRecognitionMode.fromPreferenceValue(
            preferences.tfbiDiagonalRecognitionModePreferenceValue
        )
        longPressTimeoutPreferenceValue = preferences.longPressTimeoutPreferenceValue
        tenkeyShowIMEButtonPreference = preferences.tenkeyShowIMEButtonPreference
        tenkeySpaceFlickPreference = preferences.tenkeySpaceFlickPreference
        qwertyEnableZenkakuSpacePreference = preferences.qwertyEnableZenkakuSpacePreference
        qwertyRomajiHankakuNumberPreference = preferences.qwertyRomajiHankakuNumberPreference
        qwertyRomajiHankakuSymbolPreference = preferences.qwertyRomajiHankakuSymbolPreference
        showCandidateInPasswordPreference = preferences.showCandidateInPasswordPreference
        isNgWordEnable = preferences.isNgWordEnable
        deleteKeyHighLight = preferences.deleteKeyHighLight
        customKeyboardSuggestionPreference = preferences.customKeyboardSuggestionPreference
        userDictionaryPrefixMatchNumber = preferences.userDictionaryPrefixMatchNumber
        candidateColumns = preferences.candidateColumns
        candidateColumnsLandscape = preferences.candidateColumnsLandscape
        candidateTabVisibility = preferences.candidateTabVisibility
        symbolKeyboardFirstItem = preferences.symbolKeyboardFirstItem
        defaultEmojiSkinTonePreference = preferences.defaultEmojiSkinTone
        tenkeyUseThreeStateKeyboard = preferences.tenkeyUseThreeStateKeyboard
        tenkeyNumberSymbolKeyGapDp = preferences.tenkeyNumberSymbolKeyGapDp
        customKeymapGuidePreference = preferences.customKeymapGuide
        flickGuideTextSizeSpPreference = preferences.flickGuideTextSizeSp
        flickGuideMaxCharactersPreference = preferences.flickGuideMaxCharacters
        isKeyboardRounded = preferences.isKeyboardRounded
        keyboardCornerRadiusDp = preferences.keyboardCornerRadiusDp.coerceIn(0, 64)
        keyboardCornerTopLeft = preferences.keyboardCornerTopLeft
        keyboardCornerTopRight = preferences.keyboardCornerTopRight
        keyboardCornerBottomLeft = preferences.keyboardCornerBottomLeft
        keyboardCornerBottomRight = preferences.keyboardCornerBottomRight
        reconversionEnabledPreference = preferences.reconversionEnabled
        shortcutTollbarVisibility = preferences.shortcutTollbarVisibility
        shortcutToolbarIntegratedInSuggestion = preferences.shortcutToolbarIntegratedInSuggestion
        shortcutToolbarHeightDp = preferences.shortcutToolbarHeightDp
        shortcutToolbarIconSizeDp = preferences.shortcutToolbarIconSizeDp
        mainLayoutBinding?.let {
            applyShortcutToolbarSize(
                mainView = it,
                forceLayout = true
            )
        }
        isDeleteLeftFlickPreference = preferences.isDeleteLeftFlickPreference
        isDeleteUpFlickPreference = preferences.isDeleteUpFlickPreference
        isDeleteDownFlickPreference = preferences.isDeleteDownFlickPreference
        if (deleteKeyFlickPreferencesChanged) {
            refreshDeleteKeyFlickPreferenceLayouts()
        }
        clipboardPreviewVisibility = preferences.clipboardPreviewVisibility
        clipboardPreviewTapToDelete = preferences.clipboardPreviewTapToDelete
        tenkeyHeightPreferenceValue = preferences.tenkeyHeightPreferenceValue
        tenkeyWidthPreferenceValue = preferences.tenkeyWidthPreferenceValue
        candidateViewHeightPreferenceValue = preferences.candidateViewHeightPreferenceValue
        candidateViewHeightEmptyPreferenceValue =
            preferences.candidateViewHeightEmptyPreferenceValue
        tenkeyPositionPreferenceValue = preferences.tenkeyPositionPreferenceValue
        tenkeyBottomMarginPreferenceValue = preferences.tenkeyBottomMarginPreferenceValue
        tenkeyStartMarginPreferenceValue = preferences.tenkeyStartMarginPreferenceValue
        tenkeyEndMarginPreferenceValue = preferences.tenkeyEndMarginPreferenceValue
        tenkeyLandScapeStartMarginPreferenceValue =
            preferences.tenkeyLandscapeStartMarginPreferenceValue
        tenkeyLandScapeEndMarginPreferenceValue =
            preferences.tenkeyLandscapeEndMarginPreferenceValue
        enableShowLastShownKeyboardInRestart =
            preferences.enableShowLastShownKeyboardInRestart
        lastSavedKeyboardPosition = preferences.lastSavedKeyboardPosition
        val keyboardSelection = if (preferences.enableShowLastShownKeyboardInRestart) {
            resolveKeyboardForDisplay(
                requestedType = null,
                savedPosition = preferences.lastSavedKeyboardPosition,
                source = "applyImePreferences.restoreLastShown",
                persistNormalizedPosition = true,
                applyOrientation = false
            )
        } else {
            resolveKeyboardForDisplay(
                requestedType = null,
                savedPosition = null,
                source = "applyImePreferences.firstKeyboard",
                applyOrientation = false
            )
        }
        currentKeyboardOrder = keyboardSelection.resolvedIndex ?: 0
        tenkeyHeightLandScapePreferenceValue = preferences.tenkeyHeightLandscapePreferenceValue
        tenkeyWidthLandScapePreferenceValue = preferences.tenkeyWidthLandscapePreferenceValue
        candidateViewLandScapeHeightPreferenceValue =
            preferences.candidateViewLandscapeHeightPreferenceValue
        candidateViewLandScapeHeightEmptyPreferenceValue =
            preferences.candidateViewLandscapeHeightEmptyPreferenceValue
        tenkeyLandScapePositionPreferenceValue =
            preferences.tenkeyLandscapePositionPreferenceValue
        tenkeyLandScapeBottomMarginPreferenceValue =
            preferences.tenkeyLandscapeBottomMarginPreferenceValue
        keyboardThemeMode = preferences.keyboardThemeMode
        customThemeBgColor = preferences.customThemeBgColor
        customThemeKeyColor = preferences.customThemeKeyColor
        customThemeSpecialKeyColor = preferences.customThemeSpecialKeyColor
        customThemeKeyTextColor = preferences.customThemeKeyTextColor
        customThemeSpecialKeyTextColor = preferences.customThemeSpecialKeyTextColor
        customThemeCandidateTextColor = preferences.customThemeCandidateTextColor
        customThemeCandidateItemBgColor = preferences.customThemeCandidateItemBgColor
        customThemeCandidateItemPressedBgColor = preferences.customThemeCandidateItemPressedBgColor
        customThemeCandidateEmptyPopupBgColor =
            preferences.customThemeCandidateEmptyPopupBgColor
        customThemeCandidateEmptyPopupTextColor =
            preferences.customThemeCandidateEmptyPopupTextColor
        customThemeShortcutIconColor = preferences.customThemeShortcutIconColor
        liquidGlassThemePreference = preferences.liquidGlassThemePreference
        liquidGlassBlurRadiousPreference = preferences.liquidGlassBlurRadiousPreference
        liquidGlassKeyBlurRadiousPreference = preferences.liquidGlassKeyBlurRadiousPreference
        customKeyBorderEnablePreference = preferences.customKeyBorderEnablePreference
        customKeyBorderEnableColor = preferences.customKeyBorderEnableColor
        customComposingTextPreference = preferences.customComposingTextPreference
        inputCompositionBackgroundColor = preferences.inputCompositionBackgroundColor
        inputCompositionTextColor = preferences.inputCompositionTextColor
        inputConversionBackgroundColor = preferences.inputConversionBackgroundColor
        inputConversionTextColor = preferences.inputConversionTextColor
        inputCompositionAfterBackgroundColor =
            manipulateColor(preferences.inputCompositionBackgroundColor, 1.2f)
        conversionCandidatesRomajiEnablePreference =
            preferences.conversionCandidatesRomajiEnablePreference
        learnFirstCandidateDictionaryPreference =
            preferences.learnFirstCandidateDictionaryPreference
        learnDictionaryAllowMixedSymbolsNumbersPreference =
            preferences.learnDictionaryAllowMixedSymbolsNumbersPreference
        enablePredictionSearchLearnDictionaryPreference =
            preferences.enablePredictionSearchLearnDictionaryPreference
        learnPredictionPreference = preferences.learnPredictionPreference
        userDictionaryPredictionCandidateLimit =
            preferences.userDictionaryPredictionCandidateLimit.coerceIn(1, 8)
        learnDictionaryPredictionCandidateLimit =
            preferences.learnDictionaryPredictionCandidateLimit.coerceIn(1, 8)
        customKeyBorderWidth = preferences.customKeyBorderWidth
        refreshReconversionUi()
    }

    private fun initializeMozcDictionaries(@Suppress("UNUSED_PARAMETER") preferences: ImePreferencesSnapshot) {
        applyDictionaryOverrideRevisionIfNeeded()
        if (!kanaKanjiEngine.isSystemUserDictionaryInitialized() &&
            systemUserDictionaryLoadJob?.isActive != true
        ) {
            systemUserDictionaryLoadJob = ioScope.launch {
                runCatching {
                    kanaKanjiEngine.loadSystemUserDictionaryFromFiles(applicationContext)
                }.onFailure {
                    Timber.w(it, "Failed to load system user dictionary asynchronously")
                }
                withContext(Dispatchers.Main.immediate) {
                    if (isInputViewActive) {
                        requestCandidateRefresh(CandidateShowFlag.Updating)
                    }
                }
            }
        }
    }

    private suspend fun awaitSystemUserDictionaryLoad() {
        systemUserDictionaryLoadJob?.join()
    }

    private fun updateIncognitoModeState(editorInfo: EditorInfo?) {
        val detected = incognitoModeDetectionPreference &&
                editorInfo != null &&
                (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        isPrivateMode = detected
        candidateStripIncognitoVisible = detected
        candidateStripIncognitoIconDrawable = if (detected) {
            ContextCompat.getDrawable(this, com.kazumaproject.core.R.drawable.incognito)
        } else {
            null
        }
        suggestionAdapter?.setIncognitoIcon(candidateStripIncognitoIconDrawable)
        suggestionAdapterFull?.setIncognitoIcon(candidateStripIncognitoIconDrawable)
        refreshCandidateStripContent()
    }

    private fun learnedRepositoryForSuggestion(): LearnRepository? {
        if (isLearnDictionaryMode != true) return null
        if (isPrivateMode && !showLearnedCandidatesInIncognitoPreference) return null
        return learnRepository
    }

    private fun applyDictionaryOverrideRevisionIfNeeded() {
        val currentRevision = dictionaryOverrideStore.currentRevision
        val englishReadingEnabled =
            dictionarySourceResolver.resolveCategoryLoadState(DictionaryCategory.ENGLISH_READING) !=
                DictionaryCategoryLoadState.Disabled
        if (currentRevision == lastAppliedDictionaryOverrideRevision &&
            englishReadingEnabled == lastAppliedEnglishReadingEnabled
        ) return
        if (dictionaryOverrideApplyJob?.isActive == true) return

        // Asset opening and dictionary decoding must stay on IO. Only the lightweight candidate
        // refresh at the end of this job is dispatched back to the main thread.
        // 地名は補助辞書復帰で同梱・既定オン。旧 mozc_ut_places（既定false）でなくsnapshot側の実効値を使う。
        kanaKanjiEngine.placesDictionaryWanted = mozcUTPlaces == true
        dictionaryOverrideApplyJob = ioScope.launch {
            val revisionToApply = dictionaryOverrideStore.currentRevision
            val englishReadingEnabledToApply =
                dictionarySourceResolver.resolveCategoryLoadState(
                    DictionaryCategory.ENGLISH_READING
                ) != DictionaryCategoryLoadState.Disabled
            val initialOptionalStateOnly =
                lastAppliedDictionaryOverrideRevision == Long.MIN_VALUE &&
                    !kanaKanjiEngine.isInitialOptionalDictionaryStateLoaded()
            val startedAt = System.nanoTime()
            val success = runCatching {
                if (initialOptionalStateOnly) {
                    kanaKanjiEngine.initializeOptionalDictionaryStateFromCurrentSources()
                } else {
                    kanaKanjiEngine.applyDictionaryOverrideState(applicationContext)
                    englishEngine.reloadDictionariesFromCurrentSources(dictionaryBinaryReader)
                }
            }.onFailure {
                Timber.w(it, "Failed to apply dictionary override revision $revisionToApply")
            }.isSuccess

            if (
                success &&
                dictionaryOverrideStore.currentRevision == revisionToApply &&
                (
                    dictionarySourceResolver.resolveCategoryLoadState(
                        DictionaryCategory.ENGLISH_READING
                    ) != DictionaryCategoryLoadState.Disabled
                    ) == englishReadingEnabledToApply
            ) {
                lastAppliedDictionaryOverrideRevision = revisionToApply
                lastAppliedEnglishReadingEnabled = englishReadingEnabledToApply
                if (initialOptionalStateOnly) {
                    Timber.d(
                        "Initial optional dictionary state loaded without core reload: " +
                            "elapsed_ms=${(System.nanoTime() - startedAt) / 1_000_000.0}"
                    )
                }
            }

            if (success) {
                withContext(Dispatchers.Main.immediate) {
                    if (isInputViewActive) {
                        requestCandidateRefresh(CandidateShowFlag.Updating)
                    }
                }
            }
        }
    }

    private fun applyKeyboardBackgroundIfNeeded(
        mainView: MainLayoutBinding,
        skipForFloatingMode: Boolean = true
    ) {
    }

    private fun createKeyboardBackgroundDrawable(
        @ColorInt color: Int,
        radiusDp: Int,
        topLeft: Boolean,
        topRight: Boolean,
        bottomRight: Boolean,
        bottomLeft: Boolean
    ): GradientDrawable {
        val radiusPx = radiusDp * resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadii = floatArrayOf(
                if (topLeft) radiusPx else 0f,
                if (topLeft) radiusPx else 0f,
                if (topRight) radiusPx else 0f,
                if (topRight) radiusPx else 0f,
                if (bottomRight) radiusPx else 0f,
                if (bottomRight) radiusPx else 0f,
                if (bottomLeft) radiusPx else 0f,
                if (bottomLeft) radiusPx else 0f
            )
        }
    }

    private fun applyCandidateExpandedSurfaceBackground(
        view: View,
        transparentWithLiquidGlass: Boolean = false,
    ) {
        view.background = if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) {
            com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.panelBackground(
                alpha = if (transparentWithLiquidGlass && liquidGlassThemePreference == true) 0 else 255,
            )
        } else {
            null
        }
    }

    private fun applyKeyboardContainerBackgrounds(mainView: MainLayoutBinding) {
        applyCandidateExpandedSurfaceBackground(
            mainView.candidatesRowView,
            transparentWithLiquidGlass = true,
        )
        KeyboardSkinRegistry.find(keyboardSkinId)?.let { skin ->
            val keyboardBackground = skin.keyboardDrawable(resources)
            if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) {
                applyClassicKeyboardCornerRounding(
                    drawable = keyboardBackground,
                    rounded = isKeyboardRounded == true,
                    radiusDp = keyboardCornerRadiusDp,
                    density = resources.displayMetrics.density,
                    topLeft = keyboardCornerTopLeft,
                    topRight = keyboardCornerTopRight,
                    bottomRight = keyboardCornerBottomRight,
                    bottomLeft = keyboardCornerBottomLeft,
                )
                val chrome = com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome
                mainView.suggestionViewParent.background = chrome.panelBackground()
                mainView.candidateTabLayout.background = chrome.tabsBackground()
                mainView.shortcutToolbarRecyclerview.background = chrome.toolbarBackground(resources)
            } else {
                mainView.suggestionViewParent.background = skin.keyboardDrawable(resources)
                mainView.candidateTabLayout.setBackgroundColor(skin.palette.background)
                mainView.shortcutToolbarRecyclerview.background = null
            }
            mainView.root.background = keyboardBackground
            return
        }
        mainView.shortcutToolbarRecyclerview.background = null
        // The frame is always rounded at R24 (= 8dp edge gap + 16dp key
        // radius, concentric with the edge keys and the top-right buttons).
        // Saved corner radius / per-corner toggles from the old settings UI
        // must not flatten it again, so they are not read here. Skins keep
        // their own frame above.
        val backgroundColor = when (keyboardThemeMode) {
            "custom" -> customThemeBgColor ?: KeyboardColors.BACKGROUND
            else -> KeyboardColors.BACKGROUND
        }
        listOf(
            mainView.root,
            mainView.suggestionViewParent,
            mainView.candidateTabLayout,
        ).forEach { view ->
            view.background = createKeyboardBackgroundDrawable(
                color = backgroundColor,
                radiusDp = KeyboardCornerRadius.OUTER_DP,
                topLeft = true,
                topRight = true,
                bottomRight = true,
                bottomLeft = true
            )
            view.backgroundTintList = null
        }
    }

    private fun applyNormalKeyboardChrome(mainView: MainLayoutBinding) {
        applyKeyboardContainerBackgrounds(mainView)
        applyImeGlassSurfaceAlpha(mainView)

        mainView.root.outlineProvider = ViewOutlineProvider.BACKGROUND
        // Always clip children to the rounded frame outline; without this a
        // square child surface can paint over the frame corners.
        mainView.root.clipToOutline = true
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        ScreenNames.enabled = PreferenceManager.getDefaultSharedPreferences(this).getBoolean(ScreenNames.PREF_KEY, ScreenNames.DEFAULT_ON)
        S9DiffLexicon.refresh(this)
        super.onStartInputView(editorInfo, restarting)
        FreezeWatchdog.onImeInputViewShown(true)
        // 画面の文脈（ユーザー補助）はキーボードが出ている間、いま入力しているアプリだけ読む。パスワード・学習しない欄では読まない。
        ScreenContextStore.onKeyboardShown(
            if (screenContextAllowed()) (editorInfo ?: currentInputEditorInfo)?.packageName?.toString().orEmpty() else ""
        )
        // S9 の初回 open を最初の印の待ちに乗せない（短い読みの p95 対策）。
        com.kazumaproject.markdownhelperkeyboard.s9.S9Engine.prewarm(this)
        // 入力欄の前後を最初のキーより前に読む（2026-11-15: 別のキーボードで 中野 と打ってから切り替えて なかの → 中の。
        // 前後の記録が変換（ラティス）の後だったので、その入力の最初の変換と、速く打ったときの最後の変換に文脈が無かった）
        scheduleCleanEditorCapture()
        flickInputPreviewCoordinator.cancel(restore = true)
        // The input view can restart without onStartInput() after returning from settings.
        // Re-read preferences that may change while the existing input session is retained.
        syncRuntimeInputPreferences()
        syncCustomKeyboardSuggestionPreference()
        syncNgramDictionaryPreferences()
        syncLatticeLmCost()
        // 設定画面の「学習をすべて削除」の印はキーボードを出すときに見る（確定ごとにメインで見ない、h1213 N7）
        if (!USER_HISTORY_CLEAR_CHECK_PER_COMMIT) {
            val dir = filesDir
            ioScope.launch { runCatching { UserHistoryStage.consumeClearRequest(dir) } }
        }
        isInputViewActive = true
        // A hidden input view must not carry the previous candidate-display phase into
        // the next render. The editor can restart the view without onStartInput().
        shortcutToolbarHiddenForCandidates = false
        collapseShortcutEntryExpansion()
        shortcutInputBehaviorOverride = null
        dismissKeyboardSelectionPopups()
        addUserDictionaryPopup?.dismiss()
        mainLayoutBinding?.let { mainView ->
            rebindMainKeyboardInputListeners(mainView)
            scheduleMainKeyboardInputListenerRebind(mainView)
        }
        _keyboardSymbolViewState.update { SymbolKeyboardState() }
        _selectMode.update { false }
        _cursorMoveMode.update { false }
        setSuggestionAdapterSuggestionsOnMain(emptyList())
        val candidateTextSize = appPreference.candidate_letter_size ?: 14.0f
        suggestionAdapter?.setCandidateTextSize(candidateTextSize)
        suggestionAdapterFull?.setCandidateTextSize(candidateTextSize)
        suggestionClickNum = 0
        setCurrentInputType(editorInfo)
        if (currentInputType !in passwordTypes && currentInputType !in numberTypes) prefetchRerankTables()
        suggestionAdapter?.setClipboardDescriptionTextVisibility(
            !(clipboardPreviewTapToDelete ?: false)
        )
        val isNumberInputType = currentInputType in numberTypes

        updateClipboardPreview()

        suppressSuggestions = if (showCandidateInPasswordPreference == true) {
            currentInputType.isPassword()
        } else {
            false
        }

        val splitSelected = false
        if (currentInputType in passwordTypesWithOutNumber) {
            Timber.d("current input type in OnStartView passwordTypesWithOutNumber else: [$currentInputType] [$restarting]")
            setCurrentInputModeForSession(InputMode.ModeEnglish)
        } else if (isNumberInputType) {
            Timber.d("current input type in OnStartView number: [$currentInputType] [$restarting]")
            showNumberKeyboardForCurrentInputType()
        } else {
            Timber.d("current input type in OnStartView not password: [$currentInputType] [$restarting]")
            resetKeyboard()
        }

        mainLayoutBinding?.let { mainView ->
            setKeyboardSizeSwitchKeyboard(mainView)
            mainView.apply {
                applyNormalKeyboardChrome(mainView)
                applyKeyboardBackgroundIfNeeded(mainView)

                suggestionRecyclerView.isVisible = true
                suggestionVisibility.isVisible = false
                val defaultLetterSize = when (currentInputModeForSession) {
                    InputMode.ModeJapanese -> 17f
                    InputMode.ModeEnglish -> 12f
                    InputMode.ModeNumber -> 16f
                    else -> 17f
                }
                if (tenkeyShowIMEButtonPreference == true) {
                } else {
                }


                setTabsToTabLayout(mainView)

                refreshSuggestionProgressVisibility()

                applyCurrentFlickGuidePreference(customLayoutDefault)
                customLayoutDefault.setFlickGuideTextSizeSp(
                    (flickGuideTextSizeSpPreference ?: 9).coerceIn(6, 16).toFloat()
                )
                customLayoutDefault.setFlickGuideMaxCodePoints(
                    (flickGuideMaxCharactersPreference ?: 1).coerceIn(1, 4)
                )
                suggestionRecyclerView.adapter = suggestionAdapter
                candidatesRowView.adapter = suggestionAdapterFull
                refreshCandidateStripContent(candidatesShown = false)
                refreshZeroQuerySuccessors()
            }
            setMainSuggestionColumn(mainView)
        }
        updateIncognitoModeState(editorInfo)
        anchorActiveSuggestionStripStartIfLeadingContentExpected()
        refreshBaselineInputBehaviorForCurrentKeyboard("start input keyboard layout settled")
    }

    override fun onWindowShown() {
        super.onWindowShown()
        window.window?.decorView?.post {
        }
    }

    override fun onFinishInput() {
        // 待ちのまま欄を離れる: 前の欄にかなのまま残さない（来ていれば最終 1 位、無ければラティスの 1 位）
        if (composingGate.isWaiting(inputString.value)) flushComposingGateBeforeCommit()
        // 未確定のまま欄を離れた文も学習・教師へ（送信・別欄へ移動）。
        learnVisibleComposingAsAccepted("finish_input")
        dismissKeyboardSelectionPopups()
        modeSwitchAwaitingCursorPosition = false
        dismissJob?.cancel()
        forwardDeleteCoordinator.cancel()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // 入力そのものが終わる場合だけ未確定文を学習・教師へ流す
        // （キーボードを隠しただけなら戻って直せるので流さない）。
        if (finishingInput) learnVisibleComposingAsAccepted("finish_input_view")
        FreezeWatchdog.onImeInputViewShown(false)
        ScreenContextStore.onKeyboardHidden()
        dismissKeyboardSelectionPopups()
        modeSwitchAwaitingCursorPosition = false
        dismissJob?.cancel()
        imeSwitchPopupWindow?.dismiss()
        forwardDeleteCoordinator.cancel()
        flickInputPreviewCoordinator.cancel(restore = false)
        candidateRequestTracker.invalidate()
        candidateRefreshCoordinator.invalidate()
        zeroQuerySuccessorRequestId.incrementAndGet()
        zeroQuerySuccessorJob?.cancel()
        zeroQuerySuccessorCandidates = emptyList()
        zeroQuerySuccessorLeftContext = ""
        // Hark案D: 提示は消す（キーボードを隠しただけでは却下に数えない）。
        fullTextCheckJob?.cancel()
        clearFullTextShown(countRejected = false)
        if (finishingInput) fullTextTracker.clear()
        defaultInputFinalizeJob?.cancel()
        defaultInputFinalizeJob = null
        super.onFinishInputView(finishingInput)
        flushUserHistory()
        Timber.d("onUpdate onFinishInputView")
        stopAllOngoingKeyLongPresses()
        disableKeyboardLayoutEditMode()
        persistCurrentCustomKeyboardInputModeIfEnabled()
        isInputViewActive = false
        stopVoiceInput()
        collapseShortcutEntryExpansion()
        shortcutToolbarHiddenForCandidates = false
    }

    override fun onWindowHidden() {
        cancelS9Marks()
        S9Engine.release()
        dismissKeyboardSelectionPopups()
        imeSwitchPopupWindow?.dismiss()
        flickInputPreviewCoordinator.cancel(restore = true)
        super.onWindowHidden()
    }

    /**
     * 並べ替えだけで使う表（dep_cue・topic_vec・disc_rerank、約 17.6 MB）は、メモリが本当に足りないとき
     * （RUNNING_CRITICAL / COMPLETE）だけ手放す。BACKGROUND/MODERATE/RUNNING_LOW は IME によく来るので残す。
     * 次の並べ替えの前に読み直す（lean-1211）。
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            releaseRerankTables()
        }
    }

    override fun onDestroy() {
        learnVisibleComposingAsAccepted("destroy")
        flushUserHistory()
        FreezeWatchdog.onImeDestroyed()
        ContextLexicon.provider = null
        ScreenContextStore.clear()
        dismissKeyboardSelectionPopups()
        unregisterCrossWindowBlurListener()
        flickInputPreviewCoordinator.cancel(restore = false)
        resetEditorSelectionSnapshot()
        Timber.d("onUpdate onDestroy")
        if (runtimeInputPreferenceListenerRegistered) {
            runtimeInputSharedPreferences.unregisterOnSharedPreferenceChangeListener(
                runtimeInputPreferenceListener
            )
            runtimeInputPreferenceListenerRegistered = false
        }
        updateKeyboardSelectionPopupBackInvokedCallback(registered = false)
        stopAllOngoingKeyLongPresses()
        disableKeyboardLayoutEditMode(updateSurface = false)
        collapseShortcutEntryExpansion()
        isInputViewActive = false
        super.onDestroy()
        mainLayoutBinding?.apply {
            keyboardSymbolView.release()
        }
        kanaKanjiEngineActivationJob?.cancel()
        suggestionAdapter?.release()
        suggestionAdapter = null
        necookeyRerankJob?.cancel()
        necookeyRerankJob = null
        necookeyRerankJobKey = null
        necookeyRerankJobInput = null
        necookeyPredictionAdapter?.release()
        necookeyPredictionAdapter = null
        shortcutAdapter = null
        suggestionAdapterFull = null
        keyboardLayoutEditController = null
        dismissJob = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        clearSymbols()
        keyboardSelectionPopupWindow = null
        clipboardManager.removePrimaryClipChangedListener(clipboardListener)
        filteredCandidateList = null
        if (::kanaKanjiEngine.isInitialized) {
            if (mozcUTPersonName == true) kanaKanjiEngine.releasePersonNamesDictionary()
            if (mozcUTPlaces == true) kanaKanjiEngine.releasePlacesDictionary()
            if (mozcUTWiki == true) kanaKanjiEngine.releaseWikiDictionary()
            if (mozcUTNeologd == true) kanaKanjiEngine.releaseNeologdDictionary()
            if (mozcUTWeb == true) kanaKanjiEngine.releaseWebDictionary()
            if (kanaKanjiEngine.isSystemUserDictionaryInitialized()) {
                kanaKanjiEngine.releaseSystemUserDictionary()
            }
        }
        isFlickOnlyMode = null
        delayTime = null
        isLearnDictionaryMode = null
        incognitoModeDetectionPreference = true
        showLearnedCandidatesInIncognitoPreference = true
        isUserDictionaryEnable = null
        suppressHentaiganaCandidates = false
        hankakuPreference = null
        isLiveConversionEnable = null
        nBest = null
        conversionBeamWidth = 20
        predictionConfig = PredictionConfig()
        lastCandidate = null
        flickSensitivityPreferenceValue = null
        flickThresholdShapePreferenceValue = FlickThresholdShape.Radial
        longPressTimeoutPreferenceValue = null
        defaultEmojiSkinTonePreference = EmojiSkinToneSupport.DEFAULT_SKIN_TONE
        tenkeyShowIMEButtonPreference = null
        qwertyEnableZenkakuSpacePreference = null
        qwertyRomajiHankakuNumberPreference = null
        qwertyRomajiHankakuSymbolPreference = null
        shortcutTollbarVisibility = null
        shortcutToolbarIntegratedInSuggestion = null
        shortcutToolbarHeightDp = AppPreference.SHORTCUT_TOOLBAR_HEIGHT_DEFAULT_DP
        shortcutToolbarIconSizeDp = AppPreference.SHORTCUT_TOOLBAR_ICON_SIZE_DEFAULT_DP
        shortcutToolbarHiddenForCandidates = false
        clipboardPreviewVisibility = null
        clipboardPreviewTapToDelete = null
        isDeleteLeftFlickPreference = null
        isDeleteUpFlickPreference = null
        isDeleteDownFlickPreference = null
        showCandidateInPasswordPreference = null
        tenkeyHeightPreferenceValue = null
        tenkeyWidthPreferenceValue = null
        candidateViewHeightPreferenceValue = null
        candidateViewHeightEmptyPreferenceValue = null
        tenkeyPositionPreferenceValue = null
        tenkeyBottomMarginPreferenceValue = null

        tenkeyStartMarginPreferenceValue = null
        tenkeyEndMarginPreferenceValue = null

        tenkeyLandScapeStartMarginPreferenceValue = null
        tenkeyLandScapeEndMarginPreferenceValue = null

        enableShowLastShownKeyboardInRestart = null
        lastSavedKeyboardPosition = null

        tenkeyHeightLandScapePreferenceValue = null
        tenkeyWidthLandScapePreferenceValue = null
        candidateViewLandScapeHeightPreferenceValue = null
        candidateViewLandScapeHeightEmptyPreferenceValue = null
        tenkeyLandScapePositionPreferenceValue = null
        tenkeyLandScapeBottomMarginPreferenceValue = null



        keyboardThemeMode = null
        customThemeBgColor = null
        customThemeKeyColor = null
        customThemeSpecialKeyColor = null
        customThemeKeyTextColor = null
        customThemeSpecialKeyTextColor = null
        customThemeCandidateTextColor = null
        customThemeCandidateItemBgColor = null
        customThemeCandidateItemPressedBgColor = null
        customThemeCandidateEmptyPopupBgColor = null
        customThemeCandidateEmptyPopupTextColor = null
        customThemeShortcutIconColor = null

        mozcUTPersonName = null
        romajiConverter = null
        mozcUTPlaces = null
        mozcUTWiki = null
        mozcUTNeologd = null
        mozcUTWeb = null
        candidateColumns = null
        candidateColumnsLandscape = null
        candidateViewHeight = null
        candidateTabVisibility = null
        isTablet = null
        isNgWordEnable = null
        deleteKeyHighLight = null
        customKeyboardSuggestionPreference = null
        customKeymapGuidePreference = false
        flickGuideTextSizeSpPreference = null
        flickGuideMaxCharactersPreference = null
        symbolKeyboardFirstItem = null
        userDictionaryPrefixMatchNumber = null
        tenkeyUseThreeStateKeyboard = true
        tenkeyNumberSymbolKeyGapDp = 4
        isKeyboardRounded = null
        reconversionEnabledPreference = false
        bunsetsuPositionList = null
        bunsetsuSplitPatterns = emptyList()
        bunsetsuConversionSession = null
        pendingReconversionEntry = null
        bunsetsuReconversionDraft = null
        preserveBunsetsuReconversionDraftOnNextProcessInput = false
        isRestoringReconversionInput = false

        liquidGlassThemePreference = null
        liquidGlassBlurRadiousPreference = null
        liquidGlassKeyBlurRadiousPreference = null
        customKeyBorderEnablePreference = null
        customKeyBorderEnableColor = null

        customComposingTextPreference = null
        inputCompositionBackgroundColor = null
        inputCompositionTextColor = null
        inputCompositionAfterBackgroundColor = null
        inputConversionBackgroundColor = null
        inputConversionTextColor = null


        conversionCandidatesRomajiEnablePreference = null
        learnFirstCandidateDictionaryPreference = null
        learnDictionaryAllowMixedSymbolsNumbersPreference = true
        enablePredictionSearchLearnDictionaryPreference = null
        learnPredictionPreference = null
        userDictionaryPredictionCandidateLimit = 4
        learnDictionaryPredictionCandidateLimit = 4
        customKeyBorderWidth = null


        actionInDestroy()
        speechRecognizer?.destroy()
        speechRecognizer = null
        System.gc()
    }

    override fun onComputeInsets(outInsets: Insets?) {
        super.onComputeInsets(outInsets)
        // 浮いた候補帯のときも同じく、見えている子（キーボードのルートと帯）だけを触れる領域にし、帯の上端を内容の上端にする
        // （帯の余白・狭いキーボードの横の透明な所は下のアプリに通す）
        val floatingBandShown = floatingBandView?.let { it.parent === keyboardContainer } == true
        if ((dockedCandidateContainerActive || floatingBandShown) && !isFullscreenMode && outInsets != null) {
            val container = keyboardContainer ?: return
            applyDockedCandidateInsets(
                container,
                false, // 候補欄の高さ固定（高さ安定）は 2026-10-30 に設定ごと削除＝常にオフ
                outInsets
            )
        }
    }

    private fun registerCrossWindowBlurListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || crossWindowBlurListenerRegistered) {
            return
        }

        val manager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        imeWindowManager = manager
        crossWindowBlurEnabled = runCatching {
            manager.isCrossWindowBlurEnabled
        }.getOrDefault(false)

        runCatching {
            manager.addCrossWindowBlurEnabledListener(
                ContextCompat.getMainExecutor(this),
                crossWindowBlurEnabledListener,
            )
            crossWindowBlurListenerRegistered = true
        }.onFailure { throwable ->
            Timber.w(throwable, "Unable to observe cross-window blur state")
            crossWindowBlurEnabled = false
        }
    }

    private fun unregisterCrossWindowBlurListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !crossWindowBlurListenerRegistered) {
            return
        }

        runCatching {
            imeWindowManager?.removeCrossWindowBlurEnabledListener(
                crossWindowBlurEnabledListener
            )
        }.onFailure { throwable ->
            Timber.w(throwable, "Unable to remove cross-window blur listener")
        }
        crossWindowBlurListenerRegistered = false
        imeWindowManager = null
    }

    private fun currentImeGlassRenderDecision(): ImeGlassRenderDecision {
        return ImeGlassRenderPolicy.resolve(
            sdkInt = Build.VERSION.SDK_INT,
            glassEnabled = liquidGlassThemePreference == true,
            floatingMode = false,
            physicalKeyboardEnabled = false,
            hardwareKeyboardConnected = false,
            crossWindowBlurEnabled = crossWindowBlurEnabled,
        )
    }

    private fun applyImeGlassSurfaceAlpha(
        mainView: MainLayoutBinding,
        decision: ImeGlassRenderDecision = currentImeGlassRenderDecision(),
    ) {
        if (liquidGlassThemePreference != true) return

        val rootAlpha = when (decision.mode) {
            ImeGlassRenderMode.SYSTEM_BLUR -> liquidGlassBlurRadiousPreference ?: 220
            ImeGlassRenderMode.OPAQUE_BACKDROP,
            ImeGlassRenderMode.NO_BLUR,
                -> 255
        }
        mainView.root.setDrawableAlpha(rootAlpha)
        mainView.suggestionViewParent.setDrawableAlpha(0)
        mainView.candidateTabLayout.setDrawableAlpha(0)
        mainView.candidatesRowView.setDrawableAlpha(0)
    }

    private fun updateImeWindowBlurForCurrentMode(targetWindow: Window? = window.window) {
        val decision = currentImeGlassRenderDecision()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            targetWindow?.setBackgroundBlurRadius(decision.windowBlurRadius)
        }

        mainLayoutBinding?.let { mainView ->
            applyImeGlassSurfaceAlpha(mainView, decision)
        }
    }

    override fun onConfigureWindow(win: Window?, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        updateImeWindowBlurForCurrentMode(win)
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo?) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        dismissKeyboardSelectionPopups()
        dictionaryConfigurationChanging = true
        try {
            super.onConfigurationChanged(newConfig)
        } finally {
            dictionaryConfigurationChanging = false
        }
        collapseShortcutEntryExpansion()
        when (newConfig.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> {
                finishComposingText()
                setComposingText("", 0)
                Timber.d("onConfigurationChanged: ORIENTATION_PORTRAIT")
            }

            Configuration.ORIENTATION_LANDSCAPE -> {
                finishComposingText()
                setComposingText("", 0)
                Timber.d("onConfigurationChanged: ORIENTATION_LANDSCAPE")
            }

            Configuration.ORIENTATION_UNDEFINED -> {
                finishComposingText()
                setComposingText("", 0)
                Timber.d("onConfigurationChanged: ORIENTATION_UNDEFINED")
            }

            else -> {
                finishComposingText()
                setComposingText("", 0)
                Timber.d("onConfigurationChanged: else")
            }
        }

        val newNightMode = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK

        if (newNightMode != currentNightMode) {
            setupKeyboardView()
            currentNightMode = newNightMode
        }

        lastKeyboardLayoutRootView = null
        lastKeyboardLayoutOrientation = null
        refreshKeyboardForCurrentOrientation()
        mainLayoutBinding?.let { mainView ->
            rebindMainKeyboardInputListeners(mainView)
            scheduleMainKeyboardInputListenerRebind(mainView)
            mainView.root.post {
                if (mainLayoutBinding?.root === mainView.root) {
                    lastKeyboardLayoutRootView = null
                    lastKeyboardLayoutOrientation = null
                    updateKeyboardLayout(mainView)
                    renderCurrentKeyboardStateOnActiveSurface()
                    rebindMainKeyboardInputListeners(mainView)
                }
            }
        }

    }

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }


    // necookey never uses the fullscreen (extract) editor; the setting was removed in S3.
    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun canShowPopupWindow(anchorView: View?): Boolean {
        if (!isInputViewActive) return false
        if (anchorView == null) return false
        if (!anchorView.isAttachedToWindow) return false
        if (anchorView.windowToken == null) return false
        return true
    }

    private fun resolveShowListPopupAnchor(mainView: MainLayoutBinding): View? {
        return requireActiveKeyboardSurface()?.rootView ?: mainView.root

        val mainRoot = mainLayoutBinding?.root
        if (mainRoot?.isAttachedToWindow == true && mainRoot.windowToken != null) {
            return mainRoot
        }

        val decorView = window.window?.decorView
        if (decorView?.isAttachedToWindow == true && decorView.windowToken != null) {
            return decorView
        }

        return null
    }

    private fun showPopupWindowSafely(
        popupWindow: PopupWindow,
        anchorView: View?,
        gravity: Int,
        x: Int,
        y: Int,
        source: String
    ): Boolean {
        if (!canShowPopupWindow(anchorView)) {
            Timber.w("$source: Skip showAtLocation because anchor is not attached.")
            return false
        }
        return runCatching {
            popupWindow.showAtLocation(anchorView, gravity, x, y)
            true
        }.onFailure { throwable ->
            Timber.w(throwable, "$source: showAtLocation failed")
        }.getOrDefault(false)
    }

    private fun canUpdatePopupWindow(popupWindow: PopupWindow?): Boolean {
        if (popupWindow == null) return false
        if (!popupWindow.isShowing) return false
        if (popupWindow.contentView?.isAttachedToWindow != true) return false
        return true
    }

    private fun updatePopupWindowPositionSafely(
        popupWindow: PopupWindow?,
        x: Int,
        y: Int,
    ) {
        if (!canUpdatePopupWindow(popupWindow)) return

        runCatching {
            popupWindow?.update(x, y, -1, -1)
        }.onFailure { throwable ->
            Timber.w(throwable, "PopupWindow position update failed")
        }
    }

    private fun updateComposingText(text: String) {
        // 途中経過の表示用（変換中のようなイメージ）
        setComposingText(text, 1)
    }

    private fun commitRecognizedText(text: String) {
        // 確定時：composing を消してから確定文字列を commit
        currentInputConnection?.apply {
            finishComposingText()
            commitText(text, 1)
        }
    }

    private fun startVoiceInput(
        mainView: MainLayoutBinding
    ) {
        Timber.d("startVoiceInput: [$isListening] [$speechRecognizer]")
        setSuggestionProgressVisible(
            reason = SuggestionProgressReason.VoiceInput,
            visible = false
        )
        if (isListening) return
        if (speechRecognizer == null) return

        val languageValue: String = when {
            false -> {
                if (currentInputModeForSession == InputMode.ModeEnglish) "en-CA" else "ja-JP"
            }
            false -> {
                "en-CA"
            }

            false -> {
                if (currentQwertyRomajiModeForSession) {
                    "ja-JP"
                } else {
                    "en-CA"
                }
            }

            else -> {
                when (currentInputModeForSession) {
                    InputMode.ModeJapanese -> "ja-JP"
                    InputMode.ModeEnglish -> "en-CA"
                    InputMode.ModeNumber -> "ja-JP"
                }
            }
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            // 日本語固定にしたければ "ja-JP"
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageValue)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }

        try {
            speechRecognizer?.startListening(intent)
            isListening = true
        } catch (e: SecurityException) {
            // RECORD_AUDIO が許可されていないなど
            isListening = false
        }
    }

    private fun stopVoiceInput() {
        if (!isListening) return
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        } finally {
            isListening = false
        }
    }

    private fun applySymbolKeyboardAppearance() {
        mainLayoutBinding?.keyboardSymbolView?.let { view ->
            if (keyboardThemeMode == "custom") {
                val palette = KeyboardSkinRegistry.find(keyboardSkinId)?.palette
                val keyColor = customThemeKeyColor ?: NormalKeyColors.BACKGROUND
                view.setKeyboardTheme(
                    skinId = keyboardSkinId,
                    backgroundColor = palette?.background ?: manipulateColor(keyColor, 1.2f),
                    iconColor = palette?.specialText ?: customThemeKeyTextColor ?: NormalKeyColors.TEXT,
                    selectedIconColor = palette?.selectionText
                        ?: manipulateColor(customThemeKeyTextColor ?: NormalKeyColors.TEXT, 0.6f),
                    keyBackgroundColor = palette?.specialKey ?: keyColor,
                    liquidGlassEnable = liquidGlassThemePreference ?: false,
                )
            } else {
                view.restoreDefaultKeyboardTheme()
            }
        }
    }

    private data class CandidateTabDefaultColors(
        val text: android.content.res.ColorStateList?,
        val indicator: Int,
    )

    private val candidateTabDefaultColors = java.util.WeakHashMap<TabLayout, CandidateTabDefaultColors>()

    private fun applyCandidateTabAppearance(tab: TabLayout) {
        val original = candidateTabDefaultColors.getOrPut(tab) {
            // Capture the inflated theme before applying any skin. The XML has no tab overrides.
            val attributes = tab.context.obtainStyledAttributes(
                null, intArrayOf(com.google.android.material.R.attr.tabIndicatorColor),
                com.google.android.material.R.attr.tabStyle,
                com.google.android.material.R.style.Widget_Design_TabLayout,
            )
            try {
                CandidateTabDefaultColors(tab.tabTextColors, attributes.getColor(0, Color.TRANSPARENT))
            } finally {
                attributes.recycle()
            }
        }
        val palette = KeyboardSkinRegistry.find(keyboardSkinId)?.palette
        if (palette != null) {
            if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) {
                com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.applyTabs(tab)
            } else {
                com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.restoreTabs(tab)
                tab.setTabTextColors(palette.text, palette.selection)
                tab.setSelectedTabIndicatorColor(palette.selection)
            }
        } else if (keyboardThemeMode == "custom") {
            com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.restoreTabs(tab)
            tab.setTabTextColors(customThemeKeyTextColor ?: NormalKeyColors.TEXT,
                customThemeKeyTextColor ?: NormalKeyColors.TEXT)
            tab.setSelectedTabIndicatorColor(customThemeKeyTextColor ?: NormalKeyColors.TEXT)
        } else {
            com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.restoreTabs(tab)
            tab.setTabTextColors(original.text)
            tab.setSelectedTabIndicatorColor(original.indicator)
        }
    }

    /** Reapply appearance to reused candidate surfaces at every input session, not only inflation. */
    private fun applyCandidateAppearance() {
        mainLayoutBinding?.let {
            applyCandidateExpandedSurfaceBackground(
                it.candidatesRowView,
                transparentWithLiquidGlass = true,
            )
        }
        mainLayoutBinding?.candidateTabLayout?.let(::applyCandidateTabAppearance)
        val skin = KeyboardSkinRegistry.find(keyboardSkinId)
        val skinColors = skin?.let { resolveCandidatePanelColors() }
        val classic = keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC
        val custom = keyboardThemeMode == "custom" && skin == null
        listOfNotNull(suggestionAdapter, suggestionAdapterFull).forEach { adapter ->
            adapter.setCandidateTextColor(skinColors?.text ?: if (custom) customThemeCandidateTextColor ?: NormalKeyColors.TEXT else null)
            adapter.setCandidateItemColors(
                if (classic) Color.TRANSPARENT
                else skin?.palette?.background ?: if (custom) customThemeCandidateItemBgColor ?: Color.TRANSPARENT else null,
                skinColors?.pressed ?: if (custom) customThemeCandidateItemPressedBgColor
                    ?: NormalKeyColors.PRESSED else null,
                if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) 0f else 16f,
            )
            adapter.setCandidateDividerColor(
                if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC)
                    com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.dividerColor
                else null,
                verticalMarginDp = if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC)
                    com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome.candidateDividerVerticalInsetDp
                else null,
            )
        }
        val defaultButtonTint = ContextCompat.getColorStateList(
            this, com.kazumaproject.core.R.color.keyboard_icon_color
        )
        listOfNotNull(
            mainLayoutBinding?.let { it.suggestionVisibility to it.candidatesRowView },
        ).forEach { (button, expandedCandidates) ->
            button.isSelected = expandedCandidates.visibility == View.VISIBLE
            button.backgroundTintList = null
            if (classic) {
                val chrome = com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome
                button.background = chrome.expandButtonBackground(button.resources)
                button.imageTintList = chrome.expandButtonTint()
                button.clearColorFilter()
            } else if (skin != null) {
                button.background = createKeyBackgroundDrawable(
                    baseColor = skin.palette.specialKey,
                    pressedColor = skin.palette.pressed,
                    density = button.resources.displayMetrics.density,
                )
                button.imageTintList = skinColors?.let {
                    android.content.res.ColorStateList.valueOf(it.icon)
                } ?: defaultButtonTint
                button.clearColorFilter()
            } else if (custom) {
                val base = customThemeSpecialKeyColor ?: SpecialKeyColors.BACKGROUND
                button.background = createKeyBackgroundDrawable(
                    baseColor = base,
                    pressedColor = manipulateColor(base, 1.2f),
                    density = button.resources.displayMetrics.density,
                )
                button.imageTintList = android.content.res.ColorStateList.valueOf(
                    customThemeSpecialKeyTextColor ?: SpecialKeyColors.TEXT
                )
                button.clearColorFilter()
            } else {
                // Same surface as every key: #2E2E2E, pressed #454545, white.
                button.background = createKeyBackgroundDrawable(
                    baseColor = NormalKeyColors.BACKGROUND,
                    pressedColor = NormalKeyColors.PRESSED,
                    density = button.resources.displayMetrics.density,
                )
                button.imageTintList =
                    android.content.res.ColorStateList.valueOf(NormalKeyColors.TEXT)
                button.clearColorFilter()
            }
        }
        mainLayoutBinding?.necookeyKanaButton?.let { kana ->
            kana.backgroundTintList = null
            kana.stateListAnimator = null
            when {
                classic -> {
                    val chrome = com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome
                    kana.background = chrome.expandButtonBackground(kana.resources)
                    kana.setTextColor(chrome.textColor)
                }
                skin != null -> {
                    kana.background = createKeyBackgroundDrawable(
                        baseColor = skin.palette.specialKey,
                        pressedColor = skin.palette.pressed,
                        density = kana.resources.displayMetrics.density,
                    )
                    kana.setTextColor(skin.palette.specialText)
                }
                custom -> {
                    val base = customThemeSpecialKeyColor ?: SpecialKeyColors.BACKGROUND
                    kana.background = createKeyBackgroundDrawable(
                        baseColor = base,
                        pressedColor = manipulateColor(base, 1.2f),
                        density = kana.resources.displayMetrics.density,
                    )
                    kana.setTextColor(customThemeSpecialKeyTextColor ?: SpecialKeyColors.TEXT)
                }
                else -> {
                    kana.background = createKeyBackgroundDrawable(
                        baseColor = NormalKeyColors.BACKGROUND,
                        pressedColor = NormalKeyColors.PRESSED,
                        density = kana.resources.displayMetrics.density,
                    )
                    kana.setTextColor(NormalKeyColors.TEXT)
                }
            }
        }
        val shortcutColor = resolveCandidateShortcutIconColor()
        shortcutAdapter?.setIconColor(shortcutColor)
        listOfNotNull(suggestionAdapter, suggestionAdapterFull).forEach { it.setShortcutIconColor(shortcutColor) }
        applyCandidateEmptyPopupThemeToAdapters()
        Unit
    }

    private fun resolveCandidateShortcutIconColor(): Int? =
        if (KeyboardSkinRegistry.find(keyboardSkinId) != null) resolveCandidatePanelColors().icon
        else if (keyboardThemeMode == "custom") customThemeShortcutIconColor ?: NormalKeyColors.TEXT
        else null

    private fun applyCandidateEmptyPopupThemeToAdapters() {
        val adapters = listOfNotNull(suggestionAdapter, suggestionAdapterFull)
        KeyboardSkinRegistry.find(keyboardSkinId)?.let { skin ->
            val colors = resolveCandidatePanelColors()
            adapters.forEach { it.setCandidateEmptyPopupColors(skin.palette.key, colors.icon) }
            return
        }
        if (keyboardThemeMode != "custom") {
            adapters.forEach { adapter ->
                adapter.clearCandidateEmptyPopupColors()
            }
            return
        }

        val colors = resolveCandidateEmptyPopupThemeColors(
            popupBackgroundColor = customThemeCandidateEmptyPopupBgColor,
            popupTextColor = customThemeCandidateEmptyPopupTextColor,
            specialKeyColor = customThemeSpecialKeyColor,
            specialKeyTextColor = customThemeSpecialKeyTextColor,
            defaultBackgroundColor = Color.WHITE,
            defaultTextColor = Color.BLACK,
        )
        adapters.forEach { adapter ->
            adapter.setCandidateEmptyPopupColors(
                backgroundColor = colors.backgroundColor,
                textColor = colors.textColor,
            )
        }
    }

    private fun setupKeyboardView() {
        Timber.d("setupKeyboardView: Called")
        val isDynamicColorsEnable = DynamicColors.isDynamicColorAvailable()
        // 既定テーマはダーク固定: 端末がライトでも夜間構成の Context で
        // inflate し、values-night の色と Material のダーク属性を使わせる。
        // custom の保存色と着せ替えスキンは従来どおり端末構成のまま
        // （スキン下の保存テーマも、戻ったときにそのまま復元できる）。
        val useDarkOnlyContext = appPreference.theme_mode != "custom" &&
            appPreference.keyboardSkin == KeyboardSkinId.DEFAULT
        val ctx = if (useDarkOnlyContext) {
            val nightConfiguration = Configuration(resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    Configuration.UI_MODE_NIGHT_YES
            }
            ContextThemeWrapper(
                createConfigurationContext(nightConfiguration),
                R.style.Theme_MarkdownKeyboard
            )
        } else if (appPreference.theme_mode == "custom" &&
            appPreference.keyboardSkin == KeyboardSkinId.DEFAULT
        ) {
            ContextThemeWrapper(this, R.style.Theme_MarkdownKeyboard)
        } else if (isDynamicColorsEnable) {
            val seedColor = appPreference.seedColor
            if (seedColor == 0x00000000) {
                DynamicColors.wrapContextIfAvailable(this, R.style.Theme_MarkdownKeyboard)
            } else {
                val baseThemedContext =
                    ContextThemeWrapper(this, R.style.Theme_MarkdownKeyboard)
                val options =
                    DynamicColorsOptions.Builder().setContentBasedSource(seedColor).build()
                DynamicColors.wrapContextIfAvailable(baseThemedContext, options)
            }
        } else {
            ContextThemeWrapper(this, R.style.Theme_MarkdownKeyboard)
        }

        mainLayoutBinding = MainLayoutBinding.inflate(LayoutInflater.from(ctx)).also { binding ->
            binding.root.fallbackTouchTargetProvider = {
                binding.customLayoutDefault.takeIf { it.isAttachedToWindow && it.isShown }
            }
        }


        keyboardContainer?.let { container ->
            container.removeAllViews()
            mainLayoutBinding?.root?.let { newRootView ->
                container.addView(newRootView)
                mainLayoutBinding?.let { mainView ->
                    when (keyboardThemeMode) {
                        "dark" -> {
                            if (isDynamicColorsEnable) {
                                mainView.apply {
                                    root.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                    suggestionViewParent.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                    suggestionVisibility.setBackgroundResource(com.kazumaproject.core.R.drawable.recyclerview_size_button_bg_material)
                                    candidateTabLayout.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                }
                            }
                        }

                        "custom" -> {
                            mainView.apply {
                                root.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                suggestionViewParent.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                suggestionVisibility.setBackgroundResource(com.kazumaproject.core.R.drawable.recyclerview_size_button_bg_material)
                                candidateTabLayout.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                root.setDrawableSolidColor(customThemeBgColor ?: KeyboardColors.BACKGROUND)
                                suggestionViewParent.setDrawableSolidColor(
                                    customThemeBgColor ?: KeyboardColors.BACKGROUND
                                )
                                suggestionVisibility.setDrawableSolidColor(
                                    customThemeSpecialKeyColor ?: SpecialKeyColors.BACKGROUND
                                )
                                candidateTabLayout.setLayerTypeSolidColor(
                                    customThemeBgColor ?: KeyboardColors.BACKGROUND
                                )

                                suggestionVisibility.setColorFilter(
                                    customThemeSpecialKeyTextColor ?: SpecialKeyColors.TEXT
                                )
                            }
                        }

                        else -> {
                            if (isDynamicColorsEnable) {
                                mainView.apply {
                                    root.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                    suggestionViewParent.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                    suggestionVisibility.setBackgroundResource(com.kazumaproject.core.R.drawable.recyclerview_size_button_bg_material)
                                    candidateTabLayout.setBackgroundResource(com.kazumaproject.core.R.drawable.keyboard_root_material)
                                }
                            }
                        }
                    }
                    // The physical-keyboard candidate popup is rendered in a separate
                    // PopupWindow, so it does not inherit the candidate-strip TextView color.
                    applyCandidateAppearance()
                    applySymbolKeyboardAppearance()
                    applyNormalKeyboardChrome(mainView)
                    applyKeyboardBackgroundIfNeeded(mainView)
                    ViewCompat.setOnApplyWindowInsetsListener(mainView.root) { _, windowInsets ->
                        val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())

                        val normalizedBottomInset = if (supportsNavbarExtension) {
                            insets.bottom
                        } else {
                            0
                        }
                        val updated = systemBottomInset != normalizedBottomInset
                        systemBottomInset = normalizedBottomInset

                        if (updated) {
                            mainLayoutBinding?.let { mainView ->
                                updateKeyboardLayout(mainView)
                            }
                        }

                        windowInsets
                    }
                    setCandidateTabLayout(mainView)
                    setSuggestionRecyclerView(
                        mainView, FlexboxLayoutManager(applicationContext).apply {
                            flexDirection = FlexDirection.ROW
                            justifyContent = JustifyContent.FLEX_START
                        })
                    setShortCutAdapter(mainView)
                    setSymbolKeyboard(mainView)
                    rebindMainKeyboardInputListeners(mainView)
                    hideAllKeyboards()
                    setKeyboardSizeSwitchKeyboard(mainView)
                    updateClipboardPreview()
                    mainView.suggestionRecyclerView.isVisible = suggestionViewStatus.value
                }
            }
        }
    }

    /**
     * Reconnects input listeners after the IME input view is reused.
     *
     * InputMethodService may detach and reattach the same keyboard hierarchy during
     * rotation or an input-view restart. TenKey intentionally clears its listeners when
     * detached, while the service keeps reusing the existing hierarchy. Rebinding all
     * main-surface keyboard listeners here keeps the view lifecycle and the service
     * lifecycle synchronized.
     */
    private fun rebindMainKeyboardInputListeners(mainView: MainLayoutBinding) {
        setupCustomKeyboardListeners(mainView)
    }

    /**
     * Configuration callbacks and input-view detach/attach callbacks can be delivered in
     * either order. Run one more binding pass after the current main-loop turn so a detach
     * that clears view-owned listeners cannot win the race against the service rebind.
     */
    private fun scheduleMainKeyboardInputListenerRebind(mainView: MainLayoutBinding) {
        mainView.root.post {
            if (mainLayoutBinding?.root === mainView.root) {
                rebindMainKeyboardInputListeners(mainView)
            }
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        // Android reports selection from the underlying app, not our local dictionary editor.
        if (dictionaryInputConnection != null) return
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd
        )
        if (oldSelStart != newSelStart || oldSelEnd != newSelEnd) {
            horizontalCursorSelectionRevision.incrementAndGet()
        }
        forwardDeleteCoordinator.onSelectionChanged(newSelStart, newSelEnd)
        observeSelectionForLearningRevert(newSelStart, newSelEnd)
        // necookey: 入力中に入力欄をタップしてカーソルが動いた（IME はいつも composing の末尾にカーソルを置く）
        if (candidatesStart >= 0 && candidatesEnd >= candidatesStart &&
            newSelStart == newSelEnd && newSelEnd != candidatesEnd &&
            oldSelStart == oldSelEnd && oldSelEnd == candidatesEnd
        ) {
            handleComposingTap(newSelStart, candidatesStart, candidatesEnd)
            return
        }
        // Skip if composing text is active
        if (candidatesStart != -1 || candidatesEnd != -1) {
            return
        }
        // 変換中でない: 入力欄の前後を正確に読める（確定・カーソル移動・アプリが文字を変えたとき）
        scheduleCleanEditorCapture()

        updateEditorSelectionSnapshot(
            newSelStart = newSelStart,
            newSelEnd = newSelEnd,
        )


        if (suppressedSelectionCleanupCount > 0) {
            suppressedSelectionCleanupCount -= 1
            Timber.d("onUpdateSelection suppressed: [${inputString.value}] [${stringInTail.get()}]")
            return
        }

        if (editorTextSelected) {
            if (selectedEditorText.isNotEmpty()) {
                handleSelectedTextSelection(selectedEditorText)
            }
            return
        }
        clearSelectedTextClipboardPreviewRefresh()

        val preservedPreEdit = preservePreEditOnNextSelectionUpdate
        if (preservedPreEdit != null) {
            preservePreEditOnNextSelectionUpdate = null
            if (_inputString.value == preservedPreEdit && preservedPreEdit.isNotEmpty()) {
                Timber.d("onUpdateSelection preserve preedit after cancel: $preservedPreEdit")
                refreshReconversionUi()
                return
            }
        }

        Timber.d("onUpdateSelection end called: [${inputString.value}] [${stringInTail.get()}] [${bunsetusMultipleDetect}]")
        if (stringInTail.get().isEmpty()) {
            bunsetusMultipleDetect = false
        }


        updateClipboardPreview()

        val tail = stringInTail.get()
        val hasTail = tail.isNotEmpty()
        val caretTop = newSelStart == 0 && newSelEnd == 0

        Timber.d("onUpdateSelection tail: $tail")

        when {

            hasTail && caretTop -> {
                Timber.d("onUpdateSelection hasTail && caretTop: $tail $caretTop")
                // アプリ側で composing が終わった（送信して欄が空になった等）。
                learnVisibleComposingAsAccepted("external_end")
                stringInTail.set("")
                if (_inputString.value.isNotEmpty()) {
                    _inputString.update { "" }
                    beginBatchEdit()
                    setComposingText("", 0)
                    endBatchEdit()
                }
                setSuggestionAdapterSuggestionsOnMain(
                    emptyList()
                ) // avoid unnecessary allocations elsewhere
            }

            // Caret moved while tail exists → commit tail
            hasTail -> {
                Timber.d("onUpdateSelection hasTail : $tail")
                scope.launch {
                    _inputString.update { tail }
                    stringInTail.set("")
                }
            }

            // No tail but still holding input → cleanup
            _inputString.value.isNotEmpty() -> {
                Timber.d("onUpdateSelection _inputString.value.isNotEmpty() : $tail")
                // アプリ側で composing が終わった（送信・欄のクリア・カーソル移動で確定）。
                // 見えていた変換を受け入れたものとして学習・教師へ流してから掃除する。
                learnVisibleComposingAsAccepted("external_end")
                _inputString.update { "" }
                beginBatchEdit()
                setComposingText("", 0)
                endBatchEdit()
            }
        }

        // A cursor move can finish the editor's ComposingText without going through one of the
        // IME commit handlers. In that path inputString is already empty, but the candidate
        // adapters and the last refresh request can still describe the old composing session.
        // Clear that state before the next IME show/reopen so an empty editor cannot expose the
        // previous conversion tab or candidates.
        if (stringInTail.get().isEmpty() && _inputString.value.isEmpty()) {
            clearSuggestionStateAfterEditorSelectionChange()
            // カーソル移動・アプリ側確定の後も、左文脈に合う後続候補を下段へ。
            refreshZeroQuerySuccessors()
        }
        refreshReconversionUi()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK &&
            consumeKeyboardSelectionPopupBackKeyUp
        ) {
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK &&
            keyboardSelectionPopupWindow?.isShowing == true
        ) {
            // Keep the overlay callback installed through key-up. Removing it on key-down
            // can route the same key-up to Android's default IME-hide callback.
            keyboardSelectionPopupBackKeyTarget = keyboardSelectionPopupWindow
            consumeKeyboardSelectionPopupBackKeyUp = true
            return true
        }
        dictionaryInputEditor?.let { editor ->
            if (event != null && keyCode != KeyEvent.KEYCODE_BACK) {
                switchDictionaryInputTarget(editor)
                editor.dispatchKeyEvent(event)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        dictionaryInputEditor?.let { editor ->
            if (event != null && keyCode != KeyEvent.KEYCODE_BACK) {
                editor.dispatchKeyEvent(event)
                return true
            }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && consumeKeyboardSelectionPopupBackKeyUp) {
            consumeKeyboardSelectionPopupBackKeyUp = false
            val popup = keyboardSelectionPopupBackKeyTarget
            keyboardSelectionPopupBackKeyTarget = null
            if (event?.isCanceled != true) popup?.dismiss()
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_ENTER -> {
                Timber.d("onKeyUp KEYCODE_ENTER: ${inputString.value} ${isHenkan.get()}")
                if (isHenkan.get()) {
                    if (inputString.value.isNotEmpty()) {
                        return true
                    }
                    isHenkan.set(false)
                    henkanPressedWithBunsetsuDetect = false
                }
                return super.onKeyUp(keyCode, event)
            }
        }
        return super.onKeyUp(keyCode, event)
    }


    private fun getNormalKeyboardSurface(): KeyboardSurface? {
        val mainView = mainLayoutBinding ?: return null
        return KeyboardSurface(
            rootView = mainView.root,
            customLayout = mainView.customLayoutDefault,
            suggestionRecyclerView = mainView.suggestionRecyclerView,
            symbolKeyboard = mainView.keyboardSymbolView
        )
    }

    private fun getActiveKeyboardSurface(): KeyboardSurface? {
        return getNormalKeyboardSurface()
    }

    private fun requireActiveKeyboardSurface(): KeyboardSurface? {
        return getActiveKeyboardSurface()
    }

    private fun hideKeyboardViews(surface: KeyboardSurface) {
        surface.customLayout?.isVisible = false
    }

    private fun renderKeyboardMode(
        surface: KeyboardSurface,
        mode: TenKeyQWERTYMode,
        isFloating: Boolean
    ) {
        // Rendering the current mode must not cancel gestures on its already-visible surface.
        when (mode) {

            TenKeyQWERTYMode.Custom,
            TenKeyQWERTYMode.Number -> {
                surface.customLayout?.isVisible = true
            }
        }
    }

    private fun renderCurrentKeyboardSurface() {
        val surface = getActiveKeyboardSurface() ?: return
        renderKeyboardMode(
            surface = surface,
            mode = qwertyMode.value,
            isFloating = false
        )
    }

    private fun updateDynamicKeyOnActiveSurface(
        keyId: String,
        stateIndex: Int
    ) {
        getActiveKeyboardSurface()
            ?.customLayout
            ?.updateDynamicKey(
                keyId = keyId,
                stateIndex = stateIndex
            )
    }


    private fun renderDynamicKeysOnActiveSurface() {
        val customLayout = getActiveKeyboardSurface()?.customLayout ?: return
        customLayout.updateDynamicKey(
            keyId = "enter_key",
            stateIndex = currentEnterKeyIndex
        )
        customLayout.updateDynamicKey(
            keyId = "dakuten_toggle_key",
            stateIndex = currentDakutenKeyIndex
        )
        customLayout.updateDynamicKey(
            keyId = "space_convert_key",
            stateIndex = currentSpaceKeyIndex
        )
        customLayout.updateDynamicKey(
            keyId = "katakana_toggle_key",
            stateIndex = currentKatakanaKeyIndex
        )
    }

    private fun setInputModeOnActiveSurface(inputMode: InputMode) {
        // The custom keyboard reads the session input mode directly; nothing to mirror.
    }

    private fun setCurrentInputModeForSession(inputMode: InputMode) {
        currentInputModeForSession = inputMode
        setInputModeOnActiveSurface(inputMode)
    }

    private fun setCurrentQwertyRomajiModeForSession(enabled: Boolean) {
        currentQwertyRomajiModeForSession = enabled
    }

    private fun renderCurrentKeyboardStateOnActiveSurface() {
        renderCurrentKeyboardSurface()
        setInputModeOnActiveSurface(currentInputModeForSession)
        renderDynamicKeysOnActiveSurface()
        refreshBaselineInputBehaviorForCurrentKeyboard("keyboard state rendered")
    }

    private fun defaultInputModeFor(inputType: InputTypeForIME): InputMode {
        return when (inputType) {
            InputTypeForIME.TextEmailAddress,
            InputTypeForIME.TextEditTextInWebView,
            InputTypeForIME.TextPostalAddress,
            InputTypeForIME.TextWebEmailAddress,
            InputTypeForIME.TextPassword,
            InputTypeForIME.TextVisiblePassword,
            InputTypeForIME.TextWebPassword -> InputMode.ModeEnglish

            InputTypeForIME.Number,
            InputTypeForIME.NumberDecimal,
            InputTypeForIME.NumberPassword,
            InputTypeForIME.NumberSigned,
            InputTypeForIME.Phone,
            InputTypeForIME.Date,
            InputTypeForIME.Datetime,
            InputTypeForIME.Time -> InputMode.ModeNumber

            else -> InputMode.ModeJapanese
        }
    }

    private fun currentDeleteKeyFlickSettings(): DeleteKeyFlickSettings {
        return DeleteKeyFlickSettings(
            left = isDeleteLeftFlickPreference ?: true,
            up = isDeleteUpFlickPreference ?: false,
            down = isDeleteDownFlickPreference ?: false
        )
    }

    private fun applyDeleteKeyFlickPreferences(layout: KeyboardLayout): KeyboardLayout {
        return KeyboardDefaultLayouts.applyDeleteKeyFlickSettings(
            layout = layout,
            deleteKeyFlickSettings = currentDeleteKeyFlickSettings()
        )
    }

    private fun setKeyboardWithDeleteKeyFlickPreferences(
        flickView: FlickKeyboardView,
        layout: KeyboardLayout,
        isUserDefinedCustomLayout: Boolean = false
    ) {
        flickView.setKeyboard(
            applyDeleteKeyFlickPreferences(layout),
            if (isUserDefinedCustomLayout) customKeyboardHitTestMode() else KeyHitTestMode.KEY_BOUNDS
        )
    }

    private fun syncCustomKeyboardTogglePresentation(
        flickView: FlickKeyboardView,
        shift: CustomKeyboardShiftState = customKeyboardShiftState,
        romaji: Boolean = isCustomLayoutRomajiMode,
    ) {
        renderCustomKeyboardToggles(flickView, shift, romaji)
    }

    private fun syncCustomKeyboardTogglePresentationOnAvailableSurfaces() {
        getNormalKeyboardSurface()
            ?.customLayout
            ?.let { syncCustomKeyboardTogglePresentation(it) }
    }

    private fun applyCurrentFlickGuidePreference(flickView: FlickKeyboardView) {
        val surface = when (qwertyMode.value) {
            TenKeyQWERTYMode.Custom -> FlickGuideSurface.Custom
            else -> FlickGuideSurface.Other
        }
        val config = resolveFlickGuideRuntimeConfig(
            surface = surface,
            customGuideEnabled = customKeymapGuidePreference
        )
        flickView.setFlickGuideEnabled(
            enabled = config.enabled,
            allowMultiCharacterLabels = config.allowMultiCharacterLabels
        )
    }

    private fun setNumberLayoutTo(flickView: FlickKeyboardView) {
        flickView.setKeyCharacterCase(KeyCharacterCase.AS_DEFINED)
        applyCurrentFlickGuidePreference(flickView)
        val numberCustomLayout = numberUsageCustomKeyboardLayoutOrNull()
        if (numberCustomLayout != null) {
            setKeyboardWithDeleteKeyFlickPreferences(
                flickView,
                KeyboardDefaultLayouts.createNumberLayout(currentDeleteKeyFlickSettings())
            )
            flickView.updateDynamicKey("enter_key", editorEnterKeyStateIndex())
            setNumberCustomLayoutTo(flickView, numberCustomLayout)
            return
        }
        numberKeyboardRenderJob?.cancel()
        setKeyboardWithDeleteKeyFlickPreferences(
            flickView,
            KeyboardDefaultLayouts.createNumberLayout(currentDeleteKeyFlickSettings())
        )
        flickView.updateDynamicKey("enter_key", editorEnterKeyStateIndex())
    }

    private fun numberUsageCustomKeyboardLayoutOrNull(): CustomKeyboardLayout? {
        return customLayouts.firstOrNull { layout ->
            layout.usageMode == KeyboardLayoutUsageMode.Number
        }
    }

    private fun setNumberCustomLayoutTo(
        flickView: FlickKeyboardView,
        layout: CustomKeyboardLayout
    ) {
        numberKeyboardRenderJob = scope.launch(Dispatchers.IO) {
            val id = layout.layoutId
            val expectedStableId = layout.stableId
            val dbLayout = runCatching { keyboardRepository.getFullLayout(id).first() }
                .getOrElse {
                    Timber.w(
                        it,
                        "setNumberCustomLayoutTo: layout disappeared id=$id stableId=$expectedStableId"
                    )
                    return@launch
                }
            val finalLayout = keyboardRepository.convertLayout(dbLayout)
            withContext(Dispatchers.Main) {
                val currentNumberLayout = numberUsageCustomKeyboardLayoutOrNull()
                val stillNumberLayout = qwertyMode.value == TenKeyQWERTYMode.Number &&
                        currentNumberLayout?.layoutId == id &&
                        (expectedStableId.isBlank() || currentNumberLayout.stableId == expectedStableId)
                if (!stillNumberLayout) {
                    Timber.d("setNumberCustomLayoutTo: skip stale render id=$id stableId=$expectedStableId")
                    return@withContext
                }
                setKeyboardWithDeleteKeyFlickPreferences(
                    flickView,
                    finalLayout,
                    isUserDefinedCustomLayout = true
                )
            }
        }
    }

    private fun showNumberKeyboardForCurrentInputType() {
        customKeyboardMode = KeyboardInputMode.SYMBOLS
        setCurrentInputModeForSession(InputMode.ModeNumber)
        _tenKeyQWERTYMode.update { TenKeyQWERTYMode.Number }
        suggestionAdapter?.updateState(TenKeyQWERTYMode.Number, emptyList())
        mainLayoutBinding?.apply {
            hideAllKeyboards()
            customLayoutDefault.isVisible = true
            setNumberLayoutTo(customLayoutDefault)
            suggestionRecyclerView.isVisible = true
            refreshCandidateStripContent()
        }
        renderCurrentKeyboardStateOnActiveSurface()
    }

    private fun setCurrentCustomLayoutTo(flickView: FlickKeyboardView) {
        applyCurrentFlickGuidePreference(flickView)
        val layout = selectedCustomKeyboardLayoutOrNull() ?: return
        scope.launch(Dispatchers.IO) {
            val id = layout.layoutId
            val expectedStableId = layout.stableId
            val dbLayout = runCatching { keyboardRepository.getFullLayout(id).first() }
                .getOrElse {
                    Timber.w(
                        it,
                        "setCurrentCustomLayoutTo: layout disappeared id=$id stableId=$expectedStableId"
                    )
                    return@launch
                }
            val finalLayout = keyboardRepository.convertLayout(dbLayout)
            isCustomLayoutRomajiMode = resolveInitialCustomKeyboardRomajiMode(
                layoutId = id,
                stableId = expectedStableId,
                defaultValue = finalLayout.isRomaji
            )
            customKeyboardShiftState = CustomKeyboardShiftState.OFF
            withContext(Dispatchers.Main) {
                if (!isCurrentCustomKeyboardSelection(layoutId = id, stableId = expectedStableId)) {
                    return@withContext
                }
                setKeyboardWithDeleteKeyFlickPreferences(
                    flickView,
                    finalLayout,
                    isUserDefinedCustomLayout = true
                )
                syncCustomKeyboardTogglePresentation(flickView)
                refreshBaselineInputBehaviorForCurrentKeyboard("custom layout input mode loaded")
            }
        }
    }

    private fun setCustomLayoutOnActiveSurface(layout: KeyboardLayout) {
        getActiveKeyboardSurface()
            ?.customLayout
            ?.let { flickView ->
                applyCurrentFlickGuidePreference(flickView)
                setKeyboardWithDeleteKeyFlickPreferences(
                    flickView,
                    layout,
                    isUserDefinedCustomLayout = true
                )
            }
    }

    private fun setCustomLayoutOnAvailableSurfaces(layout: KeyboardLayout) {
        getNormalKeyboardSurface()
            ?.customLayout
            ?.let { flickView ->
                setKeyboardWithDeleteKeyFlickPreferences(
                    flickView,
                    layout,
                    isUserDefinedCustomLayout = true
                )
            }
    }

    private fun refreshDeleteKeyFlickPreferenceLayouts() {
        val customLayout = getActiveKeyboardSurface()?.customLayout ?: return
        when (qwertyMode.value) {
            TenKeyQWERTYMode.Custom -> setCurrentCustomLayoutTo(customLayout)
            TenKeyQWERTYMode.Number -> setNumberLayoutTo(customLayout)
        }
    }


    private fun handleTapAndFlick(
        key: Key,
        char: Char?,
        insertString: String,
        sb: StringBuilder,
        isFlick: Boolean,
        gestureType: GestureType,
        suggestions: List<Candidate>,
        mainView: MainLayoutBinding
    ) {
        if (isKeyboardLayoutEditModeActive()) return
        if (deletedBuffer.isNotEmpty() && !selectMode.value && key != Key.SideKeyDelete) {
            clearDeletedBuffer()
            refreshEditHistoryUi()
        } else if (deletedBuffer.isNotEmpty() && selectMode.value && key == Key.SideKeySpace) {
            clearDeletedBufferWithoutResetLayout()
            refreshEditHistoryUi()
        }
        when (key) {
            Key.NotSelected -> {}
            Key.SideKeyEnter -> {
                if (insertString.isNotEmpty()) {
                    handleNonEmptyInputEnterKey(suggestions, mainView, insertString)
                } else {
                    handleEmptyInputEnterKey(mainView)
                }
            }

            Key.KeyDakutenSmall -> {
                handleDakutenSmallLetterKey(
                    sb = sb,
                    isFlick = isFlick,
                    char = char,
                    insertString = insertString,
                    mainView = mainView,
                    gestureType = gestureType
                )
            }

            Key.SideKeyCursorLeft -> {
                if (!leftCursorKeyLongKeyPressed.get()) {
                    if (moveFocusedBunsetsuSegment(delta = -1)) {
                    } else if (isHenkan.get()) {
                        handleDeleteKeyInHenkan(suggestions, insertString)
                    } else {
                        handleLeftCursor(gestureType, insertString)
                    }
                }
                cancelLeftLongPress()
            }

            Key.SideKeyCursorRight -> {
                if (!rightCursorKeyLongKeyPressed.get()) {
                    if (moveFocusedBunsetsuSegment(delta = 1)) {
                    } else if (isHenkan.get()) {
                        handleJapaneseModeSpaceKey(
                            mainView, suggestions, insertString
                        )
                    } else {
                        actionInRightKeyPressed(gestureType, insertString)
                    }
                }
                cancelRightLongPress()
            }

            Key.SideKeyDelete -> {
                if (!isFlick) {
                    if (!deleteKeyLongKeyPressed.get()) {
                        handleDeleteKeyTap(insertString, suggestions)
                    }
                } else {
                    when (gestureType) {
                        GestureType.FlickLeft -> {
                            if (isDeleteLeftFlickPreference == true) {
                                deleteWordOrSymbolsBeforeCursor(insertString)
                            }
                        }

                        GestureType.FlickTop -> {
                            if (isDeleteUpFlickPreference == true) {
                                deleteWordOrSymbolsAfterCursor(insertString)
                            }
                        }

                        GestureType.FlickBottom -> {
                            if (isDeleteDownFlickPreference == true) {
                                undoLastHistoryEntry()
                            }
                        }

                        else -> {}
                    }
                }
                stopDeleteLongPress()
            }

            Key.SideKeyInputMode -> {
            }

            Key.SideKeyPreviousChar -> {
                when (currentInputModeForSession) {
                    is InputMode.ModeNumber -> {

                    }

                    else -> {
                        if (!isFlick) setNextReturnInputCharacter(insertString)
                    }
                }
            }

            Key.SideKeySpace -> {
                if (shouldSuppressSpaceConvertTapAfterLongPress()) {
                    finishTenKeyCursorMoveModeAfterLongPressRelease()
                    return
                } else if (cursorMoveMode.value) {
                    _cursorMoveMode.update { false }
                } else {
                    if (!isSpaceKeyLongPressed) {
                        if (gestureType == GestureType.FlickLeft &&
                            cycleFocusedBunsetsuCandidate(delta = -1)
                        ) {
                        } else if (gestureType == GestureType.FlickLeft &&
                            (false || tenkeySpaceFlickPreference)
                        ) {
                            val isHankaku = hankakuPreference == true
                            if (isHankaku) {
                                handleSpaceKeyClick(false, insertString, suggestions, mainView)
                            } else {
                                handleSpaceKeyClick(true, insertString, suggestions, mainView)
                            }
                        } else {
                            val isHankaku = hankakuPreference == true
                            handleSpaceKeyClick(isHankaku, insertString, suggestions, mainView)
                        }
                    }
                }
                isSpaceKeyLongPressed = false
            }

            Key.SideKeySymbol -> {
                _keyboardSymbolViewState.value = SymbolKeyboardState(
                    isShown = !_keyboardSymbolViewState.value.isShown
                )
                stringInTail.set("")
                finishComposingText()
                setComposingText("", 0)
            }

            else -> {
                /** 選択モード **/
                if (selectMode.value) {
                    when (key) {
                        /** コピー **/
                        Key.KeyA -> {
                            copyAction()
                        }
                        /** 切り取り **/
                        Key.KeySA -> {
                            cutAction()
                        }
                        /** 全て選択 **/
                        Key.KeyMA -> {
                            selectAllText()
                        }

                        /** 共有 **/
                        Key.KeyRA -> {
                            shareSelectedTextAction()
                        }
                        /** その他 **/
                        else -> {

                        }
                    }
                } else {
                    if (isFlick) {
                        handleFlick(char, insertString, sb, mainView)
                    } else {
                        handleTap(char, insertString, sb, mainView)
                    }
                }
            }
        }
    }

    private fun handleFlick(
        char: Char?, insertString: String, sb: StringBuilder, _mainView: MainLayoutBinding
    ) {
        if (isHenkan.get()) {
            commitCurrentHenkanForNewInput(currentInputModeForSession)
            char?.let {
                sendCharFlick(
                    charToSend = it, insertString = "", sb = sb
                )
            }
            isContinuousTapInputEnabled.set(true)
            lastFlickConvertedNextHiragana.set(true)
        } else {
            char?.let {
                sendCharFlick(
                    charToSend = it, insertString = insertString, sb = sb
                )
            }
            isContinuousTapInputEnabled.set(true)
            lastFlickConvertedNextHiragana.set(true)
        }
    }

    private fun handleTap(
        char: Char?, insertString: String, sb: StringBuilder, _mainView: MainLayoutBinding
    ) {
        char?.let {
            if (dispatchDirectTextIfNeeded(it.toString())) return
        }
        if (isHenkan.get()) {
            commitCurrentHenkanForNewInput(currentInputModeForSession)
            char?.let {
                sendCharTap(
                    charToSend = it, insertString = "", sb = sb
                )
            }
        } else {
            char?.let {
                sendCharTap(
                    charToSend = it, insertString = insertString, sb = sb
                )
            }
        }
    }

    private fun Char.toRomajiQwertyOutputChar(): Char {
        return toRomajiQwertyOutputChar(
            useHankakuNumber = qwertyRomajiHankakuNumberPreference == true,
            useHankakuSymbol = qwertyRomajiHankakuSymbolPreference == true
        )
    }

    private fun Char.shouldApplyRomajiQwertyWidthPreference(): Boolean {
        return isLowerCase() ||
                isAsciiDigitForRomajiQwerty() ||
                isAsciiSymbolForRomajiQwerty()
    }

    private fun Char.shouldUseRomajiQwertyOutputCharAfterShift(): Boolean {
        return !isRomajiShiftPressed || shouldApplyRomajiQwertyWidthPreference()
    }

    private fun Char.toRomajiQwertyFlickOutputChar(): Char {
        return if (currentInputModeForSession == InputMode.ModeJapanese &&
            isDefaultRomajiHenkanMap
        ) {
            toRomajiQwertyOutputChar()
        } else {
            this
        }
    }

    private fun handleLongPress(
        key: Key
    ) {
        if (isKeyboardLayoutEditModeActive()) return
        when (key) {
            Key.NotSelected -> {}
            Key.SideKeyEnter -> {}
            Key.KeyDakutenSmall -> {
                if (tenkeyShowIMEButtonPreference == true) {
                    showListPopup()
                }
            }

            Key.SideKeyCursorLeft -> {
                handleLeftLongPress()
                leftCursorKeyLongKeyPressed.set(true)
                if (selectMode.value) {
                    clearDeletedBufferWithoutResetLayout()
                } else {
                    clearDeletedBuffer()
                }
                refreshEditHistoryUi()
            }

            Key.SideKeyCursorRight -> {
                handleRightLongPress()
                rightCursorKeyLongKeyPressed.set(true)
                if (selectMode.value) {
                    clearDeletedBufferWithoutResetLayout()
                } else {
                    clearDeletedBuffer()
                }
                refreshEditHistoryUi()
            }

            Key.SideKeyDelete -> {
                handleDeleteLongPress()
            }

            Key.SideKeyInputMode -> {}
            Key.SideKeyPreviousChar -> {}
            Key.SideKeySpace -> {
                handleSpaceLongAction()
            }

            Key.SideKeySymbol -> {}
            else -> {}
        }
    }

    private var keyboardSelectionPopupWindow: PopupWindow? = null
    private var imeSwitchPopupWindow: PopupWindow? = null
    private val keyboardPopupRequests = ImePopupRequestTracker()
    private var ngWordRegistrationPopup: PopupWindow? = null
    private var ngWordRegistrationEditors: Set<EditText> = emptySet()

    private data class KeyboardPopupRequest(
        val id: Long,
        val mainView: MainLayoutBinding,
        val connection: InputConnection,
        val revision: Long,
    )

    private fun dismissKeyboardSelectionPopups() {
        keyboardPopupRequests.invalidate()
        keyboardSelectionPopupBackKeyTarget = null
        keyboardSelectionPopupWindow?.dismiss()
        keyboardSelectionPopupWindow = null
        imeSwitchPopupWindow = null
        onKeyboardSwitchLongPressUp = false
        updateKeyboardSelectionPopupBackInvokedCallback(registered = false)
    }

    private fun beginKeyboardPopupRequest(): KeyboardPopupRequest? {
        dismissKeyboardSelectionPopups()
        val mainView = mainLayoutBinding ?: return null
        val connection = currentInputConnection ?: return null
        if (!canShowPopupWindow(resolveShowListPopupAnchor(mainView))) return null
        return KeyboardPopupRequest(
            keyboardPopupRequests.begin(), mainView, connection, editorMutationRevision.current(),
        )
    }

    private fun isKeyboardPopupRequestCurrent(request: KeyboardPopupRequest): Boolean =
        keyboardPopupRequests.isCurrent(request.id) && isInputViewActive &&
            mainLayoutBinding === request.mainView && currentInputConnection === request.connection &&
            editorMutationRevision.isCurrent(request.revision)

    private fun showKeyboardSelectionList(
        request: KeyboardPopupRequest,
        items: List<String>,
        source: String,
        placement: ImeSelectionPopupPlacement = ImeSelectionPopupPlacement.SCREEN_CENTER,
        maxVisibleItems: Int = 5,
        onSelected: (Int) -> Unit,
    ): Boolean {
        if (!isKeyboardPopupRequestCurrent(request)) return false
        val popupView = layoutInflater.inflate(R.layout.popup_list_layout, request.mainView.root, false)
        val list = popupView.findViewById<ListView>(R.id.popup_listview).apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            adapter = ArrayAdapter(this@IMEService, R.layout.list_item_layout, items)
        }
        val reference = when (placement) {
            ImeSelectionPopupPlacement.KEYBOARD_CENTER -> requireActiveKeyboardSurface()?.rootView
            else -> null
        }
        val popup = ImeSelectionPopupWindow(this, popupView, placement, reference, maxVisibleItems)
        list.setOnItemClickListener { _, _, position, _ ->
            val valid = isKeyboardPopupRequestCurrent(request)
            popup.dismiss()
            if (valid && position in items.indices) onSelected(position)
        }
        return showKeyboardSelectionPopup(
            popup, resolveShowListPopupAnchor(request.mainView), Gravity.CENTER, 0, source,
        )
    }

    private fun resolveKeyboardSelectionReferenceViews(mainView: MainLayoutBinding): List<View> {
        val surface = requireActiveKeyboardSurface()
        // Dictionary/split panels can expand the IME host to the full screen. Center in the
        // visible keyboard and candidate chrome rather than that transparent host.
        val visible = listOf(mainView.keyboardBackgroundContainer, mainView.suggestionViewParent,
            mainView.candidateTabLayout, mainView.shortcutToolbarRecyclerview).filter { it.isShown }
        return visible.ifEmpty { listOf(surface?.rootView ?: mainView.root) }
    }

    private fun showKeyboardSelectionPopup(
        popup: PopupWindow,
        anchor: View?,
        gravity: Int,
        y: Int,
        source: String,
        x: Int = 0,
        onDismiss: () -> Unit = {},
    ): Boolean {
        replaceKeyboardSelectionPopupWindow(popup)
        popup.setOnDismissListener {
            onDismiss()
            if (keyboardSelectionPopupWindow === popup) {
                keyboardPopupRequests.invalidate()
                keyboardSelectionPopupWindow = null
                onKeyboardSwitchLongPressUp = false
                updateKeyboardSelectionPopupBackInvokedCallback(registered = false)
            }
            if (imeSwitchPopupWindow === popup) imeSwitchPopupWindow = null
        }
        val shown = showPopupWindowSafely(popup, anchor, gravity, x, y, source)
        if (shown && popup.isShowing) {
            onKeyboardSwitchLongPressUp = true
            updateKeyboardSelectionPopupBackInvokedCallback(registered = true, popupWindow = popup)
            return true
        }
        // PopupWindow.dismiss() is a no-op if the window never became visible.
        popup.dismiss()
        onDismiss()
        if (keyboardSelectionPopupWindow === popup) {
            keyboardSelectionPopupWindow = null
            keyboardPopupRequests.invalidate()
            onKeyboardSwitchLongPressUp = false
            updateKeyboardSelectionPopupBackInvokedCallback(registered = false)
        }
        return false
    }

    private fun replaceKeyboardSelectionPopupWindow(popupWindow: PopupWindow) {
        // These popups share one slot. Dismiss the old window before replacing its reference.
        keyboardSelectionPopupWindow?.dismiss()
        imeSwitchPopupWindow = null
        updateKeyboardSelectionPopupBackInvokedCallback(registered = false)
        keyboardSelectionPopupWindow = popupWindow
    }

    private fun updateKeyboardSelectionPopupBackInvokedCallback(
        registered: Boolean,
        popupWindow: PopupWindow? = null,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val dispatcher = window.window?.onBackInvokedDispatcher ?: return
        if (registered) {
            if (isKeyboardSelectionPopupBackInvokedCallbackRegistered) return
            val targetPopupWindow = requireNotNull(popupWindow)
            val callback = OnBackInvokedCallback {
                // Predictive Back may complete without another key-up reaching the IME.
                consumeKeyboardSelectionPopupBackKeyUp = false
                keyboardSelectionPopupBackKeyTarget = null
                targetPopupWindow.takeIf { it.isShowing }?.dismiss()
            }.also { keyboardSelectionPopupBackInvokedCallback = it }
            dispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                callback,
            )
            isKeyboardSelectionPopupBackInvokedCallbackRegistered = true
        } else {
            if (!isKeyboardSelectionPopupBackInvokedCallbackRegistered) return
            keyboardSelectionPopupBackInvokedCallback?.let(dispatcher::unregisterOnBackInvokedCallback)
            keyboardSelectionPopupBackInvokedCallback = null
            isKeyboardSelectionPopupBackInvokedCallbackRegistered = false
        }
    }

    private fun shouldShowCandidateLongPressActions(candidate: Candidate): Boolean {
        // Any text candidate may correspond to a learned entry (learning also feeds the
        // conversion lattice, so learned outputs do not always carry the learned type).
        return candidate.string.isNotEmpty()
    }

    private fun showCandidateLongPressActions(
        insertString: String, candidate: Candidate, candidatePosition: Int
    ) {
        val request = beginKeyboardPopupRequest() ?: return
        if (candidate.type == CANDIDATE_TYPE_NEXT_WORD) {
            val reading = candidate.yomi.orEmpty()
            val entry = LearnEntity(input = reading, out = candidate.string)
            showCandidateLongPressActionsPopup(insertString, candidate, request, entry)
            return
        }
        val readings = learnedCandidateReadings(insertString, candidate)
        val outputs = listOf(candidate.string, candidate.commitText).distinct()
        ioScope.launch {
            val learned = try {
                findLearnedEntryForCandidate(readings, outputs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "learned entry lookup failed")
                null
            }
            withContext(Dispatchers.Main) {
                if (!isKeyboardPopupRequestCurrent(request)) return@withContext
                if (learned == null && isNgWordEnable != true) return@withContext
                showCandidateLongPressActionsPopup(insertString, candidate, request, learned)
            }
        }
    }

    private suspend fun findLearnedEntryForCandidate(
        readings: List<String>,
        outputs: List<String>,
    ): LearnEntity? {
        for (reading in readings) {
            for (output in outputs) {
                learnRepository.findLearnDataByInputAndOutput(reading, output)?.let { return it }
            }
        }
        // 確定履歴の後段だけにある語（学習辞書に行が無い）も「学習を消す」を出す（消すのは UserHistoryStage.forget）。
        for (reading in readings) {
            for (output in outputs) {
                if (UserHistoryStage.knows(reading, output)) return LearnEntity(input = reading, out = output)
            }
        }
        return null
    }

    private suspend fun reportKeyboardPopupFailure(request: KeyboardPopupRequest, exception: Exception) {
        withContext(Dispatchers.Main) {
            if (isKeyboardPopupRequestCurrent(request)) {
                dismissKeyboardSelectionPopups()
                Timber.w(exception, "IME popup could not be loaded")
                showToastMessage(getString(R.string.ime_popup_unavailable))
            }
        }
    }

    private fun showCandidateLongPressActionsPopup(
        insertString: String,
        candidate: Candidate,
        request: KeyboardPopupRequest,
        learnedEntry: LearnEntity?,
    ) {
        val actions = buildList {
            if (learnedEntry != null) {
                add(CandidateLongPressAction.ForgetLearnedEntry)
            }
            if (isNgWordEnable == true) {
                add(CandidateLongPressAction.HideWord)
            }
            add(CandidateLongPressAction.Close)
        }

        val items = actions.map { action ->
            when (action) {
                CandidateLongPressAction.ForgetLearnedEntry ->
                    getString(R.string.candidate_action_forget_learning)
                CandidateLongPressAction.HideWord -> getString(R.string.candidate_action_hide_word)
                CandidateLongPressAction.Close -> getString(R.string.candidate_action_close)
            }
        }

        showKeyboardSelectionList(request, items, "candidate long press") { position ->
            val selectedAction = actions.getOrNull(position)
            when (selectedAction) {
                CandidateLongPressAction.ForgetLearnedEntry -> {
                    val entry = learnedEntry ?: return@showKeyboardSelectionList
                    // Hide it right away: the refresh below can be skipped or superseded (henkan
                    // state, a newer request), and must never leave the deleted word visible.
                    removeCandidateFromVisibleLists(candidate)
                    ioScope.launch {
                        if (candidate.type == CANDIDATE_TYPE_NEXT_WORD) {
                            nextWordRepository.delete(reading = entry.input, output = entry.out)
                        } else {
                            learnRepository.deleteByInputAndOutput(
                                input = entry.input,
                                output = entry.out,
                            )
                        }
                        UserHistoryStage.forget(entry.input, entry.out)
                        saveUserHistory()
                        withContext(Dispatchers.Main) {
                            necookeyRerankOverrideCacheClear()
                            requestCandidateRefresh(CandidateShowFlag.Updating)
                        }
                    }
                }

                CandidateLongPressAction.HideWord -> {
                    showNgWordRegistrationPopup(insertString, candidate)
                }

                CandidateLongPressAction.Close, null -> Unit
            }
        }
    }

    private fun showNgWordRegistrationPopup(
        insertString: String,
        candidate: Candidate,
    ): Boolean {
        val request = beginKeyboardPopupRequest() ?: return false
        val mainView = request.mainView
        val anchor = resolveShowListPopupAnchor(mainView) ?: return false
        val popupView = LayoutInflater.from(mainView.root.context).inflate(
            R.layout.popup_ng_word_registration, mainView.root, false,
        )
        val yomi = popupView.findViewById<ImeLocalTextInputEditText>(R.id.edit_text_ng_word_yomi_registration)
        val tango = popupView.findViewById<ImeLocalTextInputEditText>(R.id.edit_text_ng_word_tango_registration)
        val modes = popupView.findViewById<RadioGroup>(R.id.ng_word_match_mode_registration)
        yomi.setText(insertString)
        tango.setText(candidate.string)
        modes.check(R.id.ng_word_match_partial)
        val editors = setOf<EditText>(yomi, tango)
        for (editor in listOf(yomi, tango)) {
            editor.showSoftInputOnFocus = false
            editor.onSelectionChangedListener = ::onDictionaryEditorSelectionChanged
            editor.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && editor in ngWordRegistrationEditors &&
                    ngWordRegistrationPopup?.isShowing == true && dictionaryInputEditor !== editor) {
                    switchDictionaryInputTarget(editor)
                }
                false
            }
            editor.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
                if (focused && editor in ngWordRegistrationEditors && ngWordRegistrationPopup?.isShowing == true &&
                    dictionaryInputEditor !== editor) switchDictionaryInputTarget(editor)
            }
        }

        // Keep a bounded, scrollable form above the active keyboard so it remains usable for editing.
        val available = Rect().also(anchor::getWindowVisibleDisplayFrame)
        val keyboardLocation = IntArray(2)
        (requireActiveKeyboardSurface()?.rootView ?: mainView.root).getLocationOnScreen(keyboardLocation)
        available.bottom = minOf(available.bottom, keyboardLocation[1])
        val margin = (12 * resources.displayMetrics.density).toInt()
        available.inset(margin, margin)
        if (available.width() <= 0 || available.height() < margin * 4) {
            showToastMessage(getString(R.string.ime_popup_unavailable))
            return false
        }
        val formWidth = minOf((320 * resources.displayMetrics.density).toInt(), available.width())
        popupView.measure(
            View.MeasureSpec.makeMeasureSpec(formWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(available.height(), View.MeasureSpec.AT_MOST),
        )
        val popup = PopupWindow(popupView, formWidth, popupView.measuredHeight, false).apply {
            setBackgroundDrawable(popupView.background)
            isOutsideTouchable = false
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setIsLaidOutInScreen(true)
        }
        ngWordRegistrationPopup = popup
        ngWordRegistrationEditors = editors
        popupView.findViewById<View>(R.id.button_ng_word_registration_cancel)
            .setOnClickListener { popup.dismiss() }
        popupView.findViewById<View>(R.id.button_ng_word_registration_save)
            .setOnClickListener {
                if (ngWordRegistrationPopup !== popup) return@setOnClickListener
                finishComposingText()
                val reading = yomi.text.toString().trim()
                val word = tango.text.toString().trim()
                if (reading.isEmpty() || word.isEmpty()) {
                    showToastMessage(getString(R.string.ng_word_empty_input_message))
                    return@setOnClickListener
                }
                val mode = if (modes.checkedRadioButtonId == R.id.ng_word_match_exact) {
                    NgWordMatchMode.EXACT
                } else {
                    NgWordMatchMode.PARTIAL
                }
                popup.dismiss()
                registerNgWord(reading, word, mode)
            }
        var x = available.left + (available.width() - formWidth) / 2
        var y = available.top + (available.height() - popupView.measuredHeight) / 2
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val screen = IntArray(2).also(anchor::getLocationOnScreen)
            val inWindow = IntArray(2).also(anchor::getLocationInWindow)
            x -= screen[0] - inWindow[0]
            y -= screen[1] - inWindow[1]
        }
        val shown = showKeyboardSelectionPopup(
            popup, anchor, Gravity.TOP or Gravity.LEFT, y, "NG word registration", x = x,
            onDismiss = {
                if (ngWordRegistrationPopup === popup) {
                    ngWordRegistrationPopup = null
                    ngWordRegistrationEditors = emptySet()
                    if (dictionaryInputEditor in editors) switchDictionaryInputTarget(null)
                }
            },
        )
        if (shown) {
            yomi.requestFocus()
            switchDictionaryInputTarget(yomi)
        } else {
            showToastMessage(getString(R.string.ime_popup_unavailable))
        }
        return shown
    }

    private fun registerNgWord(
        yomi: String,
        tango: String,
        matchMode: NgWordMatchMode,
    ) {
        ioScope.launch {
            val exists = ngWordRepository.exists(yomi = yomi, tango = tango)
            if (exists) {
                showToastMessage(getString(R.string.ng_word_already_registered_message))
                return@launch
            }
            ngWordRepository.addNgWord(
                yomi = yomi,
                tango = tango,
                matchMode = matchMode,
            )
            withContext(Dispatchers.Main) {
                requestCandidateRefresh(CandidateShowFlag.Updating)
            }
        }
    }

    /**
     * Readings a learned entry for [candidate] may be stored under, most specific first. The
     * candidate's own yomi wins (prediction candidates are longer than the typed input, so the
     * typed prefix is not their reading).
     */
    private fun learnedCandidateReadings(
        insertString: String,
        candidate: Candidate,
    ): List<String> = buildList {
        candidate.yomi?.takeIf { it.isNotEmpty() }?.let(::add)
        val session = bunsetsuConversionSession
        if (session != null && isBunsetsuCursorMoveSessionActive() && session.segments.isNotEmpty()) {
            add(session.segments[session.focusedIndex.coerceIn(0, session.segments.lastIndex)].reading)
        }
        val readingLength = candidate.length.toInt().coerceAtMost(insertString.length)
        insertString.take(readingLength).takeIf { it.isNotEmpty() }?.let(::add)
    }.distinct()

    /** Drops [candidate] from every list currently on screen (top row, full list, bottom row). */
    private fun removeCandidateFromVisibleLists(candidate: Candidate) {
        val sameWord: (Candidate) -> Boolean = { it.string == candidate.string }
        currentCandidateStripCandidates = currentCandidateStripCandidates.filterNot(sameWord)
        currentCandidateStripFullCandidates = currentCandidateStripFullCandidates.filterNot(sameWord)
        necookeyPredictionRowCandidates = necookeyPredictionRowCandidates.filterNot(sameWord)
        zeroQuerySuccessorCandidates = zeroQuerySuccessorCandidates.filterNot(sameWord)
        refreshCandidateStripContent()
    }

    private fun necookeyRerankOverrideCacheClear() {
        synchronized(necookeyRerankOverrideCache) { necookeyRerankOverrideCache.clear() }
    }

    private fun handleSelectedTextSelection(selectedText: String) {
        if (selectedTextClipboardPreviewRefreshText == selectedText) {
            updateClipboardPreview()
            return
        }
        clearSelectedTextClipboardPreviewRefresh()
    }

    private fun markClipboardPreviewRefreshAfterPrimaryClipChanged() {
        selectedTextClipboardPreviewRefreshText =
            selectedEditorText.takeIf { it.isNotEmpty() }
    }

    private fun clearSelectedTextClipboardPreviewRefresh() {
        selectedTextClipboardPreviewRefreshText = null
    }

    private fun setSuggestionProgressVisible(
        reason: SuggestionProgressReason,
        visible: Boolean
    ) {
        if (visible) {
            suggestionProgressReasons += reason
        } else {
            suggestionProgressReasons -= reason
        }
        refreshSuggestionProgressVisibility()
    }

    private fun refreshSuggestionProgressVisibility() {
        mainLayoutBinding?.suggestionProgressbar?.isVisible =
            suggestionProgressReasons.isNotEmpty()
    }

    private fun showToastMessage(message: String) {
        scope.launch(Dispatchers.Main) {
            Toast.makeText(this@IMEService, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showListPopup() {
        if (inputString.value.isNotEmpty()) return
        if (beginKeyboardPopupRequest() == null) return

        mainLayoutBinding?.let { mainView ->
            val inflater = getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
            val popupView = inflater.inflate(R.layout.popup_list_layout, mainView.root, false)

            when (keyboardThemeMode) {
                "custom" -> popupView.setDrawableSolidColor(customThemeKeyColor ?: NormalKeyColors.BACKGROUND)
            }

            val listView = popupView.findViewById<ListView>(R.id.popup_listview)
            listView.choiceMode = ListView.CHOICE_MODE_SINGLE

            // --- 1) 行データを構築（内部→外部の順） ---
            val internalOrder = keyboardOrder
            val internalRows: List<RowItem.Internal> = internalOrder.map { type ->
                val title = getKeyboardDisplayName(type)
                RowItem.Internal(type = type, title = title)
            }

            val externalRows: List<RowItem.External> = listEnabledImeItems()
                // 任意: 音声入力など除外したい場合は filter を足す
                // .filter { it.packageName != "com.google.android.tts" }
                .map { RowItem.External(it) }

            val rows: List<RowItem> = internalRows + externalRows
            val internalCount = internalRows.size

            Timber.d("Popup rows size=${rows.size}, internalCount=$internalCount")
            Timber.d("get all IME list: [${listEnabledImeItems()}]")

            // --- 2) 2行表示アダプタ ---
            val adapter = object : ArrayAdapter<RowItem>(
                this@IMEService,
                R.layout.list_item_keyboard_switch_popup,
                android.R.id.text1,
                rows
            ) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getView(position, convertView, parent)
                    val text1 = view.findViewById<TextView>(android.R.id.text1)

                    when (val item = getItem(position)!!) {
                        is RowItem.Internal -> {
                            text1.text = item.title
                        }

                        is RowItem.External -> {
                            text1.text = item.ime.label
                        }
                    }

                    // --- custom テーマ対応（選択色・文字色） ---
                    if (keyboardThemeMode == "custom") {
                        val baseBg = customThemeKeyColor ?: NormalKeyColors.BACKGROUND
                        val baseText = customThemeKeyTextColor ?: NormalKeyColors.TEXT

                        val listParent = parent as ListView
                        val checked = listParent.isItemChecked(position)

                        if (checked) {
                            val highlightColor =
                                manipulateColor(customThemeSpecialKeyColor ?: SpecialKeyColors.BACKGROUND, 1.2f)
                            view.setBackgroundColor(highlightColor)
                            text1.setTextColor(customThemeSpecialKeyTextColor ?: baseText)
                        } else {
                            view.setBackgroundColor(baseBg)
                            text1.setTextColor(baseText)
                        }
                    }

                    return view
                }
            }

            listView.adapter = adapter
            val popupWindow = ImeSelectionPopupWindow(this, popupView,
                ImeSelectionPopupPlacement.KEYBOARD_CENTER, requireActiveKeyboardSurface()?.rootView ?: mainView.root,
                referenceViews = resolveKeyboardSelectionReferenceViews(mainView))
            replaceKeyboardSelectionPopupWindow(popupWindow)
            imeSwitchPopupWindow = popupWindow
            onKeyboardSwitchLongPressUp = true

            // 既存の「内部キーボードの選択状態」を復元（範囲チェック必須）
            if (currentKeyboardOrder in 0 until internalCount) {
                listView.setItemChecked(currentKeyboardOrder, true)
            }

            // --- 4) クリック処理（内部→今まで通り / 外部→IME切替） ---
            listView.setOnItemClickListener { _, _, position, _ ->
                onKeyboardSwitchLongPressUp = false
                popupWindow.dismiss()

                when (val row = rows[position]) {
                    is RowItem.Internal -> {
                        // 既存挙動：内部キーボード切替
                        currentKeyboardOrder = position
                        if (enableShowLastShownKeyboardInRestart == true) {
                            appPreference.save_last_used_keyboard_position_preference = position
                        }

                        val nextType = row.type
                        when (nextType) {

                            KeyboardType.CUSTOM -> { /* 任意 */
                            }
                        }

                        showKeyboard(nextType, source = "showListPopup")
                        setKeyboardSizeSwitchKeyboard(mainView)
                    }

                    is RowItem.External -> {
                        // 外部IMEへ切替（API 28+ 推奨、失敗時はピッカーへ）
                        val imeId = row.ime.id
                        runCatching {
                            if (Build.VERSION.SDK_INT >= 28) {
                                switchInputMethod(imeId)
                            } else {
                                showKeyboardPicker()
                            }
                        }.onFailure {
                            showKeyboardPicker()
                        }
                    }
                }
            }

            popupWindow.setOnDismissListener {
                onKeyboardSwitchLongPressUp = false
                updateKeyboardSelectionPopupBackInvokedCallback(registered = false)
                if (keyboardSelectionPopupWindow === popupWindow) {
                    keyboardSelectionPopupWindow = null
                }
                if (imeSwitchPopupWindow === popupWindow) {
                    imeSwitchPopupWindow = null
                }
            }

            val shown = showPopupWindowSafely(
                popupWindow = popupWindow,
                anchorView = resolveShowListPopupAnchor(mainView),
                gravity = Gravity.CENTER,
                x = 0,
                y = 0,
                source = "showListPopup"
            )
            if (shown && popupWindow.isShowing) {
                updateKeyboardSelectionPopupBackInvokedCallback(
                    registered = true,
                    popupWindow = popupWindow,
                )
            } else {
                if (popupWindow.isShowing) {
                    runCatching { popupWindow.dismiss() }
                }
                onKeyboardSwitchLongPressUp = false
                if (keyboardSelectionPopupWindow === popupWindow) {
                    keyboardSelectionPopupWindow = null
                }
                if (imeSwitchPopupWindow === popupWindow) {
                    imeSwitchPopupWindow = null
                }
            }
        }
    }

    private fun InputMethodService.listEnabledImeItems(): List<ImeItem> {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val pm = packageManager

        return imm.enabledInputMethodList
            .asSequence()
            // 自分自身を除外（任意）
            .filter { it.packageName != packageName }
            .map { imi: InputMethodInfo ->
                ImeItem(
                    id = imi.id,
                    packageName = imi.packageName,
                    settingsActivity = imi.settingsActivity, // null のIMEもある
                    label = imi.loadLabel(pm)
                )
            }
            .sortedBy { it.label.toString() }
            .toList()
    }

    /**
     * 色の明るさを調整するヘルパー関数
     * @param color 元の色
     * @param factor 1.0より大＝明るく、1.0より小＝暗く
     */
    private fun manipulateColor(color: Int, factor: Float): Int {
        val a = Color.alpha(color)
        val r = (Color.red(color) * factor).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * factor).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * factor).toInt().coerceIn(0, 255)
        return Color.argb(a, r, g, b)
    }


    private fun handleDeleteLongPress() {
        if (isKeyboardLayoutEditModeActive()) return
        if (isHenkan.get()) {
            cancelHenkanByLongPressDeleteKey()
            hasConvertedKatakana = isLiveConversionEnable == true
            bunsetusMultipleDetect = false
        } else {
            onDeleteLongPressUp.set(true)
            deleteLongPress()
            _dakutenPressed.value = false
            englishSpaceKeyPressed.set(false)
            deleteKeyLongKeyPressed.set(true)
        }
    }

    private fun markSpaceConvertLongPressConsumed() {
        isSpaceKeyLongPressed = true
        suppressSpaceConvertTapUntilUptimeMillis = SystemClock.uptimeMillis() + 700L
    }

    private fun enterTenKeyCursorMoveMode() {
        _cursorMoveMode.update { true }
    }

    private fun finishTenKeyCursorMoveModeAfterLongPressRelease() {
        _cursorMoveMode.update { false }
    }

    private fun enterSpaceConvertCursorMoveMode(
        source: SpaceConvertCursorMoveSource,
        enterCursorMoveMode: () -> Unit
    ): Boolean {
        if (!SpaceConvertCursorMovePolicy.shouldEnterCursorMoveMode(
                hasInputString = inputString.value.isNotEmpty(),
                source = source
            )
        ) {
            return false
        }
        enterCursorMoveMode()
        return true
    }

    private fun shouldSuppressSpaceConvertTapAfterLongPress(): Boolean {
        if (suppressSpaceConvertTapUntilUptimeMillis <= 0L) return false
        val shouldSuppress = SystemClock.uptimeMillis() <= suppressSpaceConvertTapUntilUptimeMillis
        suppressSpaceConvertTapUntilUptimeMillis = 0L
        if (shouldSuppress) {
            isSpaceKeyLongPressed = false
        }
        return shouldSuppress
    }

    private fun handleSpaceLongAction() {
        Timber.d("SideKeySpace LongPress: ${cursorMoveMode.value} $isSpaceKeyLongPressed")
        markSpaceConvertLongPressConsumed()
        // 入力中なら見えている変換をそのまま確定してから、未入力のときと同じカーソル移動モードへ
        if (!commitComposingForSpaceCursorMove()) return
        enterTenKeyCursorMoveMode()
        Timber.d("SideKeySpace LongPress after: ${cursorMoveMode.value} $isSpaceKeyLongPressed")
    }

    /**
     * 入力中のスペース長押し: いま入力欄に見えている変換（composing）をそのまま確定する。続けて呼び出し側が
     * 未入力のときと同じカーソル移動モードに入る。
     * - チップ方式でこの読みのチップ状態があれば、チップ列の表示（[ChipBarModel.composing]）を [commitChipBar] で確定
     *   （触っていなくても。学習・負のフィードバックは確定キーと同じ経路）。
     * - 旧文節変換中・変換中・チップ状態が無いときは確定キーと同じ（文節セッションの表示・選択中の候補・ライブ変換の表示／かな）。
     * 未入力なら何もしないで true。確定できなかったら false（カーソル移動モードに入らない）。
     */
    private fun commitComposingForSpaceCursorMove(): Boolean {
        val insertString = inputString.value
        if (insertString.isEmpty()) return true
        val binding = mainLayoutBinding ?: return false
        if (bunsetsuConversionSession == null && !isHenkan.get() &&
            commitChipBar(insertString, requireTouched = false)
        ) {
            setCursorLeftAfterCommitPair(insertString)
            return true
        }
        handleNonEmptyInputEnterKey(suggestionAdapter?.suggestions ?: emptyList(), binding, insertString)
        return inputString.value.isEmpty()
    }

    private fun handleSpaceLongActionSumire(source: SpaceConvertCursorMoveSource) {
        Timber.d("SideKeySpace LongPress: ${cursorMoveMode.value} $isSpaceKeyLongPressed")
        if (switchBunsetsuSplitPattern()) {
            markSpaceConvertLongPressConsumed()
            return
        }
        val insertString = inputString.value
        markSpaceConvertLongPressConsumed()
        if (insertString.isNotEmpty()) {
            mainLayoutBinding?.let {
                if (currentInputModeForSession == InputMode.ModeJapanese) {
                    if (isHenkan.get()) return
                    if (hasConvertedKatakana) {
                        if (isLiveConversionEnable == true) {
                            applyFirstSuggestion(
                                Candidate(
                                    string = insertString.hiraganaToKatakana(),
                                    type = (3).toByte(),
                                    length = insertString.length.toUByte(),
                                    score = 4000
                                )
                            )
                        } else {
                            applyFirstSuggestion(
                                Candidate(
                                    string = insertString,
                                    type = (3).toByte(),
                                    length = insertString.length.toUByte(),
                                    score = 4000
                                )
                            )
                        }
                    } else {
                        if (isLiveConversionEnable == true) {
                            applyFirstSuggestion(
                                Candidate(
                                    string = insertString,
                                    type = (3).toByte(),
                                    length = insertString.length.toUByte(),
                                    score = 4000
                                )
                            )
                        } else {
                            applyFirstSuggestion(
                                Candidate(
                                    string = insertString.hiraganaToKatakana(),
                                    type = (3).toByte(),
                                    length = insertString.length.toUByte(),
                                    score = 4000
                                )
                            )
                        }
                    }
                    hasConvertedKatakana = !hasConvertedKatakana
                }
            }
        } else if (insertString.isEmpty() && stringInTail.get().isEmpty()) {
            enterSpaceConvertCursorMoveMode(source) {
                _cursorMoveMode.update { true }
            }
        }
        Timber.d("SideKeySpace LongPress after: ${cursorMoveMode.value} $isSpaceKeyLongPressed")
    }

    /**
     * 全てのキーボードビューを確実に非表示にする
     */
    private fun hideAllKeyboards() {
        mainLayoutBinding?.apply {
            customLayoutDefault.isVisible = false
            keyboardSymbolView.isVisible = false
            candidatesRowView.isVisible = false
        }
    }

    /**
     * 指定されたキーボードを表示するための統一された関数
     */
    private fun showKeyboard(type: KeyboardType, source: String = "showKeyboard") {
        val resolution = resolveKeyboardForDisplay(
            requestedType = type,
            savedPosition = null,
            source = source,
            applyOrientation = true
        )
        showResolvedKeyboard(resolution.resolvedKeyboard)
    }

    private fun resolveKeyboardForDisplay(
        requestedType: KeyboardType?,
        savedPosition: Int? = null,
        source: String,
        persistNormalizedPosition: Boolean = false,
        applyOrientation: Boolean = true
    ): KeyboardDisplayResolution {
        val requestedFromPosition = if (requestedType == null) {
            savedPosition?.let { keyboardOrder.getOrNull(it) }
        } else {
            requestedType
        }
        val requestedForResolver = if (applyOrientation) {
            requestedFromPosition?.let(::resolveKeyboardTypeForCurrentOrientation)
        } else {
            requestedFromPosition
        }
        val resolution = resolveKeyboardDisplay(
            requested = requestedForResolver,
            keyboardOrder = keyboardOrder,
            savedPosition = savedPosition
        )

        Timber.d(
            "KeyboardDisplayResolver[$source]: requested=$requestedType " +
                    "effectiveRequested=$requestedForResolver " +
                    "savedPosition=$savedPosition savedPositionKeyboard=${resolution.savedPositionKeyboard} " +
                    "keyboardOrder=${resolution.keyboardOrder} resolved=${resolution.resolvedKeyboard} " +
                    "resolvedIndex=${resolution.resolvedIndex}"
        )
        if (resolution.requestedMissingFromOrder) {
            Timber.w(
                "KeyboardDisplayResolver[$source]: requested keyboard ${resolution.requested} " +
                        "is not in keyboardOrder=${resolution.keyboardOrder}; " +
                        "using ${resolution.resolvedKeyboard}"
            )
        }
        if (resolution.savedPositionOutOfRange) {
            Timber.w(
                "KeyboardDisplayResolver[$source]: savedPosition=$savedPosition is out of range " +
                        "for keyboardOrder=${resolution.keyboardOrder}; using ${resolution.resolvedKeyboard}"
            )
        }
        if (resolution.usedEmptyOrderFallback) {
            Timber.w(
                "KeyboardDisplayResolver[$source]: keyboardOrder is empty; " +
                        "falling back to ${KeyboardType.CUSTOM}"
            )
        }
        if (persistNormalizedPosition) {
            persistNormalizedKeyboardPositionIfNeeded(resolution)
        }
        return resolution
    }

    private fun persistNormalizedKeyboardPositionIfNeeded(
        resolution: KeyboardDisplayResolution
    ) {
        if (enableShowLastShownKeyboardInRestart != true) return
        val resolvedIndex = resolution.resolvedIndex ?: return
        if (lastSavedKeyboardPosition == resolvedIndex &&
            !resolution.requestedMissingFromOrder &&
            !resolution.savedPositionOutOfRange
        ) {
            return
        }
        lastSavedKeyboardPosition = resolvedIndex
        appPreference.save_last_used_keyboard_position_preference = resolvedIndex
    }

    private fun showResolvedKeyboard(type: KeyboardType) {
        hideAllKeyboards()
        Timber.d("showKeyboard called: resolved=$type")
        mainLayoutBinding?.apply {
            when (type) {

                KeyboardType.CUSTOM -> {
                    if (!selectInitialCustomKeyboardTab()) {
                        fallbackFromCustomKeyboardIfNeeded()
                        return@apply
                    }
                    if (qwertyMode.value != TenKeyQWERTYMode.Number) {
                        _tenKeyQWERTYMode.update { TenKeyQWERTYMode.Custom }
                    } else {
                        setNumberLayoutTo(customLayoutDefault)
                        //_tenKeyQWERTYMode.update { TenKeyQWERTYMode.Number }
                    }
                    customLayoutDefault.isVisible = true
                    setCurrentInputModeForSession(InputMode.ModeJapanese)
                }
            }
            suggestionRecyclerView.isVisible = true
            renderCurrentKeyboardStateOnActiveSurface()
            refreshBaselineInputBehaviorForCurrentKeyboard("keyboard layout change")
        }
    }

    private fun updateKeyboardLayout() {
        Timber.d("updateKeyboardLayout: ${qwertyMode.value} $currentEnterKeyIndex")
        when (qwertyMode.value) {
            TenKeyQWERTYMode.Custom -> {}

            TenKeyQWERTYMode.Number -> {

            }

        }
        renderCurrentKeyboardStateOnActiveSurface()
    }

    private fun createNewKeyboardLayoutForSumire() {
        Timber.d("updateKeyboardLayout: ${qwertyMode.value} $currentEnterKeyIndex")
        when (qwertyMode.value) {
            TenKeyQWERTYMode.Custom -> {
                when (customKeyboardMode) {
                    KeyboardInputMode.HIRAGANA -> {
                        mainLayoutBinding?.let { mainView ->
                            if (!selectInitialCustomKeyboardTab()) {
                                fallbackFromCustomKeyboardIfNeeded()
                                return@let
                            }
                            mainView.customLayoutDefault.isVisible = true
                            // Re-render the user's layout: English / symbol modes replace it.
                            setCurrentCustomLayoutTo(mainView.customLayoutDefault)
                            setCurrentInputModeForSession(InputMode.ModeJapanese)
                        }
                    }

                    KeyboardInputMode.ENGLISH -> {
                        // necookey: the built-in English layouts were removed. English mode
                        // keeps the user's custom layout on screen.
                        getActiveKeyboardSurface()?.customLayout?.let { flickView ->
                            setCurrentCustomLayoutTo(flickView)
                            flickView.isVisible = true
                        }
                    }

                    KeyboardInputMode.SYMBOLS -> {
                        setCustomLayoutOnActiveSurface(
                            KeyboardDefaultLayouts.createNumberLayout(currentDeleteKeyFlickSettings())
                        )
                    }

                }
            }

            TenKeyQWERTYMode.Number -> {

            }

        }
    }

    private fun switchFlickKeyboardInputMode(mode: KeyboardInputMode) {
        customKeyboardMode = mode
        setCurrentInputModeForSession(
            when (mode) {
                KeyboardInputMode.HIRAGANA -> InputMode.ModeJapanese
                KeyboardInputMode.ENGLISH -> InputMode.ModeEnglish
                KeyboardInputMode.SYMBOLS -> InputMode.ModeNumber
            }
        )
        createNewKeyboardLayoutForSumire()
    }

    private fun cycleFlickKeyboardInputMode() {
        switchFlickKeyboardInputMode(
            when (customKeyboardMode) {
                KeyboardInputMode.HIRAGANA -> KeyboardInputMode.ENGLISH
                KeyboardInputMode.ENGLISH -> KeyboardInputMode.SYMBOLS
                KeyboardInputMode.SYMBOLS -> KeyboardInputMode.HIRAGANA
            }
        )
    }

    private var isCustomLayoutRomajiMode = false
    private var customKeyboardShiftState = CustomKeyboardShiftState.OFF
    private val isCustomLayoutShiftPressed: Boolean
        get() = customKeyboardShiftState == CustomKeyboardShiftState.ONE_SHOT
    private val isCustomLayoutCapLock: Boolean
        get() = customKeyboardShiftState == CustomKeyboardShiftState.LOCKED

    private fun customKeyboardInputModePersistenceKey(layoutId: Long, stableId: String): String {
        return stableId.takeIf { it.isNotBlank() } ?: layoutId.toString()
    }

    private fun resolveInitialCustomKeyboardRomajiMode(
        layoutId: Long,
        stableId: String,
        defaultValue: Boolean
    ): Boolean {
        if (appPreference.remember_custom_keyboard_input_mode_preference != true) {
            return defaultValue
        }
        val key = customKeyboardInputModePersistenceKey(layoutId, stableId)
        return appPreference.getCustomKeyboardLastRomajiMode(key) ?: defaultValue
    }

    private fun persistCurrentCustomKeyboardInputModeIfEnabled() {
        if (appPreference.remember_custom_keyboard_input_mode_preference != true) {
            return
        }
        if (qwertyMode.value != TenKeyQWERTYMode.Custom) {
            return
        }
        val layout = selectedCustomKeyboardLayoutOrNull() ?: return
        val key = customKeyboardInputModePersistenceKey(
            layoutId = layout.layoutId,
            stableId = layout.stableId
        )
        appPreference.saveCustomKeyboardLastRomajiMode(key, isCustomLayoutRomajiMode)
    }

    private fun selectedCustomKeyboardLayoutOrNull(): CustomKeyboardLayout? {
        currentCustomKeyboardStableId
            ?.let { stableId -> resolveCustomKeyboardIndexByStableId(customLayouts, stableId) }
            ?.let { index ->
                currentCustomKeyboardPosition = index
                return customLayouts[index]
            }

        return customLayouts.getOrNull(currentCustomKeyboardPosition)?.also { layout ->
            currentCustomKeyboardStableId = layout.stableId.takeIf { it.isNotBlank() }
        }
    }

    private fun isCurrentCustomKeyboardSelection(layoutId: Long, stableId: String): Boolean {
        val selected = selectedCustomKeyboardLayoutOrNull() ?: return false
        if (stableId.isNotBlank()) {
            return selected.stableId == stableId
        }
        return selected.layoutId == layoutId
    }

    private fun currentCustomKeyboardStableIdCandidate(): String? {
        currentCustomKeyboardStableId
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        customLayouts
            .getOrNull(currentCustomKeyboardPosition)
            ?.stableId
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        return appPreference.last_used_custom_keyboard_stable_id
            ?.takeIf { it.isNotBlank() }
    }

    private fun selectInitialCustomKeyboardTab(): Boolean {
        Timber.d("selectInitialCustomKeyboardTab")
        val initialSelection = resolveInitialCustomKeyboardSelection(
            layouts = customLayouts,
            rememberLast = appPreference.remember_last_custom_keyboard_preference == true,
            savedStableId = appPreference.last_used_custom_keyboard_stable_id
        ) ?: run {
            clearCurrentCustomKeyboardSelection()
            return false
        }
        selectCustomKeyboardTab(
            index = initialSelection.index,
            reason = initialSelection.reason
        )
        return true
    }

    private fun selectCustomKeyboardTab(
        index: Int,
        reason: CustomKeyboardSelectionReason
    ) {
        val layout = customLayouts.getOrNull(index) ?: run {
            Timber.d("selectCustomKeyboardTab: invalid index=$index, size=${customLayouts.size}, reason=$reason")
            return
        }
        currentCustomKeyboardPosition = index
        currentCustomKeyboardStableId = layout.stableId.takeIf { it.isNotBlank() }
        if (shouldPersistCustomKeyboardSelection(
                layout = layout,
                rememberLast = appPreference.remember_last_custom_keyboard_preference == true,
                reason = reason
            )
        ) {
            appPreference.last_used_custom_keyboard_stable_id = layout.stableId
        }
        renderCustomKeyboardLayout(layout)
    }

    private fun renderCustomKeyboardLayout(layout: CustomKeyboardLayout) {
        customKeyboardRenderJob?.cancel()
        customKeyboardRenderJob = scope.launch(Dispatchers.IO) {
            val id = layout.layoutId
            val expectedStableId = layout.stableId
            val dbLayout = runCatching { keyboardRepository.getFullLayout(id).first() }
                .getOrElse {
                    Timber.w(
                        it,
                        "renderCustomKeyboardLayout: layout disappeared id=$id stableId=$expectedStableId"
                    )
                    return@launch
                }
            Timber.d("renderCustomKeyboardLayout: $id $dbLayout")
            val finalLayout = keyboardRepository.convertLayout(dbLayout)
            Timber.d("renderCustomKeyboardLayout: ${dbLayout.isRomaji} ${finalLayout.isRomaji}")
            isCustomLayoutRomajiMode = resolveInitialCustomKeyboardRomajiMode(
                layoutId = id,
                stableId = expectedStableId,
                defaultValue = finalLayout.isRomaji
            )
            customKeyboardShiftState = CustomKeyboardShiftState.OFF
            withContext(Dispatchers.Main) {
                if (!isCurrentCustomKeyboardSelection(layoutId = id, stableId = expectedStableId)) {
                    Timber.d("renderCustomKeyboardLayout: skip stale render id=$id stableId=$expectedStableId")
                    return@withContext
                }
                setCustomLayoutOnAvailableSurfaces(finalLayout)
                syncCustomKeyboardTogglePresentationOnAvailableSurfaces()
                refreshBaselineInputBehaviorForCurrentKeyboard("custom layout input mode loaded")
            }
        }
    }

    private fun clearCurrentCustomKeyboardSelection() {
        currentCustomKeyboardPosition = 0
        currentCustomKeyboardStableId = null
        customKeyboardRenderJob?.cancel()
        customKeyboardRenderJob = null
    }

    /**
     * necookey: set when CUSTOM had to fall back only because the custom layouts were not loaded
     * yet (first frame after process start). Cleared once the layouts arrive and CUSTOM is shown.
     */
    private var pendingCustomKeyboardRecovery = false

    /**
     * The custom keyboard is the only input keyboard. When no custom layout exists (e.g. the user
     * deleted the last one), re-insert the default flick layout; the layouts flow then delivers it
     * and [onCustomKeyboardLayoutsChanged] shows it via pendingCustomKeyboardRecovery.
     */
    private fun fallbackFromCustomKeyboardIfNeeded() {
        if (customLayouts.isEmpty()) {
            pendingCustomKeyboardRecovery = true
            hideAllKeyboards()
            scope.launch(Dispatchers.IO) {
                com.kazumaproject.markdownhelperkeyboard.custom_keyboard.seed.NecookeyDefaultLayoutSeeder
                    .ensureDefaultLayout(applicationContext, keyboardRepository)
            }
        }
    }

    private fun onCustomKeyboardLayoutsChanged(newLayouts: List<CustomKeyboardLayout>) {
        val selectedStableId = currentCustomKeyboardStableIdCandidate()
        val previousIndex = currentCustomKeyboardPosition
        val selection = resolveCustomKeyboardSelectionAfterLayoutsChanged(
            layouts = newLayouts,
            selectedStableId = selectedStableId,
            previousIndex = previousIndex
        )

        customLayouts = newLayouts

        if (selection == null) {
            clearCurrentCustomKeyboardSelection()
            if (appPreference.remember_last_custom_keyboard_preference == true) {
                appPreference.last_used_custom_keyboard_stable_id = ""
            }
            if (qwertyMode.value == TenKeyQWERTYMode.Custom) {
                suggestionAdapter?.updateState(TenKeyQWERTYMode.Custom, emptyList())
                fallbackFromCustomKeyboardIfNeeded()
            } else if (qwertyMode.value == TenKeyQWERTYMode.Number && currentInputType in numberTypes) {
                showNumberKeyboardForCurrentInputType()
            }
            return
        }

        currentCustomKeyboardPosition = selection.index
        currentCustomKeyboardStableId = selection.stableId.takeIf { it.isNotBlank() }

        if (pendingCustomKeyboardRecovery) {
            pendingCustomKeyboardRecovery = false
            if (qwertyMode.value != TenKeyQWERTYMode.Number &&
                inputString.value.isEmpty()
            ) {
                keyboardOrder.indexOf(KeyboardType.CUSTOM)
                    .takeIf { it >= 0 }
                    ?.let { currentKeyboardOrder = it }
                showKeyboard(KeyboardType.CUSTOM, source = "necookey.customLayoutsLoaded")
                return
            }
        }

        val selectedLayout = customLayouts.getOrNull(selection.index) ?: run {
            clearCurrentCustomKeyboardSelection()
            fallbackFromCustomKeyboardIfNeeded()
            return
        }

        if (shouldPersistCustomKeyboardSelection(
                layout = selectedLayout,
                rememberLast = appPreference.remember_last_custom_keyboard_preference == true,
                reason = selection.reason
            )
        ) {
            appPreference.last_used_custom_keyboard_stable_id = selectedLayout.stableId
        }

        if (qwertyMode.value == TenKeyQWERTYMode.Custom) {
            suggestionAdapter?.updateState(TenKeyQWERTYMode.Custom, customLayouts)
            refreshCandidateStripContent()
            renderCustomKeyboardLayout(selectedLayout)
            renderCurrentKeyboardStateOnActiveSurface()
        } else if (qwertyMode.value == TenKeyQWERTYMode.Number && currentInputType in numberTypes) {
            showNumberKeyboardForCurrentInputType()
        }
    }

    private fun moveToCustomKeyboardByStableId(stableId: String) {
        val targetIndex = resolveCustomKeyboardIndexByStableId(customLayouts, stableId) ?: run {
            Timber.d("moveToCustomKeyboardByStableId: target not found stableId=$stableId")
            return
        }
        selectCustomKeyboardTab(
            index = targetIndex,
            reason = CustomKeyboardSelectionReason.MoveToStableId
        )
    }

    private fun updateSumireDakutenKeyForCurrentInput() {
        currentDakutenKeyIndex = 0
        updateDynamicKeyOnActiveSurface("dakuten_toggle_key", currentDakutenKeyIndex)
    }

    private fun setSumireKeyboardEnterKey(index: Int) {
        currentEnterKeyIndex = index
        updateDynamicKeyOnActiveSurface("enter_key", currentEnterKeyIndex)
    }

    private fun setSumireKeyboardSpaceKey(index: Int) {
        currentSpaceKeyIndex = index
        updateDynamicKeyOnActiveSurface("space_convert_key", currentSpaceKeyIndex)
    }

    private fun setSumireKeyboardSwitchNumberAndKatakanaKey(index: Int) {
        currentKatakanaKeyIndex = index
        updateDynamicKeyOnActiveSurface("katakana_toggle_key", currentKatakanaKeyIndex)
    }

    private fun resetSumireKeyboardDakutenMode() {
        currentDakutenKeyIndex = 0
        currentEnterKeyIndex = editorEnterKeyStateIndex()
        currentSpaceKeyIndex = 0
        Timber.d("resetSumireKeyboardDakutenMode called: $currentEnterKeyIndex")
        renderDynamicKeysOnActiveSurface()
    }

    private fun showKeyboardPicker() {
        val inputMethodManager =
            getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        inputMethodManager.showInputMethodPicker()
    }

    private fun launchSettingsActivity(navigationRequest: String) {
        // Create the Intent to launch your MainActivity
        val intent = Intent(this, MainActivity::class.java)

        // Add the flag required to start an Activity from a Service
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // Add the specific request as an extra
        intent.putExtra("openSettingActivity", navigationRequest)

        // Start the activity
        startActivity(intent)
    }

    // ▼▼▼ ADD THIS VARIABLE ▼▼▼
    private var customKeyboardMode = KeyboardInputMode.HIRAGANA

    private fun clearDeleteBufferWithView() {
        appPreference.undo_enable_preference?.let {
            if (it && deletedBuffer.isNotEmpty()) {
                clearDeletedBufferWithoutResetLayout()
                refreshEditHistoryUi()
            }
        }
    }

    private fun setupCustomKeyboardListeners(mainView: MainLayoutBinding) {
        configureFlickKeyboardView(mainView.customLayoutDefault, mainView)
    }

    private fun popupBackgroundColorOrNull(): Int? =
        KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.key
            ?: if (appPreference.key_popup_use_custom_color) appPreference.key_popup_background_color else null

    private fun popupTextColorOrNull(): Int? =
        KeyboardSkinRegistry.find(keyboardSkinId)?.palette?.text
            ?: if (appPreference.key_popup_use_custom_color) appPreference.key_popup_text_color else null

    private fun currentTenKeyPopupViewStyle(): PopupViewStyle {
        return PopupViewStyle(
            sizeScalePercent = if (keyboardSkinId == KeyboardSkinId.DEFAULT) appPreference.tenkey_popup_size_scale_percent ?: 100 else 100,
            textSizeSp = appPreference.tenkey_popup_text_size_sp ?: 28.0f,
            backgroundColor = popupBackgroundColorOrNull(),
            textColor = popupTextColorOrNull(),
            skinId = keyboardSkinId
        )
    }

    private fun currentFlickPopupViewStyleSet(): FlickPopupViewStyleSet {
        return FlickPopupViewStyleSet(
            directional = PopupViewStyle(
                sizeScalePercent = if (keyboardSkinId == KeyboardSkinId.DEFAULT) appPreference.flick_directional_popup_size_scale_percent ?: 100 else 100,
                textSizeSp = appPreference.flick_directional_popup_text_size_sp ?: 28.0f,
                backgroundColor = popupBackgroundColorOrNull(),
                textColor = popupTextColorOrNull(),
                skinId = keyboardSkinId
            ),
            cross = PopupViewStyle(
                sizeScalePercent = if (keyboardSkinId == KeyboardSkinId.DEFAULT) appPreference.flick_cross_popup_size_scale_percent ?: 100 else 100,
                textSizeSp = appPreference.flick_cross_popup_text_size_sp ?: 18.0f,
                backgroundColor = popupBackgroundColorOrNull(),
                textColor = popupTextColorOrNull(),
                skinId = keyboardSkinId
            ),
            standard = PopupViewStyle(
                sizeScalePercent = if (keyboardSkinId == KeyboardSkinId.DEFAULT) appPreference.flick_standard_popup_size_scale_percent ?: 100 else 100,
                textSizeSp = appPreference.flick_standard_popup_text_size_sp ?: 19.0f,
                backgroundColor = popupBackgroundColorOrNull(),
                textColor = popupTextColorOrNull(),
                skinId = keyboardSkinId
            ),
            tfbi = PopupViewStyle(
                sizeScalePercent = if (keyboardSkinId == KeyboardSkinId.DEFAULT) appPreference.flick_tfbi_popup_size_scale_percent ?: 100 else 100,
                textSizeSp = appPreference.flick_tfbi_popup_text_size_sp ?: 20.0f,
                backgroundColor = popupBackgroundColorOrNull(),
                textColor = popupTextColorOrNull(),
                skinId = keyboardSkinId
            )
        )
    }

    private fun configureFlickKeyboardView(
        flickView: FlickKeyboardView,
        mainView: MainLayoutBinding,
    ) {
        refreshAdaptiveKeyShape()
        flickView.refreshAdaptiveVisualMorph()
        flickView.setOnFlickTextPreviewListener(sumireFlickTextPreviewListener)
        flickView.bindRuntimeGestureSettings(runtimeGestureSettingsSource)
        val tfbiPopupPresentationMode = appPreference.flick_tfbi_popup_presentation
        val tfbiFlickStartPositionMode = appPreference.flick_tfbi_flick_start_position
        flickView.setTfbiPopupPresentationMode(tfbiPopupPresentationMode)
        flickView.setTfbiFlickStartPositionMode(tfbiFlickStartPositionMode)
        // Popups anchor to each key's own window.
        flickView.setPopupWindowAnchorProvider(null)
        flickView.applyKeyboardTheme(
            skinId = keyboardSkinId,
            themeMode = keyboardThemeMode ?: "dark",
            currentNightMode = currentNightMode,
            isDynamicColorEnabled = DynamicColors.isDynamicColorAvailable(),
            customBgColor = customThemeBgColor ?: KeyboardColors.BACKGROUND,
            customKeyColor = customThemeKeyColor ?: NormalKeyColors.BACKGROUND,
            customSpecialKeyColor = customThemeSpecialKeyColor ?: SpecialKeyColors.BACKGROUND,
            customKeyTextColor = customThemeKeyTextColor ?: NormalKeyColors.TEXT,
            customSpecialKeyTextColor = customThemeSpecialKeyTextColor ?: SpecialKeyColors.TEXT,
            liquidGlassEnable = liquidGlassThemePreference ?: false,
            customBorderEnable = customKeyBorderEnablePreference ?: false,
            customBorderColor = customKeyBorderEnableColor ?: Color.BLACK,
            liquidGlassKeyAlphaEnable = liquidGlassKeyBlurRadiousPreference ?: 255,
            borderWidth = customKeyBorderWidth ?: 1
        )

        flickView.applyKeySizing(
            keyWidthScalePercent = appPreference.flick_key_width_scale_percent ?: 160,
            keyHeightScalePercent = appPreference.flick_key_height_scale_percent ?: 160,
            iconScalePercent = appPreference.flick_key_icon_scale_percent ?: 80,
            textSizeSp = appPreference.flick_key_text_size_sp ?: 16.0f,
            specialKeyTextSizeSp = appPreference.flick_special_key_text_size_sp ?: 16.0f
        )
        flickView.applyPopupViewStyleSet(currentFlickPopupViewStyleSet())
        applyCurrentFlickGuidePreference(flickView)
        flickView.setFlickGuideTextSizeSp(
            (flickGuideTextSizeSpPreference ?: 9).coerceIn(6, 16).toFloat()
        )
        flickView.setFlickGuideMaxCodePoints(
            (flickGuideMaxCharactersPreference ?: 1).coerceIn(1, 4)
        )

        flickView.setOnKeyboardActionListener(object :
            com.kazumaproject.custom_keyboard.view.FlickKeyboardView.OnKeyboardActionListener {

            override fun onPress(action: KeyAction) {
                if (isKeyboardLayoutEditModeActive()) return
                if (action == KeyAction.DoNothing) return
            }

            override fun onLongPressActionCanceled(action: KeyAction) {
                // Rebuilding an inactive pane also emits cancellation; it is not an input gesture.
                cancelOngoingLongPressForAction(action)
            }

            override fun onActionLongPress(action: KeyAction) {
                if (isKeyboardLayoutEditModeActive()) return
                if (action != KeyAction.DoNothing) {
                    clearDeleteBufferWithView()
                }
                Timber.d("onActionLongPress: $action")
                when (action) {
                    KeyAction.DoNothing -> Unit
                    KeyAction.Backspace -> {}
                    KeyAction.ChangeInputMode -> cycleFlickKeyboardInputMode()

                    KeyAction.Convert -> {
                        val insertString = inputString.value
                        if (switchBunsetsuSplitPattern()) {
                            markSpaceConvertLongPressConsumed()
                            return
                        }
                        markSpaceConvertLongPressConsumed()
                        if (insertString.isEmpty()) {
                            enterSpaceConvertCursorMoveMode(
                                SpaceConvertCursorMoveSource.SumireCustomConvert
                            ) {
                                flickView.setCursorMode(true)
                            }
                        } else {
                            // 入力中の変換キー長押し: 文節パターンを切り替えられなければ、カタカナ⇔ひらがなの切り替え等
                            // （旧「スペース長押しでカーソル移動」スイッチ conversion_key_swipe_cursor_move_preference の
                            // 既定オフと同じ動作。2026-10-30 にスイッチを削除してこの動作に固定）
                            handleSpaceLongActionSumire(
                                SpaceConvertCursorMoveSource.SumireCustomConvert
                            )
                        }
                    }

                    KeyAction.Space -> {
                        // 入力中なら見えている変換をそのまま確定してから、未入力のときと同じカーソル移動モードへ
                        markSpaceConvertLongPressConsumed()
                        if (!commitComposingForSpaceCursorMove()) return
                        enterSpaceConvertCursorMoveMode(
                            SpaceConvertCursorMoveSource.SumireCustomSpace
                        ) {
                            flickView.setCursorMode(true)
                        }
                    }

                    KeyAction.Copy -> {

                    }

                    KeyAction.Cut -> {}

                    KeyAction.Delete -> {
                        handleDeleteLongPress()
                    }

                    KeyAction.NewLine, KeyAction.Enter, KeyAction.Confirm -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (insertString.isNotEmpty()) {
                            handleNonEmptyInputEnterKey(suggestions, mainView, insertString)
                        } else {
                            handleEmptyInputEnterKey(mainView)
                        }
                    }

                    is KeyAction.InputText -> {
                        if (action.text == "^_^") {
                            val insertString = inputString.value
                            Timber.d("InputText: emoji: $insertString")
                            if (insertString.isNotEmpty()) {
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickTop()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            } else {
                                _keyboardSymbolViewState.value = SymbolKeyboardState(
                                    isShown = !_keyboardSymbolViewState.value.isShown
                                )
                                stringInTail.set("")
                                finishComposingText()
                                setComposingText("", 0)
                            }
                        }
                    }

                    KeyAction.MoveCursorLeft -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        cancelLeftLongPress()
                        cancelRightLongPress()
                        handleLeftLongPress()
                        leftCursorKeyLongKeyPressed.set(true)
                        if (selectMode.value) {
                            clearDeletedBufferWithoutResetLayout()
                        } else {
                            if (moveFocusedBunsetsuSegment(delta = -1)) {
                            } else if (isHenkan.get()) {
                                handleDeleteKeyInHenkan(suggestions, insertString)
                            } else {
                                clearDeletedBuffer()
                            }
                        }
                        refreshEditHistoryUi()
                    }

                    KeyAction.MoveCursorRight -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        cancelLeftLongPress()
                        cancelRightLongPress()
                        handleRightLongPress()
                        rightCursorKeyLongKeyPressed.set(true)
                        if (selectMode.value) {
                            clearDeletedBufferWithoutResetLayout()
                        } else {
                            if (moveFocusedBunsetsuSegment(delta = 1)) {
                            } else if (isHenkan.get()) {
                                handleJapaneseModeSpaceKey(
                                    mainView, suggestions, insertString
                                )
                            } else {
                                clearDeletedBuffer()
                            }
                        }
                        refreshEditHistoryUi()
                    }

                    KeyAction.Paste -> {}
                    KeyAction.SelectAll -> {}
                    KeyAction.SelectLeft -> {}
                    KeyAction.SelectRight -> {}
                    KeyAction.ShowEmojiKeyboard -> {}

                    KeyAction.SwitchToNextIme -> {
                        showListPopup()
                    }

                    KeyAction.ToggleCase -> {}
                    KeyAction.ToggleDakuten -> {}
                    KeyAction.ToggleDakutenOnly -> {}
                    KeyAction.ToggleHandakutenOnly -> {}
                    KeyAction.SwitchToEnglishLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.ENGLISH)

                    KeyAction.SwitchToKanaLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.HIRAGANA)

                    KeyAction.SwitchToNumberLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.SYMBOLS)

                    KeyAction.ShiftKey -> {}
                    KeyAction.MoveCustomKeyboardTab -> {}
                    is KeyAction.MoveToCustomKeyboard -> {}
                    KeyAction.ToggleKatakana -> {}
                    KeyAction.DeleteUntilSymbol -> {}
                    KeyAction.MoveCursorDown -> {
                        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
                            refreshEditHistoryUi()
                        }
                    }

                    KeyAction.MoveCursorUp -> {
                        if (cycleFocusedBunsetsuCandidate(delta = -1)) {
                            refreshEditHistoryUi()
                        }
                    }

                    KeyAction.Cancel -> {}
                    KeyAction.VoiceInput -> {}
                    is KeyAction.Text -> Unit
                    KeyAction.DeleteAfterCursorUntilSymbol -> {}
                    KeyAction.UndoLastDelete -> {}
                    KeyAction.SwitchRomajiEnglish -> {}
                    KeyAction.ForceNewLine -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (insertString.isEmpty()) {
                            forceNewLine(mainView)
                        } else {
                            handleNonEmptyInputEnterKey(suggestions, mainView, insertString)
                        }
                    }

                    KeyAction.SwitchDirectMode -> {}
                    KeyAction.CapLockKey -> {}
                    KeyAction.ForceHalfWidthSpace -> {}
                    KeyAction.ForceFullWidthSpace -> {}
                    KeyAction.DeleteAfterCursor -> {}
                    KeyAction.CommitAndInsertSpace -> {}
                }
            }

            override fun onActionUpAfterLongPress(action: KeyAction) {
                if (isKeyboardLayoutEditModeActive()) return
                Timber.d("onActionUpAfterLongPress: $action")
                when (action) {
                    KeyAction.DoNothing -> Unit
                    KeyAction.Backspace -> {}
                    KeyAction.ChangeInputMode -> {}
                    KeyAction.Confirm -> {}
                    KeyAction.Convert, KeyAction.Space -> {
                        isSpaceKeyLongPressed = false
                    }

                    KeyAction.Copy -> {}
                    KeyAction.Cut -> {}
                    KeyAction.Delete -> {
                        stopDeleteLongPress()
                    }

                    KeyAction.Enter -> {}
                    is KeyAction.InputText -> {}
                    KeyAction.MoveCursorLeft -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                    }

                    KeyAction.MoveCursorRight -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                    }

                    KeyAction.NewLine -> {}
                    KeyAction.Paste -> {}
                    KeyAction.SelectAll -> {}
                    KeyAction.SelectLeft -> {}
                    KeyAction.SelectRight -> {}
                    KeyAction.ShowEmojiKeyboard -> {}
                    KeyAction.SwitchToNextIme -> {}
                    KeyAction.ToggleCase -> {}
                    KeyAction.ToggleDakuten -> {}
                    KeyAction.ToggleDakutenOnly -> {}
                    KeyAction.ToggleHandakutenOnly -> {}
                    KeyAction.SwitchToEnglishLayout -> {}
                    KeyAction.SwitchToKanaLayout -> {}
                    KeyAction.SwitchToNumberLayout -> {}
                    KeyAction.ShiftKey -> {}
                    KeyAction.MoveCustomKeyboardTab -> {}
                    is KeyAction.MoveToCustomKeyboard -> {}
                    KeyAction.ToggleKatakana -> {}
                    KeyAction.DeleteUntilSymbol -> {}
                    KeyAction.MoveCursorDown -> {}
                    KeyAction.MoveCursorUp -> {}
                    KeyAction.Cancel -> {
                        stopDeleteLongPress()
                        cancelLeftLongPress()
                        cancelRightLongPress()
                    }

                    KeyAction.VoiceInput -> {}
                    is KeyAction.Text -> Unit
                    KeyAction.DeleteAfterCursorUntilSymbol -> {}
                    KeyAction.UndoLastDelete -> {}
                    KeyAction.ForceNewLine -> {}
                    KeyAction.SwitchDirectMode -> {}
                    KeyAction.SwitchRomajiEnglish -> {}
                    KeyAction.CapLockKey -> {}
                    KeyAction.ForceHalfWidthSpace -> {
                        handleForceHalfWidthSpaceOrConvert(
                            mainView)
                    }

                    KeyAction.ForceFullWidthSpace -> {
                        handleForceFullWidthSpaceOrConvert(
                            mainView)
                    }
                    KeyAction.DeleteAfterCursor -> {}
                    KeyAction.CommitAndInsertSpace -> {}
                }
            }

            override fun onFlickDirectionChanged(direction: FlickDirection) {
                if (isKeyboardLayoutEditModeActive()) return
                Timber.d("onFlickDirectionChanged: $direction")
            }

            override fun onFlickActionLongPress(action: KeyAction) {
                if (isKeyboardLayoutEditModeActive()) return
                Timber.d("onFlickActionLongPress: $action")
                when (action) {
                    KeyAction.DoNothing -> Unit
                    KeyAction.Backspace -> {}
                    KeyAction.ChangeInputMode -> {}
                    KeyAction.Confirm -> {}
                    KeyAction.Convert -> {
                        if (switchBunsetsuSplitPattern()) {
                            markSpaceConvertLongPressConsumed()
                            return
                        }
                        markSpaceConvertLongPressConsumed()
                        handleSpaceLongActionSumire(
                            SpaceConvertCursorMoveSource.SumireCustomFlickConvert
                        )
                    }

                    KeyAction.Copy -> {
                        copyAction()
                    }

                    KeyAction.Cut -> {
                        cutAction()
                    }

                    KeyAction.Delete -> {
                        handleDeleteLongPress()
                    }

                    KeyAction.Enter -> {}
                    is KeyAction.InputText -> {}
                    KeyAction.MoveCursorLeft -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                        handleLeftLongPress()
                        leftCursorKeyLongKeyPressed.set(true)
                        if (selectMode.value) {
                            clearDeletedBufferWithoutResetLayout()
                        } else {
                            clearDeletedBuffer()
                        }
                        refreshEditHistoryUi()
                    }

                    KeyAction.MoveCursorRight -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                        handleRightLongPress()
                        rightCursorKeyLongKeyPressed.set(true)
                        if (selectMode.value) {
                            clearDeletedBufferWithoutResetLayout()
                        } else {
                            clearDeletedBuffer()
                        }
                        refreshEditHistoryUi()
                    }

                    KeyAction.NewLine -> {}
                    KeyAction.Paste -> {
                        pasteAction()
                    }

                    KeyAction.SelectAll -> {
                        selectAllText()
                    }

                    KeyAction.SelectLeft -> {}
                    KeyAction.SelectRight -> {}
                    KeyAction.ShowEmojiKeyboard -> {}
                    KeyAction.Space -> {
                        // 入力中なら見えている変換をそのまま確定してから、未入力のときと同じカーソル移動モードへ
                        markSpaceConvertLongPressConsumed()
                        if (!commitComposingForSpaceCursorMove()) return
                        enterSpaceConvertCursorMoveMode(
                            SpaceConvertCursorMoveSource.SumireCustomFlickSpace
                        ) {
                            flickView.setCursorMode(true)
                        }
                    }

                    KeyAction.SwitchToNextIme -> {
                        showListPopup()
                    }

                    KeyAction.ToggleCase -> {
                        dakutenSmallActionForSumire()
                    }

                    KeyAction.ToggleDakuten -> {
                        dakutenSmallActionForSumire()
                    }

                    KeyAction.ToggleDakutenOnly -> {}

                    KeyAction.ToggleHandakutenOnly -> {}

                    KeyAction.SwitchToEnglishLayout -> {}
                    KeyAction.SwitchToKanaLayout -> {}
                    KeyAction.SwitchToNumberLayout -> {}
                    KeyAction.ShiftKey -> {}
                    KeyAction.MoveCustomKeyboardTab -> {}
                    is KeyAction.MoveToCustomKeyboard -> {}
                    KeyAction.ToggleKatakana -> {}
                    KeyAction.DeleteUntilSymbol -> {}
                    KeyAction.MoveCursorDown -> {

                    }

                    KeyAction.MoveCursorUp -> {}
                    KeyAction.Cancel -> {}
                    KeyAction.VoiceInput -> {}
                    is KeyAction.Text -> Unit
                    KeyAction.DeleteAfterCursorUntilSymbol -> {}
                    KeyAction.UndoLastDelete -> {}
                    KeyAction.ForceNewLine -> {}
                    KeyAction.SwitchDirectMode -> {}
                    KeyAction.SwitchRomajiEnglish -> {}
                    KeyAction.CapLockKey -> {}
                    KeyAction.ForceHalfWidthSpace -> {}
                    KeyAction.ForceFullWidthSpace -> {}
                    KeyAction.DeleteAfterCursor -> {}
                    KeyAction.CommitAndInsertSpace -> {}
                }
            }

            override fun onFlickActionUpAfterLongPress(action: KeyAction, isFlick: Boolean) {
                if (isKeyboardLayoutEditModeActive()) return
                Timber.d("onFlickActionUpAfterLongPress: $action $isFlick")
                when (action) {
                    KeyAction.DoNothing -> Unit
                    KeyAction.Backspace -> {}
                    KeyAction.ChangeInputMode -> {}
                    KeyAction.Confirm -> {}
                    KeyAction.Copy -> {}
                    KeyAction.Cut -> {}
                    KeyAction.Delete -> {
                        stopDeleteLongPress()
                    }

                    KeyAction.Enter -> {}
                    is KeyAction.InputText -> {
                        when (action.text) {
                            "ひらがな小文字" -> {
                                val insertString = inputString.value
                                if (insertString.isEmpty()) return
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickTop()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            }

                            "濁点" -> {
                                val insertString = inputString.value
                                if (insertString.isEmpty()) return
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickLeft()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            }

                            "半濁点" -> {
                                val insertString = inputString.value
                                if (insertString.isEmpty()) return
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickRight()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            }

                        }
                    }

                    KeyAction.MoveCursorLeft -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                    }

                    KeyAction.MoveCursorRight -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                    }

                    KeyAction.NewLine -> {}
                    KeyAction.Paste -> {}
                    KeyAction.SelectAll -> {}
                    KeyAction.SelectLeft -> {}
                    KeyAction.SelectRight -> {}
                    KeyAction.ShowEmojiKeyboard -> {}
                    KeyAction.Convert, KeyAction.Space -> {
                        flickView.setCursorMode(false)
                        if (shouldSuppressSpaceConvertTapAfterLongPress()) {
                            return
                        }
                        isSpaceKeyLongPressed = false
                        if (inputString.value.isEmpty()) {
                            val isHankaku = hankakuPreference == true
                            val insertString = inputString.value
                            val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                            if (isHankaku) {
                                if (isFlick) {
                                    handleSpaceKeyClick(false, insertString, suggestions, mainView)
                                } else {
                                    handleSpaceKeyClick(true, insertString, suggestions, mainView)
                                }
                            } else {
                                if (isFlick) {
                                    handleSpaceKeyClick(true, insertString, suggestions, mainView)
                                } else {
                                    handleSpaceKeyClick(false, insertString, suggestions, mainView)
                                }
                            }
                        }
                    }

                    KeyAction.SwitchToNextIme -> {}
                    KeyAction.ToggleCase -> {
                        dakutenSmallActionForSumire()
                    }

                    KeyAction.ToggleDakuten -> {
                        dakutenSmallActionForSumire()
                    }

                    KeyAction.ToggleDakutenOnly -> {
                        toggleDakutenOnlyForCustomKeyboard()
                    }

                    KeyAction.ToggleHandakutenOnly -> {
                        toggleHandakutenOnlyForCustomKeyboard()
                    }

                    KeyAction.SwitchToEnglishLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.ENGLISH)

                    KeyAction.SwitchToKanaLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.HIRAGANA)

                    KeyAction.SwitchToNumberLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.SYMBOLS)

                    KeyAction.ShiftKey -> {
                        handleCustomKeyboardShiftTap()
                    }

                    KeyAction.MoveCustomKeyboardTab -> {
                        scope.launch {
                            if (customLayouts.isNotEmpty()) {
                                val position =
                                    (currentCustomKeyboardPosition + 1) % customLayouts.size
                                selectCustomKeyboardTab(
                                    index = position,
                                    reason = CustomKeyboardSelectionReason.UserNextTab
                                )
                            }
                        }
                    }

                    is KeyAction.MoveToCustomKeyboard -> {
                        moveToCustomKeyboardByStableId(action.stableId)
                    }

                    KeyAction.ToggleKatakana -> {
                        when (countToggleKatakana) {
                            0 -> {
                                _inputString.update {
                                    it.hiraganaToKatakana()
                                }
                                countToggleKatakana++
                            }

                            1 -> {
                                _inputString.update {
                                    it.toHankakuKatakana()
                                }
                                countToggleKatakana++
                            }

                            2 -> {
                                _inputString.update {
                                    it.toHiragana()
                                }
                                countToggleKatakana = 0
                            }
                        }
                    }

                    KeyAction.DeleteUntilSymbol -> {
                        if (isDeleteLeftFlickPreference == true) {
                            val insertString = inputString.value
                            deleteWordOrSymbolsBeforeCursor(insertString)
                        }
                        stopDeleteLongPress()
                    }

                    KeyAction.DeleteAfterCursorUntilSymbol -> {
                        if (isDeleteUpFlickPreference == true) {
                            val insertString = inputString.value
                            deleteWordOrSymbolsAfterCursor(insertString)
                        }
                        stopDeleteLongPress()
                    }

                    KeyAction.UndoLastDelete -> {
                        if (isDeleteDownFlickPreference == true) {
                            undoLastHistoryEntry()
                        }
                        stopDeleteLongPress()
                    }

                    KeyAction.MoveCursorDown -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                        val insertString = inputString.value
                        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
                        } else if (insertString.isEmpty() && stringInTail.get().isEmpty()) {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_DOWN)
                        }
                    }

                    KeyAction.MoveCursorUp -> {
                        cancelLeftLongPress()
                        cancelRightLongPress()
                        val insertString = inputString.value
                        if (cycleFocusedBunsetsuCandidate(delta = -1)) {
                        } else if (insertString.isEmpty() && stringInTail.get().isEmpty()) {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_UP)
                        }
                    }

                    KeyAction.Cancel -> {
                        stopDeleteLongPress()
                        cancelLeftLongPress()
                        cancelRightLongPress()
                    }

                    KeyAction.VoiceInput -> {}
                    is KeyAction.Text -> Unit
                    KeyAction.ForceNewLine -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (insertString.isEmpty()) {
                            forceNewLine(mainView)
                        } else {
                            handleNonEmptyInputEnterKey(suggestions, mainView, insertString)
                        }
                    }

                    KeyAction.SwitchDirectMode -> {}

                    KeyAction.SwitchRomajiEnglish -> {
                        isCustomLayoutRomajiMode = !isCustomLayoutRomajiMode
                        persistCurrentCustomKeyboardInputModeIfEnabled()
                        Handler(mainLooper).post {
                            getActiveKeyboardSurface()?.customLayout?.updateKeyIconByAction(
                                KeyAction.SwitchRomajiEnglish,
                                if (isCustomLayoutRomajiMode) com.kazumaproject.core.R.drawable.language_japanese_kana_left_bold_24px
                                else com.kazumaproject.core.R.drawable.language_japanese_kana_right_bold_24px
                            )
                        }
                    }

                    KeyAction.CapLockKey -> {
                        handleCustomKeyboardCapsLockTap()
                    }

                    KeyAction.ForceHalfWidthSpace -> {
                        handleForceHalfWidthSpaceOrConvert(
                            mainView)
                    }

                    KeyAction.ForceFullWidthSpace -> {
                        handleForceFullWidthSpaceOrConvert(
                            mainView)
                    }

                    KeyAction.DeleteAfterCursor -> {}
                    KeyAction.CommitAndInsertSpace -> {}
                }
            }

            override fun onAction(action: KeyAction, isFlick: Boolean) {
                if (isKeyboardLayoutEditModeActive()) return

                Timber.d("onAction: $action $isFlick")
                if (!shouldPreserveDeleteHistoryForAction(action)) {
                    clearDeleteBufferWithView()
                }
                when (action) {
                    KeyAction.DoNothing -> Unit
                    is KeyAction.Text -> {
                        val text = action.text
                        Timber.d("onAction Text: [$text] [${qwertyMode.value}] [$isDefaultRomajiHenkanMap]")
                        when (qwertyMode.value) {
                            TenKeyQWERTYMode.Custom -> {
                                if (text.isEmpty()) return
                                val shiftedText = applyCustomLayoutShiftAndCapLock(text)
                                if (dispatchDirectTextIfNeeded(shiftedText)) {
                                    consumeCustomKeyboardOneShotShift()
                                    return
                                }
                                if (text.length == 1) {
                                    if (isCustomLayoutRomajiMode) {
                                        val insertString = inputString.value
                                        val sb = StringBuilder()
                                        sb.append(insertString).append(text)
                                        romajiConverter?.let { converter ->
                                            if (isDefaultRomajiHenkanMap) {
                                                if (!isCustomLayoutShiftPressed && !isCustomLayoutCapLock) {
                                                    _inputString.update {
                                                        converter.convertCustomLayout(
                                                            sb.toString()
                                                        )
                                                    }
                                                } else {
                                                    _inputString.update {
                                                        applyCustomLayoutShiftAndCapLock(
                                                            sb.toString()
                                                        )
                                                    }
                                                }

                                            } else {
                                                _inputString.update {
                                                    applyCustomLayoutShiftAndCapLock(
                                                        customRomajiScreenConverter?.convert(sb.toString())
                                                            ?: sb.toString()
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        handleCustomKeyboardText(
                                            shiftedText,
                                            mainView,
                                            isFlick
                                        )
                                    }

                                } else {
                                    if (isCustomLayoutRomajiMode) {
                                        val insertString = inputString.value
                                        val sb = StringBuilder()
                                        sb.append(insertString).append(shiftedText)
                                        romajiConverter?.let { converter ->
                                            if (isDefaultRomajiHenkanMap) {
                                                _inputString.update {
                                                    converter.convertCustomLayout(sb.toString())
                                                }
                                            } else {
                                                _inputString.update {
                                                    customRomajiScreenConverter?.convert(sb.toString())
                                                        ?: sb.toString()
                                                }
                                            }
                                        }
                                    } else {
                                        val insertString = inputString.value
                                        val sb = StringBuilder()
                                        sb.append(insertString).append(shiftedText)
                                        _inputString.update { sb.toString() }
                                    }
                                }
                                consumeCustomKeyboardOneShotShift()
                            }

                            TenKeyQWERTYMode.Number -> {
                                handleOnKeyForSumire(text, mainView, isFlick)
                            }

                            else -> {}
                        }
                    }

                    is KeyAction.InputText -> {
                        when (action.text) {
                            "^_^" -> {
                                val insertString = inputString.value
                                Timber.d("InputText: emoji: $insertString")
                                if (insertString.isNotEmpty()) {
                                    val sb = StringBuilder()
                                    val c = insertString.last()
                                    c.getDakutenFlickTop()?.let { dakutenChar ->
                                        setStringBuilderForConvertStringInHiragana(
                                            dakutenChar, sb, insertString
                                        )
                                    }
                                } else {
                                    _keyboardSymbolViewState.value = SymbolKeyboardState(
                                        isShown = !_keyboardSymbolViewState.value.isShown
                                    )
                                    stringInTail.set("")
                                    finishComposingText()
                                    setComposingText("", 0)
                                }
                            }

                            ":", "-" -> {
                                if (dispatchDirectTextIfNeeded(action.text)) return
                                val insertString = inputString.value
                                val sb = StringBuilder()
                                sb.append(insertString).append(action.text)
                                _inputString.update {
                                    sb.toString()
                                }
                            }

                            "ひらがな小文字" -> {
                                val insertString = inputString.value
                                if (insertString.isEmpty()) return
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickTop()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            }

                            "濁点" -> {
                                val insertString = inputString.value
                                if (insertString.isEmpty()) return
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickLeft()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            }

                            "半濁点" -> {
                                val insertString = inputString.value
                                if (insertString.isEmpty()) return
                                val sb = StringBuilder()
                                val c = insertString.last()
                                c.getDakutenFlickRight()?.let { dakutenChar ->
                                    setStringBuilderForConvertStringInHiragana(
                                        dakutenChar, sb, insertString
                                    )
                                }
                            }

                        }
                    }

                    KeyAction.SwitchToNextIme -> {
                        if (!onKeyboardSwitchLongPressUp) {
                            learnVisibleComposingAsAccepted("keyboard_switch")
                            switchNextKeyboard()
                            _inputString.update { "" }
                            finishComposingText()
                            setComposingText("", 0)
                        }
                    }

                    KeyAction.ChangeInputMode -> cycleFlickKeyboardInputMode()

                    KeyAction.Delete -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        handleDeleteKeyTap(insertString, suggestions)
                        stopDeleteLongPress()
                    }

                    KeyAction.CommitAndInsertSpace -> {
                        handleCommitAndInsertSpace()
                    }

                    KeyAction.ForceNewLine -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (insertString.isEmpty()) {
                            forceNewLine(mainView)
                        } else {
                            handleNonEmptyInputEnterKey(suggestions, mainView, insertString)
                        }
                    }

                    KeyAction.NewLine, KeyAction.Enter, KeyAction.Confirm -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (insertString.isNotEmpty()) {
                            handleNonEmptyInputEnterKey(suggestions, mainView, insertString)
                        } else {
                            handleEmptyInputEnterKey(mainView)
                        }
                    }

                    KeyAction.Convert, KeyAction.Space -> {
                        if (shouldSuppressSpaceConvertTapAfterLongPress()) {
                            return
                        }
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (cursorMoveMode.value) {
                            _cursorMoveMode.update { false }
                        } else {
                            if (!isSpaceKeyLongPressed) {
                                if (isFlick && cycleFocusedBunsetsuCandidate(delta = -1)) {
                                } else {
                                    val isHankaku = hankakuPreference == true
                                    if (isHankaku) {
                                        if (isFlick) {
                                            handleSpaceKeyClick(
                                                false, insertString, suggestions, mainView
                                            )
                                        } else {
                                            handleSpaceKeyClick(
                                                true, insertString, suggestions, mainView
                                            )
                                        }
                                    } else {
                                        if (isFlick) {
                                            handleSpaceKeyClick(
                                                true, insertString, suggestions, mainView
                                            )
                                        } else {
                                            handleSpaceKeyClick(
                                                false, insertString, suggestions, mainView
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        isSpaceKeyLongPressed = false
                    }

                    KeyAction.MoveCursorLeft -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (!leftCursorKeyLongKeyPressed.get()) {
                            if (handleBunsetsuArrowTap(delta = -1)) {
                            } else if (isHenkan.get()) {
                                handleDeleteKeyInHenkan(suggestions, insertString)
                            } else {
                                handleLeftCursor(GestureType.Tap, insertString)
                            }
                        }
                        cancelRightLongPress()
                        cancelLeftLongPress()
                    }

                    KeyAction.MoveCursorRight -> {
                        val insertString = inputString.value
                        val suggestions = suggestionAdapter?.suggestions ?: emptyList()
                        if (!rightCursorKeyLongKeyPressed.get()) {
                            if (handleBunsetsuArrowTap(delta = 1)) {
                            } else if (isHenkan.get()) {
                                handleJapaneseModeSpaceKey(
                                    mainView, suggestions, insertString
                                )
                            } else {
                                actionInRightKeyPressed(GestureType.Tap, insertString)
                            }
                        }
                        cancelRightLongPress()
                        cancelLeftLongPress()
                    }

                    KeyAction.Backspace -> {}
                    KeyAction.Cut -> {
                        cutAction()
                    }
                    KeyAction.Copy -> {
                        copyAction()
                    }

                    KeyAction.Paste -> {
                        pasteAction()
                    }

                    KeyAction.SelectAll -> {
                        selectAllText()
                    }

                    KeyAction.SelectLeft -> {}
                    KeyAction.SelectRight -> {}
                    KeyAction.ShowEmojiKeyboard -> {
                        toggleEmojiKeyboard()
                    }

                    KeyAction.ToggleCase -> {
                        dakutenSmallActionForSumire()
                    }

                    KeyAction.ToggleDakuten -> {
                        dakutenSmallActionForSumire()
                    }

                    KeyAction.ToggleDakutenOnly -> {
                        toggleDakutenOnlyForCustomKeyboard()
                    }

                    KeyAction.ToggleHandakutenOnly -> {
                        toggleHandakutenOnlyForCustomKeyboard()
                    }

                    KeyAction.SwitchToEnglishLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.ENGLISH)

                    KeyAction.SwitchToKanaLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.HIRAGANA)

                    KeyAction.SwitchToNumberLayout -> switchFlickKeyboardInputMode(KeyboardInputMode.SYMBOLS)

                    KeyAction.ShiftKey -> {
                        handleCustomKeyboardShiftTap()
                    }

                    KeyAction.SwitchDirectMode -> {}

                    KeyAction.CapLockKey -> {
                        handleCustomKeyboardCapsLockTap()
                    }

                    KeyAction.SwitchRomajiEnglish -> {
                        isCustomLayoutRomajiMode = !isCustomLayoutRomajiMode
                        persistCurrentCustomKeyboardInputModeIfEnabled()
                        Handler(mainLooper).post {
                            getActiveKeyboardSurface()?.customLayout?.updateKeyIconByAction(
                                KeyAction.SwitchRomajiEnglish,
                                if (isCustomLayoutRomajiMode) com.kazumaproject.core.R.drawable.language_japanese_kana_left_bold_24px
                                else com.kazumaproject.core.R.drawable.language_japanese_kana_right_bold_24px
                            )
                        }
                    }

                    KeyAction.MoveCustomKeyboardTab -> {
                        scope.launch {
                            if (customLayouts.isNotEmpty()) {
                                val position =
                                    (currentCustomKeyboardPosition + 1) % customLayouts.size
                                selectCustomKeyboardTab(
                                    index = position,
                                    reason = CustomKeyboardSelectionReason.UserNextTab
                                )
                            }
                        }
                    }

                    is KeyAction.MoveToCustomKeyboard -> {
                        moveToCustomKeyboardByStableId(action.stableId)
                    }

                    KeyAction.ToggleKatakana -> {
                        when (countToggleKatakana) {
                            0 -> {
                                _inputString.update {
                                    it.hiraganaToKatakana()
                                }
                                countToggleKatakana++
                            }

                            1 -> {
                                _inputString.update {
                                    it.toHankakuKatakana()
                                }
                                countToggleKatakana++
                            }

                            2 -> {
                                _inputString.update {
                                    it.toHiragana()
                                }
                                countToggleKatakana = 0
                            }
                        }
                    }

                    KeyAction.DeleteUntilSymbol -> {
                        if (isDeleteLeftFlickPreference == true) {
                            val insertString = inputString.value
                            deleteWordOrSymbolsBeforeCursor(insertString)
                        }
                    }

                    KeyAction.DeleteAfterCursorUntilSymbol -> {
                        val insertString = inputString.value
                        deleteWordOrSymbolsAfterCursor(insertString)
                    }

                    KeyAction.DeleteAfterCursor -> {
                        handleDeleteAfterCursor()
                    }

                    KeyAction.UndoLastDelete -> {
                        if (isDeleteDownFlickPreference == true) {
                            undoLastHistoryEntry()
                        }
                    }

                    KeyAction.MoveCursorDown -> {
                        val insertString = inputString.value
                        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
                        } else if (insertString.isEmpty() && stringInTail.get().isEmpty()) {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_DOWN)
                        }
                    }

                    KeyAction.MoveCursorUp -> {
                        val insertString = inputString.value
                        if (cycleFocusedBunsetsuCandidate(delta = -1)) {
                        } else if (insertString.isEmpty() && stringInTail.get().isEmpty()) {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_UP)
                        }
                    }

                    KeyAction.Cancel -> {}
                    KeyAction.VoiceInput -> {
                        startVoiceInput(mainView)
                    }

                    KeyAction.ForceHalfWidthSpace -> {
                        handleForceHalfWidthSpaceOrConvert(
                            mainView)
                    }

                    KeyAction.ForceFullWidthSpace -> {
                        handleForceFullWidthSpaceOrConvert(
                            mainView)
                    }

                    KeyAction.CommitAndInsertSpace -> {}
                }
            }
        })
    }

    private fun handleCustomKeyboardShiftTap() {
        customKeyboardShiftState = customKeyboardShiftState.onShiftTap()
        Handler(mainLooper).post(::syncCustomKeyboardTogglePresentationOnAvailableSurfaces)
    }

    private fun handleCustomKeyboardCapsLockTap() {
        customKeyboardShiftState = customKeyboardShiftState.onCapsLockTap()
        Handler(mainLooper).post(::syncCustomKeyboardTogglePresentationOnAvailableSurfaces)
    }

    private fun consumeCustomKeyboardOneShotShift() {
        val consumedState = customKeyboardShiftState.consumeOneShot()
        if (consumedState == customKeyboardShiftState) return
        customKeyboardShiftState = consumedState
        Handler(mainLooper).post(::syncCustomKeyboardTogglePresentationOnAvailableSurfaces)
    }

    private fun applyCustomLayoutShiftAndCapLock(text: String): String {
        return customKeyboardShiftState.transformAsciiLetters(text)
    }

    private fun renderCustomKeyboardComposingText(string: String) {
        applyRawComposingFallback(string)
    }

    private fun handleCustomKeyboardText(
        text: String,
        mainView: MainLayoutBinding,
        isFlick: Boolean
    ) {
        if (dispatchDirectTextIfNeeded(text)) return
        if (applyPendingFlickTextMutation(text, isFlick)) return
        if (text.length == 1) {
            handleFlick(text.first(), inputString.value, StringBuilder(), mainView)
        } else {
            _inputString.update { it + text }
        }
    }

    private fun handleOnKeyForSumire(
        text: String, mainView: MainLayoutBinding, isFlick: Boolean
    ) {
        if (dispatchDirectTextIfNeeded(text)) return
        if (applyPendingFlickTextMutation(text, isFlick)) return
        val insertString = inputString.value
        val sb = StringBuilder()
        if (text.isNotEmpty()) {
            if (text.length == 1) {
                text.first().let {
                    if (isFlickOnlyMode == true) {
                        handleFlick(char = it, insertString, sb, mainView)
                    } else {
                        if (isFlick) {
                            handleFlick(char = it, insertString, sb, mainView)
                        } else {
                            handleTap(char = it, insertString, sb, mainView)
                        }
                    }
                }
            } else {
                sb.append(insertString).append(text)
                _inputString.update {
                    sb.toString()
                }
            }
        }

    }

    private fun cancelLeftLongPress() {
        onLeftKeyLongPressUp.set(true)
        leftCursorKeyLongKeyPressed.set(false)
        leftLongPressJob?.cancel()
        leftLongPressJob = null
    }

    private fun cancelRightLongPress() {
        onRightKeyLongPressUp.set(true)
        rightCursorKeyLongKeyPressed.set(false)
        rightLongPressJob?.cancel()
        rightLongPressJob = null
    }

    private fun stopAllOngoingKeyLongPresses() {
        stopDeleteLongPress()
        cancelLeftLongPress()
        cancelRightLongPress()
        stopSpaceLongPressState()
        onKeyboardSwitchLongPressUp = false
    }

    private fun stopSpaceLongPressState() {
        isSpaceKeyLongPressed = false
        _cursorMoveMode.update { false }

        mainLayoutBinding?.customLayoutDefault?.setCursorMode(false)
    }

    private fun cancelOngoingLongPressForKey(key: Key) {
        when (key) {
            Key.SideKeyDelete -> stopDeleteLongPress()
            Key.SideKeyCursorLeft -> cancelLeftLongPress()
            Key.SideKeyCursorRight -> cancelRightLongPress()
            Key.SideKeySpace -> stopSpaceLongPressState()
            Key.SideKeyInputMode,
            Key.KeyDakutenSmall -> {
                onKeyboardSwitchLongPressUp = false
            }

            Key.NotSelected -> Unit
            else -> Unit
        }
    }

    private fun cancelOngoingLongPressForAction(action: KeyAction) {
        when (action) {
            KeyAction.Delete,
            KeyAction.Backspace,
            KeyAction.DeleteUntilSymbol,
            KeyAction.DeleteAfterCursorUntilSymbol,
            KeyAction.UndoLastDelete -> {
                stopDeleteLongPress()
            }

            // DeleteAfterCursor is intentionally tap-only; it never owns a repeat job.
            KeyAction.DeleteAfterCursor -> Unit

            KeyAction.MoveCursorLeft -> cancelLeftLongPress()
            KeyAction.MoveCursorRight -> cancelRightLongPress()
            KeyAction.Space,
            KeyAction.Convert,
            KeyAction.ForceHalfWidthSpace,
            KeyAction.ForceFullWidthSpace -> {
                stopSpaceLongPressState()
            }

            KeyAction.SwitchToNextIme -> {
                onKeyboardSwitchLongPressUp = false
            }

            KeyAction.Cancel -> stopAllOngoingKeyLongPresses()
            else -> Unit
        }
    }

    private fun copyAction() {
        readSelectedTextOffMain { selectedText ->
            if (selectedText.isNotEmpty()) {
                copySelectedTextToClipboard(selectedText)
            }
        }
    }

    private fun readSelectedTextOffMain(onRead: (String) -> Unit) {
        val inputConnection = currentInputConnection ?: return
        ioScope.launch {
            val selectedText = runCatching {
                inputConnection.getSelectedText(0)?.toString().orEmpty()
            }.getOrDefault("")
            runOnMainThread {
                if (currentInputConnection === inputConnection) {
                    onRead(selectedText)
                }
            }
        }
    }

    private fun shareSelectedTextAction() {
        readSelectedTextOffMain { selectedText ->
            if (selectedText.isEmpty()) return@readSelectedTextOffMain
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, selectedText)
            }
            val chooser = Intent.createChooser(sendIntent, "Share text via").apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(chooser)
            clearSelection()
        }
    }

    private fun copySelectedTextToClipboard(selectedText: CharSequence) {
        val text = selectedText.toString()
        val isSensitive = currentInputType.isPassword()
        clipboardUtil.setClipBoard(text, isSensitive = isSensitive)
        appPreference.last_pasted_clipboard_text_preference = ""
        editorTextSelected = text.isNotEmpty()
        selectedEditorText = text
        markClipboardPreviewRefreshAfterPrimaryClipChanged()
        updateClipboardPreview()
    }

    /**
     * クリップボードからの貼り付けアクション。テキストと画像の両方に対応。
     */
    private fun pasteAction() {
        val inputConnection = currentInputConnection ?: return
        scope.launch {
            val item = withContext(Dispatchers.IO) {
                clipboardUtil.getPrimaryClipContent()
            }
            if (currentInputConnection !== inputConnection) return@launch
            when (item) {
                is ClipboardItem.Image -> {
                    commitBitmap(item.bitmap)
                }

                is ClipboardItem.Text -> {
                    if (item.text.isNotEmpty()) {
                        commitText(item.text, 1)
                        appPreference.last_pasted_clipboard_text_preference = item.text
                    }
                }

                is ClipboardItem.Empty -> {
                    // Do nothing
                }
            }
            clearDeletedBufferWithoutResetLayout()
            refreshEditHistoryUi()
        }
    }

    private fun cutAction() {
        readSelectedTextOffMain { selectedText ->
            if (selectedText.isNotEmpty()) {
                copySelectedTextToClipboard(selectedText)
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
        }
    }

    private fun showOrHideKeyboard() {
        if (isInputViewShown) {
            requestHideSelf(0)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                requestShowSelf(0)
            } else {
                val token = window?.window?.attributes?.token
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInputFromInputMethod(
                    token, InputMethodManager.SHOW_IMPLICIT
                )
            }
        }
        refreshCandidateStripContent()
    }

    private fun pasteImageAction(bitmap: Bitmap) {
        commitBitmap(bitmap)
        clearDeletedBufferWithoutResetLayout()
        refreshEditHistoryUi()
    }

    private fun pasteClipboardHistoryItem(item: ClipboardItem) {
        scope.launch {
            val fullContent = if (item.clipboardId() > 0) {
                withContext(Dispatchers.IO) {
                    clipboardHistoryRepository.getFullContentById(item.clipboardId())
                }
            } else {
                item
            }
            pasteClipboardItemContent(fullContent)
        }
    }

    private fun pasteClipboardItemContent(item: ClipboardItem) {
        when (item) {
            is ClipboardItem.Image -> {
                commitBitmap(item.bitmap)
            }

            is ClipboardItem.Text -> {
                if (item.text.isNotEmpty()) {
                    commitText(item.text, 1)
                    appPreference.last_pasted_clipboard_text_preference = item.text
                }
            }

            ClipboardItem.Empty -> Unit
        }
        clearDeletedBufferWithoutResetLayout()
        refreshEditHistoryUi()
    }

    private fun handleClipboardHistoryItemAction(item: ClipboardItem, action: ClipboardItemAction) {
        when (action) {
            ClipboardItemAction.PASTE -> pasteClipboardHistoryItem(item)
            ClipboardItemAction.PIN -> updateClipboardHistoryPin(item, isPinned = true)
            ClipboardItemAction.UNPIN -> updateClipboardHistoryPin(item, isPinned = false)
            ClipboardItemAction.DELETE -> deleteClipboardHistoryItem(item)
        }
    }

    private fun updateClipboardHistoryPin(item: ClipboardItem, isPinned: Boolean) {
        val id = item.clipboardId()
        if (id <= 0) return
        ioScope.launch {
            clipboardHistoryRepository.setPinned(id, isPinned)
            if (!isPinned) {
                cleanupExpiredClipboardItemsIfNeededNow()
            }
        }
    }

    private fun deleteClipboardHistoryItem(item: ClipboardItem) {
        val id = item.clipboardId()
        if (id <= 0) return
        ioScope.launch {
            clipboardHistoryRepository.deleteById(id)
        }
    }

    private fun ClipboardItem.clipboardId(): Long {
        return when (this) {
            is ClipboardItem.Image -> id
            is ClipboardItem.Text -> id
            ClipboardItem.Empty -> 0L
        }
    }

    private fun cleanupExpiredClipboardItemsIfNeeded() {
        if (!isClipboardUnpinnedAutoDeleteEnabled()) return
        ioScope.launch {
            cleanupExpiredClipboardItemsIfNeededNow()
        }
    }

    private suspend fun cleanupExpiredClipboardItemsIfNeededNow() {
        if (!isClipboardUnpinnedAutoDeleteEnabled()) return
        clipboardHistoryRepository.deleteExpiredUnpinnedItems(clipboardUnpinnedRetentionHours())
    }

    private fun filterClipboardHistoryListByRetention(
        historyList: List<ClipboardHistoryItem>
    ): List<ClipboardHistoryItem> {
        if (!isClipboardUnpinnedAutoDeleteEnabled()) return historyList
        val threshold = System.currentTimeMillis() -
                clipboardUnpinnedRetentionHours() * 60L * 60L * 1000L
        return historyList.filter { item ->
            item.isPinned || item.timestamp >= threshold
        }
    }

    private fun isClipboardUnpinnedAutoDeleteEnabled(): Boolean {
        return appPreference.clipboard_delete_unpinned_after_hours_preference
    }

    private fun clipboardUnpinnedRetentionHours(): Int {
        return appPreference.clipboard_unpinned_retention_hours_preference.coerceIn(1, 72)
    }

    /**
     * Bitmapを入力先アプリに送信します。
     * この関数を呼び出す前に、FileProviderが正しく設定されている必要があります。
     *
     * @param bitmap 送信するBitmapオブジェクト。
     */
    private fun commitBitmap(bitmap: Bitmap) {
        // ▼▼▼ ログ追加 ▼▼▼
        Timber.d("commitBitmap: 開始")

        // APIレベルが低い場合は何もせずに終了
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
            Timber.w("このAPIレベルではcommitContentはサポートされていません。")
            return
        }

        // ▼▼▼ ログ追加 ▼▼▼
        // InputConnectionとEditorInfoが有効か確認
        val inputConnection = currentInputConnection
        val editorInfo = currentInputEditorInfo
        if (inputConnection == null || editorInfo == null) {
            Timber.e("commitBitmap: InputConnectionまたはEditorInfoがnullです。処理を中断します。")
            return
        }

        // ▼▼▼ ログ追加 ▼▼▼
        // ターゲットエディタがサポートするMIMEタイプをログに出力
        val supportedMimeTypes = editorInfo.contentMimeTypes ?: emptyArray()
        if (supportedMimeTypes.isEmpty()) {
            Timber.w("commitBitmap: ターゲットエディタはどのMIMEタイプもサポートしていません。")
        } else {
            Timber.d("commitBitmap: ターゲットエディタがサポートするMIMEタイプ: ${supportedMimeTypes.joinToString()}")
        }

        // ▼▼▼ ログ追加 ▼▼▼
        // "image/png"をサポートしているか確認
        val isPngSupported = supportedMimeTypes.any { mimeType ->
            ClipDescription.compareMimeTypes(mimeType, "image/png")
        }
        if (!isPngSupported) {
            Timber.w("commitBitmap: ターゲットエディタは 'image/png' をサポートしていません。")
            // ここで処理を中断するか、別の形式（例: "image/jpeg"）を試すか判断できます
        }

        ioScope.launch {
            val imageFile = withContext(Dispatchers.IO) {
                val cachePath = File(cacheDir, "images")
                cachePath.mkdirs()
                val file = File(cachePath, "clipboard_image.png")
                runCatching {
                    FileOutputStream(file).use { outputStream ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, outputStream)
                    }
                    file
                }.onFailure {
                    Timber.e(it, "Bitmapのファイルへの保存に失敗しました")
                }.getOrNull()
            } ?: return@launch

            runOnMainThread {
                if (currentInputConnection !== inputConnection) return@runOnMainThread
                commitBitmapContent(inputConnection, editorInfo, imageFile)
            }
        }
    }

    private fun commitBitmapContent(
        inputConnection: InputConnection,
        editorInfo: EditorInfo,
        imageFile: File,
    ) {
        // 2. FileProviderを使用してContent URIを取得
        val contentUri: Uri
        try {
            val authority = "${applicationContext.packageName}.fileprovider"
            contentUri = FileProvider.getUriForFile(this, authority, imageFile)
            // ▼▼▼ ログ追加 ▼▼▼
            Timber.d("commitBitmap: Content URIを取得しました: $contentUri")
        } catch (e: IllegalArgumentException) {
            Timber.e(
                e, "FileProviderが正しく設定されていません。AndroidManifest.xmlを確認してください。"
            )
            return
        }

        // 3. InputContentInfoCompatを作成
        val mimeType = "image/png"
        val description = ClipDescription("Image from keyboard", arrayOf(mimeType))

        // ★★★ 修正点 ★★★
        // linkUri（3番目の引数）にはnullを渡します。
        // この引数はhttp/httpsのウェブURIを要求するため、content:// URIを渡すとクラッシュします。
        val inputContentInfo = InputContentInfoCompat(
            contentUri, description, null // linkUriはnullにする
        )

        // 4. 読み取り権限をターゲットアプリに付与
        val flags = InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION

        // ▼▼▼ ログ追加 ▼▼▼
        Timber.d("commitBitmap: commitContentを呼び出します...")

        // 5. コンテンツをコミット (InputConnectionCompatを使用)
        val didCommit = InputConnectionCompat.commitContent(
            inputConnection,
            editorInfo,
            inputContentInfo,
            flags,
            null // opts (Bundle) は通常nullで問題ありません
        )

        // ▼▼▼ ログ追加 ▼▼▼
        if (didCommit) {
            Timber.d("commitBitmap: コンテンツのコミットに成功しました。")
        } else {
            // このログは元のコードにもありますが、ここに来た場合の直前のログが重要になります
            Timber.e("commitBitmap: コンテンツのコミットに失敗しました。エディタが画像の挿入をサポートしていない可能性があります。")
            commitBitmapViaClipboard(contentUri)
        }
    }

    /**
     * クリップボード経由でBitmapを貼り付けます。
     * commitContentが失敗した場合のフォールバックとして使用します。
     *
     * @param contentUri 貼り付ける画像のContent URI
     */
    private fun commitBitmapViaClipboard(contentUri: Uri) {
        Timber.d("commitBitmapViaClipboard: 開始")
        try {
            clipboardUtil.setClipBoardUri(
                uri = contentUri,
                label = "Image",
                isSensitive = false
            )

            // 2. ターゲットアプリに読み取り権限を一時的に付与
            // (FileProviderのgrantUriPermissions属性がtrueなら不要な場合もあるが、明示的に行うのが安全)
            grantUriPermission(
                currentInputEditorInfo?.packageName ?: return,
                contentUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            Timber.d("commitBitmapViaClipboard: クリップボードにコピー完了")

            // 3. 「貼り付け」コマンドを実行
            val didPaste =
                currentInputConnection?.performContextMenuAction(android.R.id.paste) ?: false
            if (didPaste) {
                Timber.d("commitBitmapViaClipboard: 貼り付けコマンドの実行に成功")
            } else {
                Timber.w("commitBitmapViaClipboard: 貼り付けコマンドの実行に失敗")
                // ここでユーザーに「クリップボードにコピーしました。手動で貼り付けてください」と通知するのも良い
            }

        } catch (e: Exception) {
            Timber.e(e, "commitBitmapViaClipboard: 処理中に例外が発生")
        }
    }

    /**
     * ★新しい関数: クリップボードのプレビューUIを更新します。
     * 画像とテキストの両方を判定して、正しくプレビューの状態を設定します。
     */
    private fun updateClipboardPreview() {
        Timber.d("SuggestionAdapter Clipboard: updateClipboardPreview")
        runOnMainThread {
            refreshCandidateStripContent()
        }
    }

    private fun getClipboardPreviewText(text: String): String {
        return if (clipboardUtil.isPrimaryClipSensitive()) {
            getSensitiveClipboardPreviewText()
        } else {
            text
        }
    }

    private fun getSensitiveClipboardPreviewText(text: CharSequence? = null): String = "********"

    private fun dakutenSmallActionForSumire() {
        val insertString = inputString.value
        val sb = StringBuilder()
        if (insertString.isNotEmpty()) {
            if (insertString.last().isLatinAlphabet()) {
                smallConversionEnglish(sb, insertString)
            } else if (insertString.last().isHiragana()) {
                dakutenSmallLetter(
                    sb, insertString, GestureType.Tap
                )
            }
        }
    }


    private fun smallConversionEnglish(
        sb: StringBuilder, insertString: String,
    ) {
        _dakutenPressed.value = true
        englishSpaceKeyPressed.set(false)

        if (insertString.isNotEmpty()) {
            val insertPosition = insertString.last()
            insertPosition.let { c ->
                if (!c.isHiragana()) {
                    c.getDakutenSmallChar()?.let { dakutenChar ->
                        setStringBuilderForConvertStringInHiragana(dakutenChar, sb, insertString)
                    }
                }
            }
        }
    }

    private fun resetKeyboard() {
        Timber.d("resetKeyboard called for showKeyboard")
        val resolution = if (enableShowLastShownKeyboardInRestart == true) {
            resolveKeyboardForDisplay(
                requestedType = null,
                savedPosition = lastSavedKeyboardPosition ?: 0,
                source = "resetKeyboard.restoreLastShown",
                persistNormalizedPosition = true,
                applyOrientation = false
            )
        } else {
            resolveKeyboardForDisplay(
                requestedType = null,
                savedPosition = null,
                source = "resetKeyboard.firstKeyboard",
                applyOrientation = false
            )
        }
        currentKeyboardOrder = resolution.resolvedIndex ?: 0
        val requestedType = resolution.resolvedKeyboard
        showKeyboard(requestedType, source = "resetKeyboard.display")
    }

    private fun isLandscapeOrientation(): Boolean {
        return resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun resolveKeyboardTypeForCurrentOrientation(requestedType: KeyboardType): KeyboardType {
        return requestedType
    }

    private fun refreshKeyboardForCurrentOrientation() {
        val mainView = mainLayoutBinding ?: return
        val resolution = resolveKeyboardForDisplay(
            requestedType = keyboardOrder.getOrNull(currentKeyboardOrder),
            savedPosition = lastSavedKeyboardPosition,
            source = "refreshKeyboardForCurrentOrientation",
            applyOrientation = false
        )
        currentKeyboardOrder = resolution.resolvedIndex ?: 0
        showKeyboard(
            resolution.resolvedKeyboard,
            source = "refreshKeyboardForCurrentOrientation.display"
        )
        setKeyboardSizeSwitchKeyboard(mainView)
    }

    private fun handleLeftCursor(gestureType: GestureType, insertString: String) {
        if (selectMode.value) {
            extendOrShrinkLeftOneChar()
        } else {
            handleLeftKeyPress(gestureType, insertString)
        }
        onLeftKeyLongPressUp.set(true)
    }

    /**
     * テキスト中の「offset」位置から見て、一つ前のグラフェムクラスタ開始位置を返す。
     * 文字列先頭または取得失敗時は 0 を返す。
     */
    private fun previousGraphemeOffset(text: String, offset: Int): Int {
        if (offset <= 0) return 0
        val it = BreakIterator.getCharacterInstance()
        it.setText(text)
        val pos = it.preceding(offset)
        return if (pos == BreakIterator.DONE) 0 else pos
    }

    /**
     * テキスト中の「offset」位置から見て、一つ次のグラフェムクラスタ開始位置を返す。
     * 文字列末尾または取得失敗時は text.length を返す。
     */
    private fun nextGraphemeOffset(text: String, offset: Int): Int {
        if (offset >= text.length) return text.length
        val it = BreakIterator.getCharacterInstance()
        it.setText(text)
        val pos = it.following(offset)
        return if (pos == BreakIterator.DONE) text.length else pos
    }

    /**
     * Returns the end of the first Unicode grapheme cluster in [text]. Android ICU includes
     * emoji ZWJ sequences, regional-indicator flags, variation selectors, and combining marks in
     * one boundary, which is the boundary required by forward-delete editing.
     */
    private fun nextUnicodeGraphemeOffset(text: String, offset: Int): Int {
        if (offset >= text.length) return text.length
        val iterator = AndroidBreakIterator.getCharacterInstance()
        iterator.setText(text)
        val boundary = iterator.following(offset)
        return if (boundary == AndroidBreakIterator.DONE) text.length else boundary
    }

////////////////////////////////////////////////////////////////////////////////
// ─────────────────────────────────────────────────────────────────────────────
//    extendOrShrinkLeftOneChar / extendOrShrinkSelectionRight の修正版
//    （グラフェムクラスタ単位で選択範囲を伸縮）
// ─────────────────────────────────────────────────────────────────────────────
////////////////////////////////////////////////////////////////////////////////

    /** 選択開始時の固定端（アンカー）。-1 は「未設定」を示す */
    private var anchorPos = -1

    /**
     * Shift + ← 相当：左へ「拡張グラフェムクラスタ」1つ分だけ伸ばす／縮める
     */
    private fun extendOrShrinkLeftOneChar() {
        val extracted = getExtractedText(ExtractedTextRequest(), 0) ?: return
        val textStr = extracted.text?.toString() ?: return
        val selStart = extracted.selectionStart
        val selEnd = extracted.selectionEnd

        // 0) まだ選択がない（キャレットのみ）
        if (selStart == selEnd) {
            // キャレットが先頭なら何もしない
            if (selStart == 0) return

            // アンカーを現在位置に固定
            anchorPos = selStart

            // 前のグラフェムクラスタ開始位置を取得して選択開始
            val newStart = previousGraphemeOffset(textStr, selStart)

            beginBatchEdit()
            finishComposingText()
            setSelection(newStart, selEnd)
            endBatchEdit()
            return
        }

        // 1) すでに選択がある
        val cursorOnLeft = (anchorPos == selEnd)   // カーソルが選択範囲の左端にあるか
        val cursorOnRight = (anchorPos == selStart) // カーソルが選択範囲の右端にあるか

        when {
            // 1-A: カーソルが左端 → さらに左へ1文字（グラフェム）分伸ばす
            cursorOnLeft -> {
                if (selStart == 0) return
                val newStart = previousGraphemeOffset(textStr, selStart)
                beginBatchEdit()
                finishComposingText()
                setSelection(newStart, selEnd)
                endBatchEdit()
            }

            // 1-B: カーソルが右端 → 右端を1文字（グラフェム）分縮める
            cursorOnRight -> {
                val newEnd = previousGraphemeOffset(textStr, selEnd)
                if (newEnd <= selStart) {
                    // 選択範囲がなくなるのでキャレットのみの状態に戻す
                    beginBatchEdit()
                    finishComposingText()
                    setSelection(selStart, selStart)
                    endBatchEdit()
                    anchorPos = -1
                } else {
                    beginBatchEdit()
                    finishComposingText()
                    setSelection(selStart, newEnd)
                    endBatchEdit()
                }
            }

            else -> {
                // 状態不整合ならアンカーをリセット
                anchorPos = -1
            }
        }
    }

    /**
     * Shift + → 相当：右へ「拡張グラフェムクラスタ」1つ分だけ伸ばす／縮める
     */
    private fun extendOrShrinkSelectionRight() {
        val extracted = getExtractedText(ExtractedTextRequest(), 0) ?: return
        val textStr = extracted.text?.toString() ?: return
        val selStart = extracted.selectionStart
        val selEnd = extracted.selectionEnd
        val textLen = textStr.length

        // 0) まだ選択がない（キャレットのみ）
        if (selStart == selEnd) {
            anchorPos = selStart
            if (selEnd < textLen) {
                val newEnd = nextGraphemeOffset(textStr, selEnd)
                beginBatchEdit()
                finishComposingText()
                setSelection(selStart, newEnd)
                endBatchEdit()
            }
            return
        }

        // 1) すでに選択がある
        val cursorIsOnRight = (anchorPos == selStart)
        if (cursorIsOnRight) {
            // 1-A: カーソルが右端 → さらに右へ1文字（グラフェム）分伸ばす
            if (selEnd < textLen) {
                val newEnd = nextGraphemeOffset(textStr, selEnd)
                beginBatchEdit()
                finishComposingText()
                setSelection(anchorPos, newEnd)
                endBatchEdit()
            }
        } else {
            // 1-B: カーソルが左端 → 左端を1文字（グラフェム）分縮める
            val newStart = nextGraphemeOffset(textStr, selStart)
            if (newStart >= selEnd) {
                // 選択範囲がなくなるのでキャレットのみの状態に戻す
                beginBatchEdit()
                finishComposingText()
                setSelection(selEnd, selEnd)
                endBatchEdit()
                anchorPos = -1
            } else {
                beginBatchEdit()
                finishComposingText()
                setSelection(newStart, selEnd)
                endBatchEdit()
            }
        }
    }

    /**
     * 入力フィールドの全文を全選択する
     */
    private fun selectAllText() {
        if (inputString.value.isNotEmpty()) return
        val request = ExtractedTextRequest()
        // 必要に応じて request.flags を設定（デフォルトで OK）
        val extracted: ExtractedText? = getExtractedText(request, 0)
        val fullText: CharSequence = extracted?.text ?: return
        // 3. テキスト長を取得
        val textLen = fullText.length
        if (textLen == 0) return
        // 4. 選択開始：先頭(0) → 選択終了：全文長
        // ※ beginBatchEdit() / endBatchEdit() で一連の編集をまとめると滑らか
        beginBatchEdit()
        finishComposingText() // もし変換中の文字列があれば確定しておく
        setSelection(0, textLen)
        endBatchEdit()
    }

    private fun clearSelection() {
        // 1. Get the current InputConnection
        val ic = currentInputConnection ?: return

        // 2. Request the extracted text so we know where the selection is
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return

        // 3. Determine where to collapse the cursor.
        //    If there is a selection, `selectionEnd` is the index after the last selected char.
        //    If there is no selection, selStart == selEnd, so this just keeps the cursor where it is.
        val collapsePos = extracted.selectionEnd

        if (collapsePos < 0) return

        // 4. Do a batch edit: finish any composing text, then collapse
        beginBatchEdit()
        finishComposingText()
        ic.setSelection(collapsePos, collapsePos)
        endBatchEdit()
    }

    private fun shouldPreserveDeleteHistoryForAction(action: KeyAction): Boolean {
        return when (action) {
            KeyAction.Delete,
            KeyAction.DeleteUntilSymbol,
            KeyAction.DeleteAfterCursorUntilSymbol,
            KeyAction.DeleteAfterCursor,
            KeyAction.UndoLastDelete,
            KeyAction.DoNothing -> true

            else -> false
        }
    }

    private fun cancelHenkanByLongPressDeleteKey() {
        val insertString = inputString.value
        val selectedSuggestion = suggestionAdapter?.suggestions?.getOrNull(suggestionClickNum)

        deleteKeyLongKeyPressed.set(true)
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        suggestionClickNum = 0
        isFirstClickHasStringTail = false
        isContinuousTapInputEnabled.set(true)
        lastFlickConvertedNextHiragana.set(true)
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        clearBunsetsuConversionSession()

        val spannableString = if (insertString.length == selectedSuggestion?.length?.toInt()) {
            SpannableString(insertString + stringInTail)
        } else {
            stringInTail.set("")
            SpannableString(insertString)
        }
        setComposingTextAfterEdit(
            inputString = insertString,
            spannableString = spannableString,
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionAfterBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.blue)
            } else {
                getColor(com.kazumaproject.core.R.color.blue)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            }
        )
        mainLayoutBinding?.suggestionRecyclerView?.apply {
            scrollToPosition(0)
        }
    }


    private fun displayedIndexToBunsetsuSelection(
        displayedCandidates: List<Candidate>,
        segmentCandidates: List<Candidate>,
        displayedIndex: Int,
    ): BunsetsuDisplayedSelection? {
        val displayedCandidate = displayedCandidates.getOrNull(displayedIndex) ?: return null
        val segmentIndex = displayedIndex
        val segmentCandidate = segmentCandidates.getOrNull(segmentIndex) ?: return null
        if (segmentCandidate != displayedCandidate) return null

        return BunsetsuDisplayedSelection.SegmentCandidate(
            segmentIndex = segmentIndex,
            candidate = segmentCandidate
        )
    }

    private fun displayedIndexToBunsetsuCandidateIndex(
        displayedCandidates: List<Candidate>,
        segmentCandidates: List<Candidate>,
        displayedIndex: Int,
    ): Int? {
        return when (
            val selection = displayedIndexToBunsetsuSelection(
                displayedCandidates = displayedCandidates,
                segmentCandidates = segmentCandidates,
                displayedIndex = displayedIndex
            )
        ) {
            is BunsetsuDisplayedSelection.SegmentCandidate -> selection.segmentIndex
            else -> null
        }
    }

    private fun bunsetsuCandidateIndexToDisplayedIndex(
        segmentIndex: Int,
        displayedCandidates: List<Candidate>,
    ): Int {
        if (segmentIndex < 0) return RecyclerView.NO_POSITION
        val displayedIndex = segmentIndex
        return if (displayedIndex in displayedCandidates.indices) {
            displayedIndex
        } else {
            RecyclerView.NO_POSITION
        }
    }

    private fun refreshCurrentBunsetsuSuggestionViews(): Boolean {
        val mainView = mainLayoutBinding ?: return false
        val session = bunsetsuConversionSession ?: return false
        if (!isBunsetsuCursorMoveSessionActive()) return false
        if (session.segments.isEmpty()) return false

        val focusedIndex = session.focusedIndex.coerceIn(0, session.segments.lastIndex)
        updateSuggestionViewsForBunsetsuSegment(
            session = session,
            focusedIndex = focusedIndex,
            mainView = mainView
        )
        return true
    }

    private fun resolveNonLoadingCandidateIndex(
        suggestions: List<Candidate>,
        insertString: String,
        requestedIndex: Int
    ): Int? {
        if (suggestions.isEmpty()) return null
        return requestedIndex.coerceIn(0, suggestions.lastIndex)
    }

    @OptIn(FlowPreview::class)
    private fun startScope(mainView: MainLayoutBinding) = scope.launch {
        launch {
            var prevFlag: CandidateShowFlag? = null
            candidateRefreshRequests.collectLatest { request ->
                deleteLongPressConversionGate.onCandidateRefreshStarted()
                writeInterruptedGateComposing(request.input)
                val currentFlag = request.flag
                val insertString = request.input
                Timber.d(
                    "candidateRefresh: session=%d revision=%d input=[%s] tail=[%s] previous=%s current=%s",
                    request.sessionId,
                    request.revision,
                    insertString,
                    stringInTail,
                    prevFlag,
                    currentFlag,
                )
                if (!suppressSuggestions && CandidateRefreshTransitionPolicy.shouldEnterActiveCandidatePhase(
                        previousFlag = prevFlag,
                        currentFlag = currentFlag,
                        input = insertString,
                    )
                ) {
                    shortcutToolbarHiddenForCandidates = true
                    refreshCandidateStripContent(candidatesShown = true)
                    if (mainView.customLayoutDefault.isVisible) {
                        animateSuggestionImageViewVisibility(
                            mainView.suggestionVisibility, true
                        )
                    }
                    updateUIinHenkan(mainView, insertString)
                    setSumireKeyboardSwitchNumberAndKatakanaKey(1)
                    if (mainView.customLayoutDefault.isVisible) {
                        updateSumireDakutenKeyForCurrentInput()
                        setSumireKeyboardEnterKey(5)
                        when (currentInputModeForSession) {
                            InputMode.ModeJapanese -> {
                                setSumireKeyboardSpaceKey(1)
                            }

                            else -> {}
                        }
                    }
                }
                when (currentFlag) {
                    CandidateShowFlag.Idle -> {
                        var resetCandidateTabSelection = false
                        setSuggestionAdaptersOnMain(emptyList())
                        if (stringInTail.get().isEmpty()) {
                            shortcutToolbarHiddenForCandidates = false
                            resetCandidateTabSelection = true
                            if (mainView.suggestionVisibility.isVisible) {
                                animateSuggestionImageViewVisibility(
                                    mainView.suggestionVisibility, false
                                )
                            }
                            if (mainView.customLayoutDefault.isVisible) {
                                resetSumireKeyboardDakutenMode()
                            }
                            setKeyboardHeightDefault(mainView)
                            setSumireKeyboardSwitchNumberAndKatakanaKey(0)
                            countToggleKatakana = 0
                        }
                        refreshCandidateStripContent(
                            candidatesShown = false,
                            resetCandidateTabSelection = resetCandidateTabSelection
                        )
                        // 未入力: 上段は空状態のまま、下段に後続候補。
                        refreshZeroQuerySuccessors()
                    }

                    CandidateShowFlag.Updating -> {
                        val candidateStripActive = isCandidateStripActive(
                            candidatesShown = true,
                            inputStringEmpty = insertString.isEmpty(),
                            suggestionsSuppressed = suppressSuggestions,
                        )
                        shortcutToolbarHiddenForCandidates = candidateStripActive
                        refreshCandidateStripContent(candidatesShown = candidateStripActive)
                        val normalKeyboardSurfaceVisible = mainView.customLayoutDefault.isVisible
                        if (candidateStripActive && normalKeyboardSurfaceVisible) {
                            // セッション最初の Updating でも候補欄の高さを保証する。
                            setKeyboardHeightWithAdditional(mainView)
                        } else if (!candidateStripActive && normalKeyboardSurfaceVisible) {
                            setKeyboardHeightDefault(mainView)
                        }
                        try {
                            setSuggestionOnView(insertString, mainView)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.e(
                                e,
                                "Candidate refresh failed: session=%d revision=%d input=[%s]",
                                request.sessionId,
                                request.revision,
                                insertString,
                            )
                            restoreRawComposingTextAfterCandidateFailure(request)
                        }
                    }
                }
                prevFlag = CandidateRefreshTransitionPolicy.nextUiPreviousFlag(
                    currentFlag = currentFlag,
                    input = insertString,
                )
            }
        }

        launch {
            suggestionViewStatus.collectLatest { isVisible ->
                Timber.d("suggestionViewStatus: $isVisible")
                updateSuggestionViewVisibility(mainView, isVisible)
            }
        }

        launch {
            keyboardSymbolViewState.collectLatest { isSymbolKeyboardShow ->
                Timber.d("keyboardSymbolViewState: $isSymbolKeyboardShow")
                applySymbolKeyboardAppearance()
                setKeyboardSizeSwitchKeyboard(mainView)
                setKeyboardSizeForHeightSymbol(mainView, isSymbolKeyboardShow.isShown)
                mainView.apply {
                    refreshCandidateStripContent()
                    if (isSymbolKeyboardShow.isShown) {
                        when {
                            customLayoutDefault.isVisible -> {
                                customLayoutDefault.visibility = View.INVISIBLE
                            }



                        }
                        animateViewVisibility(keyboardSymbolView, true)
                        suggestionRecyclerView.isVisible = false
                        if (isSymbolKeyboardShow.mode == SymbolMode.CLIPBOARD) {
                            setSymbolsClipboard(mainView = mainView)
                        } else {
                            setSymbols(mainView)
                        }
                    } else {
                        when {


                            customLayoutDefault.isInvisible -> {
                                customLayoutDefault.isVisible = true
                            }
                        }
                        animateViewVisibility(keyboardSymbolView, false)
                        suggestionRecyclerView.isVisible = true
                        if (customLayoutDefault.isInvisible) customLayoutDefault.visibility =
                            View.VISIBLE
                    }
                }
            }
        }

        launch {
            selectMode.collectLatest { selectMode ->
                Unit
            }
        }

        launch {
            cursorMoveMode.collect { isCursorMoveMode ->
                Unit
            }
        }

        launch {
            qwertyMode.collectLatest {
                Timber.d("qwertyMode value: $it")
                when (it) {

                    TenKeyQWERTYMode.Custom -> {
                        if (customLayouts.isEmpty()) {
                            clearCurrentCustomKeyboardSelection()
                            fallbackFromCustomKeyboardIfNeeded()
                            return@collectLatest
                        } else {
                            if (selectedCustomKeyboardLayoutOrNull() == null) {
                                currentCustomKeyboardPosition = 0
                                currentCustomKeyboardStableId =
                                    customLayouts.first().stableId.takeIf { stableId -> stableId.isNotBlank() }
                            }
                            suggestionAdapter?.updateState(
                                TenKeyQWERTYMode.Custom, customLayouts
                            )
                        }
                    }

                    TenKeyQWERTYMode.Number -> {
                        suggestionAdapter?.updateState(
                            TenKeyQWERTYMode.Number, emptyList()
                        )
                    }
                }
                refreshCandidateStripContent()
                // Routing to an already rendered pane is not a layout change. Hiding and
                // showing its keys here cancels the DOWN currently being processed.
                renderCurrentKeyboardStateOnActiveSurface()
            }
        }

        launch {
            clipboardHistoryRepository.allHistory.collectLatest { historyList ->
                cleanupExpiredClipboardItemsIfNeeded()
                val visibleHistoryList = filterClipboardHistoryListByRetention(historyList)
                // 1. DBモデル(軽量メタデータ)のリストからUIモデルのリストに変換する
                //    CursorWindowクラッシュを避けるため、ここでは実データ(全文/Bitmap)を読み込まず
                //    プレビュー用のテキストを保持させる、または ID のみの器を作る。
                val uiItems = visibleHistoryList.map { entity ->
                    when (entity.itemType) {
                        ItemType.TEXT -> {
                            // 一覧表示には DB の preview を使用する
                            ClipboardItem.Text(
                                id = entity.id,
                                text = entity.preview,
                                isPinned = entity.isPinned
                            )
                        }

                        ItemType.IMAGE -> {
                            // 画像の場合、一覧では Bitmap は null (または読み込み専用の器) にする
                            // ※ 必要に応じて placeholder 用の空 Bitmap を渡すか、
                            //    UI 側 (CustomSymbolKeyboardView) で path からロードするように変更します。
                            val content = clipboardHistoryRepository.getThumbnail(entity)
                            if (content is ClipboardItem.Image) {
                                content // 正しい Bitmap が入った ClipboardItem.Image
                            } else {
                                ClipboardItem.Text(
                                    id = entity.id,
                                    text = "[画像の読み込み失敗]",
                                    isPinned = entity.isPinned
                                )
                            }
                        }
                    }
                }

                // 2. 最新のリストをクラスのプロパティにキャッシュする
                currentClipboardItems = uiItems

                // 3. CustomSymbolKeyboardViewの表示を更新する
                mainView.keyboardSymbolView.updateClipboardItems(uiItems)
            }
        }

        launch {
            romajiMapRepository.getActiveMap().map { entity ->
                // Update software settings before distinctUntilChanged. A settings-only update
                // must not recreate/reset the existing physical keyboard converter.
                customRomajiScreenConverter = entity?.takeIf { it.isDeletable }?.let {
                    CustomRomajiScreenConverter(it.mapData, it.autoSokuon, it.autoN)
                }
                entity?.let {
                    Pair(it.mapData, it.isDeletable)
                } ?: Pair(romajiMapRepository.getDefaultMapData(), false)
            }.distinctUntilChanged().collectLatest { (activeMapData, isDeletable) ->
                val converterMap = if (!isDeletable) {
                    activeMapData.mapKeys { (key, _) -> key.toZenkaku() }
                } else {
                    activeMapData
                }
                isDefaultRomajiHenkanMap = !isDeletable
                romajiConverter = RomajiKanaConverter(converterMap)
            }
        }

        launch {
            keyboardRepository.getLayouts().distinctUntilChanged().collectLatest { layouts ->
                val normalizedLayouts = if (layouts.any { it.stableId.isBlank() }) {
                    keyboardRepository.ensureStableIds()
                    keyboardRepository.getLayoutsNotFlow()
                } else {
                    layouts
                }
                onCustomKeyboardLayoutsChanged(normalizedLayouts)
            }
        }

        launch {
            ngWordRepository.getAllNgWordsFlow().collectLatest { ngWords ->
                _ngWordsList.value = ngWords.distinct()
                if (isInputViewActive && inputString.value.isNotEmpty()) {
                    withContext(Dispatchers.Main.immediate) {
                        requestCandidateRefresh(CandidateShowFlag.Updating)
                    }
                }
            }
        }


        launch {
            shortCurRepository.enabledShortcutsFlow.collectLatest {
                configuredShortcutItems = it
                refreshShortcutAvailability()
            }
        }



        launch {
            inputString.collect { string ->
                // Hark案B影評価（既定オフ）: 読み変化の時刻だけ記録する。
                // 2026-12-29: ここで例外が出ると collect ごと止まり、以後どれだけ打っても文字が
                // 出なくなる（アプリを閉じるまで直らない）。診断は入力を止めてはいけないので握りつぶす。
                try {
                    notePauseBoundaryReading(string)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Timber.e(e, "Pause boundary diagnostics failed")
                }
                try {
                    measureDebugStage("IMEService.input.immediate") {
                        processInputString(string, mainView)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // Exception だけでなく Error（StackOverflow・OOM 以外の LinkageError 等）でも
                    // collect を止めない。止まると以後の入力が全部無視される。
                    Timber.e(e, "Immediate input processing failed: input=[%s]", string)
                    if (string.isNotEmpty() && inputString.value == string) {
                        applyRawComposingFallback(string)
                    }
                } finally {
                }
            }
        }

    }


    private fun beginRerankRequest(): Long {
        rerankJob?.cancel()
        rerankJob = null
        rerankRequestToken += 1L
        return rerankRequestToken
    }

    private suspend fun getConversionContext(
        insertString: String,
        leftContextOverride: String? = null
    ): ConversionContext {
        return try {
            val (inputConnection, lastCandidateLength) =
                withContext(Dispatchers.Main.immediate) {
                    currentInputConnection to if (isLiveConversionEnable == true) {
                        lastCandidate?.length ?: 0
                    } else {
                        insertString.length
                    }
                }
            val leftContext: String
            val before: String
            if (CONVERSION_CONTEXT_SINGLE_READ && leftContextOverride == null) {
                // 左文脈（カーソル前 8+変換中 字、64 字まで、最後の改行の後、変換中を除く）は、画面文脈で読むカーソル前
                // 200+変換中 字の末尾から同じ切り方で作る（binder 1 回減、h1213 S4）。
                val (b, raw) = captureScreenContextWithRaw(inputConnection, lastCandidateLength)
                before = b
                leftContext = raw.takeLast((8 + lastCandidateLength).coerceAtMost(64))
                    .substringAfterLast('\n')
                    .dropLast(lastCandidateLength)
            } else {
                leftContext = leftContextOverride ?: getLeftContext(
                    inputConnection = inputConnection,
                    inputLength = lastCandidateLength,
                ).dropLast(lastCandidateLength)
                // 画面文脈の層 1: カーソル前後 200 字（変換中の文字列を除く）を ScreenContextStore に置き、同じ行の左側をリランカーに渡す。
                before = captureScreenContext(inputConnection, lastCandidateLength)
            }
            ConversionContext(
                leftContext = leftContext,
                rerankLeftContext = leftContextOverride ?: before.substringAfterLast('\n'),
            )
        } catch (e: Exception) {
            Timber.e(e, "Error getConversionContext")
            ConversionContext("")
        }
    }

    private suspend fun updateDisplayedCandidates(
        insertString: String,
        candidates: List<Candidate>,
        token: CandidateRequestToken? = null,
    ) {
        if (!shouldApplyCandidateResult(insertString, token)) {
            return
        }
        val localCandidates = candidates
        val displayedCandidatesWithRerank = localCandidates
        val displayedCandidates = displayedCandidatesWithRerank
        if (!suppressSuggestions) {
            updateSuggestionAdaptersOnMain(
                candidates = displayedCandidates,
                insertString = insertString,
                fullCandidates = localCandidates,
                token = token,
            )
        }

    }

    private fun shouldApplyCandidateResult(
        requestInput: String,
        token: CandidateRequestToken? = null,
    ): Boolean {
        return deleteLongPressConversionGate.mayApplyCandidateResult() &&
                !suppressSuggestions &&
                requestInput.isNotEmpty() &&
                inputString.value == requestInput &&
                (token == null || (
                    candidateRequestTracker.isCurrent(token) &&
                        editorMutationRevision.isCurrent(token.editorMutationRevision)
                    ))
    }

    private fun clearSuggestionStateAfterCommit() {
        setSuggestionAdaptersOnMain(emptyList())
        filteredCandidateList = emptyList()
        requestCandidateRefresh(CandidateShowFlag.Idle)
        refreshReconversionUi()
    }

    private fun clearSuggestionStateAfterEditorSelectionChange() {
        val hasStaleCandidateState =
            currentCandidateStripCandidates.isNotEmpty() ||
                currentCandidateStripFullCandidates.isNotEmpty() ||
                filteredCandidateList?.isNotEmpty() == true ||
                currentCandidateStripContent is CandidateStripContent.Candidates ||
                shortcutToolbarHiddenForCandidates ||
                candidateRefreshRequests.value.flag != CandidateShowFlag.Idle
        if (hasStaleCandidateState) {
            clearSuggestionStateAfterCommit()
        }
    }

    private fun updateBunsetsuSpaceKeyIfNeeded(
        mainView: MainLayoutBinding,
        candidates: List<Candidate>,
        insertString: String
    ) {
        bunsetsuPositionList?.let {
            if (bunsetusMultipleDetect && it.isNotEmpty()) {
                handleJapaneseModeSpaceKeyWithBunsetsu(
                    mainView, candidates, insertString
                )
            }
        }
    }

    private data class RerankOutcome(
        val top: Candidate,
        val changed: Boolean,
        val inferred: Boolean,
        /** 選び分けの段が替える前の 1 位（替えなかったら null）。2 段バーで 1 位のすぐ右に出す。 */
        val beforeHybrid: Candidate? = null,
    )

    @Volatile private var latticeLmLoadStarted = false

    /**
     * 案2: ラティス辺コスト補正（[LatticeLmCost]）を設定に合わせる。有効（既定）なら初回だけアセットの表を IO スレッドで
     * 読み込んで設定し、無効なら外す（表なし = 従来の変換）。アセットが無い・壊れている場合も表なしのまま。
     */
    private fun syncLatticeLmCost() {
        if (LatticeLmCost.table != null || latticeLmLoadStarted) return
        latticeLmLoadStarted = true
        // odd・entry_drop（約 0.35 MB）は最初の変換の前に待つ（表なしで作った前半のノードを使い回さない、h1213 N3）。
        // ラティス LM の表は従来どおり裏で読み、読み終えたらグラフの鍵（GraphBuilder の署名）が変わって組み直す。
        val errataJob = ioScope.launch { loadDictionaryErrataTables() }
        if (AWAIT_ERRATA_BEFORE_CONVERSION) errataLoadJob = errataJob
        ioScope.launch {
            errataJob.join()
            val table = try {
                val t0 = SystemClock.uptimeMillis()
                // L2・学習コスト（lc_l2.slc / learned.lrn / lc_learn.slc）はアセットに入らないので開かない（lean-1211）
                assets.open(LATTICE_LM_ASSET).use { LatticeLmCost.load(it) }.also {
                    Timber.d("lattice-lm: %d words, %d pairs in %d ms", it.wordCount, it.pairCount, SystemClock.uptimeMillis() - t0)
                }
            } catch (e: java.io.FileNotFoundException) {
                Timber.d("lattice-lm: no table asset")
                null
            } catch (e: Exception) {
                Timber.w(e, "lattice-lm: table load failed")
                null
            }
            if (table != null && latticeLmLoadStarted) {
                LatticeLmCost.table = table
                if (AWAIT_ERRATA_BEFORE_CONVERSION) {
                    // 表なしで出していたバーを、表ありの変換で出し直す（h1213 N3）
                    withContext(Dispatchers.Main.immediate) {
                        if (isInputViewActive && inputString.value.isNotEmpty()) requestCandidateRefresh(CandidateShowFlag.Updating)
                    }
                }
            }
        }
    }

    /** 辞書の不良項目の表（odd_a・entry_drop・odd_b）。最初の変換の前に [awaitDictionaryErrataLoad] で待つ。 */
    @Volatile private var errataLoadJob: Job? = null

    private fun loadDictionaryErrataTables() {
        try {
            // 変な読みの表（毛＝まお・打ち＝ぶち 等、2026-12-07）。あれば読み込んで有効にする。
            try {
                assets.open("reading_fix/odd_a.tsv").use { SystemDictionaryErrata.loadOdd(it) }
                SystemDictionaryErrata.oddPenalty = 3000
                SystemDictionaryErrata.oddKana = 300
            } catch (e: java.io.FileNotFoundException) { }
            // 並べ替えだけで使う表（dep_cue・topic_vec・disc_rerank）はここでは読まない。
            // 並べ替えの直前（ensureRerankTablesLoaded）と日本語の入力欄が開いたとき（prefetchRerankTables）に読む（lean-1211）。
            // 辞書の不良項目（人名で登録した一般語・読み違い・安すぎる異体字、2026-12-09）。
            try {
                assets.open("reading_fix/entry_drop.tsv").use { SystemDictionaryErrata.loadEntryDrops(it) }
            } catch (e: java.io.FileNotFoundException) { }
            try {
                assets.open("reading_fix/odd_b.tsv").use { SystemDictionaryErrata.loadOddB(it) }
                SystemDictionaryErrata.oddPenaltyB = 1000
            } catch (e: java.io.FileNotFoundException) { }
        } catch (e: Exception) {
            Timber.w(e, "dictionary errata load failed")
        }
    }

    private suspend fun awaitDictionaryErrataLoad() {
        errataLoadJob?.join()
    }

    private val rerankTablesMutex = Mutex()
    @Volatile private var rerankTablesLoaded = false

    /**
     * 並べ替えだけで使う表を読む（読む時期は lean-1211）。3 つとも無圧縮のアセットを mmap する（NKT1 / dv.i8、2026-12-13）:
     * ヒープに展開しない（旧形式は HashMap 等で約 17.6 MB 常駐）。中身・点数は旧形式と同じ（RerankTableFormatTest）。
     */
    private fun loadRerankTablesNow() {
        // 係り受けの決め手の表（名詞＋格助詞→用言の PPMI、2026-12-10）。あれば並べ替えで同音の漢字どうしにだけ使う。
        try {
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DependencyCue.loadMapped(assets.mapAsset("dep_cue/dep_cue.nkt"))
        } catch (e: java.io.FileNotFoundException) { }
        // 雰囲気（話題）ベクトル（口語コーパスの語の共起から、2026-12-11）。あれば並べ替えで漢字だけ違う候補どうしに使う。
        try {
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TopicCue.loadMapped(assets.mapAsset("topic_vec/topic.nkt"))
        } catch (e: java.io.FileNotFoundException) { }
        // 識別学習の並べ替え段の重み（口語コーパスで学んだハッシュ素性、2026-12-10）。あれば並べ替えの最後に使う。
        try {
            val table = assets.mapAsset("disc_rerank/dv.i8")
            assets.open("disc_rerank/dv.tsv").use { m -> com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DiscRerank.loadMapped(table, m) }
        } catch (e: java.io.FileNotFoundException) { }
    }

    /** 並べ替えの前に必ず呼ぶ: まだなら読み終わるまで待つ（並べ替えが表なしで走ることはない）。 */
    private suspend fun ensureRerankTablesLoaded() {
        if (rerankTablesLoaded) return
        rerankTablesMutex.withLock {
            if (rerankTablesLoaded) return@withLock
            withContext(Dispatchers.IO + NonCancellable) {
                try { loadRerankTablesNow() } catch (e: Exception) { Timber.w(e, "rerank tables: load failed") }
            }
            rerankTablesLoaded = true
        }
    }

    /** 日本語の入力欄が開いたら、最初の並べ替えより前に裏で読み始める（SUMIRE-LM の表があるときだけ）。 */
    private fun prefetchRerankTables() {
        if (rerankTablesLoaded || rerankTablesMutex.isLocked) return
        ioScope.launch {
            val available = try {
                File(filesDir, "$SUMIRE_LM_TABLE_DIR/meta.tsv").isFile ||
                    getExternalFilesDir(null)?.let { File(it, "$SUMIRE_LM_TABLE_DIR/meta.tsv").isFile } == true ||
                    assets.list(SUMIRE_LM_TABLE_DIR).orEmpty().contains("meta.tsv")
            } catch (e: Exception) { false }
            if (available) ensureRerankTablesLoaded()
        }
    }

    /** メモリが本当に足りないとき（RUNNING_CRITICAL / COMPLETE）だけ手放す。次の並べ替えの前に読み直す。 */
    private fun releaseRerankTables() {
        if (!rerankTablesMutex.tryLock()) return
        try {
            if (!rerankTablesLoaded) return
            rerankTablesLoaded = false
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DependencyCue.data = null
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.TopicCue.data = null
            com.kazumaproject.markdownhelperkeyboard.converter.candidatebar.DiscRerank.weights = null
        } finally {
            rerankTablesMutex.unlock()
        }
    }

    private val sumireLmLoadMutex = Mutex()
    @Volatile private var sumireLmReranker: CandidateReranker? = null
    @Volatile private var sumireLmLastMissAt: Long = Long.MIN_VALUE
    @Volatile private var sumireLmGeneration: Int = 0
    /** 直前のリランカー 1 位（入力が止まった後の追加判定で、ドラフトの基準に使う）: 文脈・読み → 候補。 */
    @Volatile private var sumireLmLastTop: Pair<String, Candidate>? = null

    /**
     * SUMIRE-LM の表を読み込む（初回だけ、IO）。探す順: 外部ファイル領域 files/sumire_lm/（adb でデバッグ用に置ける:
     * /sdcard/Android/data/<package>/files/sumire_lm/）→ 内部 files/sumire_lm/（設定で取り込んだ表）→ アセット sumire_lm/
     * （無圧縮で入っているのを openFd の位置のまま mmap、内部へコピーしない。2026-12-13）。
     * 無ければ null（リランカーなし）、[SUMIRE_LM_RETRY_MS] 後にまた探す。
     */
    private suspend fun sumireLmRerankerOrNull(): CandidateReranker? {
        // 設定で表を読み込んだ・削除した（SumireLmTableStore.generation が進んだ）ら読み直す（再起動不要）
        val generation = SumireLmTableStore.generation
        if (generation != sumireLmGeneration) {
            sumireLmGeneration = generation
            sumireLmReranker = null
            sumireLmLastMissAt = Long.MIN_VALUE
            sumireLmLastTop = null
        }
        sumireLmReranker?.let { ensureRerankTablesLoaded(); return it }
        val now = SystemClock.uptimeMillis()
        if (sumireLmLastMissAt != Long.MIN_VALUE && now - sumireLmLastMissAt < SUMIRE_LM_RETRY_MS) return null
        return sumireLmLoadMutex.withLock {
            sumireLmReranker?.let { return@withLock it }
            val loaded = withContext(Dispatchers.IO + NonCancellable) {
                val dirs = listOfNotNull(
                    getExternalFilesDir(null)?.let { File(it, SUMIRE_LM_TABLE_DIR) },
                    File(filesDir, SUMIRE_LM_TABLE_DIR),
                )
                dirs.firstNotNullOfOrNull { dir -> CandidateRerankers.load(dir) } ?: loadSumireLmFromAssets(dirs.last())
            }
            if (loaded == null) sumireLmLastMissAt = SystemClock.uptimeMillis()
            Timber.d("sumire-lm: reranker %s", if (loaded != null) "loaded" else "not found")
            sumireLmReranker = loaded
            loaded
        }.also { if (it != null) ensureRerankTablesLoaded() }
    }

    /**
     * アセット sumire_lm/ の表をコピーせずに読む（大きいファイルは APK の中を直接 mmap）。表が圧縮されて入っていて mmap できない
     * APK（build.gradle の noCompress 漏れ）のときだけ、従来どおり内部の [dir] へコピーして読む。
     * 以前の版がアセットからコピーした内部 files/sumire_lm/ は、設定で取り込んだ表と見分けられないので消さない（そのまま先に読まれる）。
     */
    private fun loadSumireLmFromAssets(dir: File): CandidateReranker? {
        val names = try { assets.list(SUMIRE_LM_TABLE_DIR)?.toList().orEmpty() } catch (e: Exception) { emptyList() }
        if (!CandidateRerankers.isCompleteTable(names)) return null
        CandidateRerankers.load(AssetTableSource(assets, SUMIRE_LM_TABLE_DIR))?.let {
            Timber.d("sumire-lm: reranker mapped from assets")
            return it
        }
        Timber.w("sumire-lm: asset table could not be mapped (compressed?), copying to %s", dir)
        copySumireLmAssetsIfNeeded(dir)
        return CandidateRerankers.load(dir)
    }

    /** アセットに表（sumire_lm/meta.tsv ほか）があれば内部の [dir] へコピーする（既にあれば何もしない）。[loadSumireLmFromAssets] の代わりの道だけ。 */
    private fun copySumireLmAssetsIfNeeded(dir: File) {
        try {
            if (File(dir, "meta.tsv").isFile) return
            val names = assets.list(SUMIRE_LM_TABLE_DIR)?.toList().orEmpty()
            if (!CandidateRerankers.isCompleteTable(names)) return
            val temporary = File(filesDir, "$SUMIRE_LM_TABLE_DIR.tmp")
            temporary.deleteRecursively()
            temporary.mkdirs()
            // 混成表（typed1 の sub ブロック）は下位ディレクトリ（例 v2/）を持つので再帰でコピーする
            fun copyTree(asset: String, to: File) {
                val children = assets.list(asset).orEmpty()
                if (children.isEmpty()) {
                    assets.open(asset).use { input -> FileOutputStream(to).use { input.copyTo(it) } }
                } else {
                    to.mkdirs()
                    for (c in children) copyTree("$asset/$c", File(to, c))
                }
            }
            for (name in names) copyTree("$SUMIRE_LM_TABLE_DIR/$name", File(temporary, name))
            dir.deleteRecursively()
            if (!temporary.renameTo(dir)) temporary.deleteRecursively()
        } catch (e: Exception) {
            Timber.w(e, "sumire-lm: asset copy failed")
        }
    }

    /**
     * 変換エンジン sumire_lm の 1 ステップ（[SumireLmGate]）。リランカーで 1 位を決める。
     * 表が無ければ Sumire の順のまま。zenz は削除済みなので、迷っても追加の判定はしない。
     */
    private suspend fun runSumireLmStep(
        insertString: String,
        sumireTop: Candidate,
        context: ConversionContext,
        sumireCandidates: List<Candidate>,
        /** true = 画面文脈の同音の対の段（ScreenPairSelector）を回す。 */
        screenPair: Boolean = false,
        /** false = 並べ替えをせず（33 字以上など）、画面文脈の同音の対の段だけ。 */
        rerank: Boolean = true,
    ): RerankOutcome? {
        val session = kanaKanjiConversionSession ?: return null
        val request = lastKanaKanjiQueryRequest?.copy(input = insertString) ?: return null
        val leftContext = context.rerankLeftContext.takeLast(necookeyCandidateBarConfig.maxLeftContextChars)
        val topKey = "${leftContext.length}:$leftContext\u0001$insertString"
        val recheck = sumireCandidates.isEmpty()
        val reranker = sumireLmRerankerOrNull()
        var top = sumireTop
        var margin: Double? = null
        var beforeHybrid: Candidate? = null
        if (recheck) {
            // 入力が止まった後の追加判定: 直前のリランカー 1 位を基準にする（zenz の続き）。
            sumireLmLastTop?.takeIf { it.first == topKey }?.let { top = it.second }
        } else if (reranker != null || screenPair) {
            var poolSegments: Map<String, List<CandidateConversionSegment>> = emptyMap()
            var poolCandidates: List<Candidate> = emptyList()
            var protectedTop = false
            var skippedRerank = false
            val decision = withContext(Dispatchers.Default) {
                val pool = try {
                    session.queryRerankPool(request, if (SumireLmGate.poolDiversity) SumireLmGate.POOL_CANDIDATES else SumireLmGate.poolSize)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "sumire-lm: rerank pool failed")
                    null
                }
                val candidates = pool?.candidates?.ifEmpty { null } ?: sumireCandidates
                val segments = pool?.candidateSegmentsByString.orEmpty()
                poolSegments = segments
                poolCandidates = candidates
                if (!rerank || reranker == null) {
                    // 並べ替えなし: 学習・ユーザー辞書が先頭なら選び分けもしない（SumireLmGate.rerank と同じ守り）
                    val first = candidates.firstOrNull { it.length.toInt() == insertString.length }
                    protectedTop = first == null || first.type == CANDIDATE_TYPE_USER_DICTIONARY ||
                        first.type == CANDIDATE_TYPE_LEARNED_DICTIONARY
                    skippedRerank = true
                    return@withContext null
                }
                SumireLmGate.rerank(
                    reranker = reranker,
                    input = insertString,
                    leftContext = leftContext,
                    candidates = candidates,
                    segmentsOf = { c ->
                        c.conversionSegments.ifEmpty {
                            segments[c.string] ?: necookeyLearningSegmentsByString[c.string].orEmpty()
                        }
                    },
                    isContextWord = contextWordPredicate(),
                )
            }
            if (decision != null) {
                margin = decision.margin
                val picked = decision.top
                // 文節表示・FIX 制約のため、リランカー 1 位には語分割（経路）を付けて渡す。
                top = if (picked.string == sumireTop.string) sumireTop else picked.copy(
                    conversionSegments = picked.conversionSegments.ifEmpty { poolSegments[picked.string].orEmpty() },
                )
                // 画面文脈の同音の対の段（学習・ユーザー辞書が先頭なら decision が null なのでここに来ない）
                if (screenPair) {
                    screenPairMerge(insertString, top, poolCandidates, poolSegments)?.let {
                        beforeHybrid = top
                        top = it
                    }
                    lastStageSource = if (beforeHybrid != null) Triple(insertString, top.string, "scr") else null
                }
            } else if (skippedRerank && screenPair && !protectedTop && poolCandidates.isNotEmpty()) {
                // 並べ替えをしない読み（33 字以上・表なし）: 古典の 1 位のまま、同音の対の段だけ
                val base = if (top.conversionSegments.isNotEmpty()) top else top.copy(
                    conversionSegments = poolSegments[top.string].orEmpty(),
                )
                val scr = screenPairMerge(insertString, base, poolCandidates, poolSegments)
                if (scr != null) {
                    beforeHybrid = base
                    top = scr
                }
                lastStageSource = if (scr != null) Triple(insertString, top.string, "scr") else null
            }
            // 画面の人名・地名（ScreenNames、2026-12-09）: 名前の読みの区間が語の境目でちょうど区切られていれば画面の表記に
            if (!protectedTop) {
                screenNameMerge(insertString, top, poolSegments)?.let {
                    if (beforeHybrid == null) beforeHybrid = top
                    top = it
                }
            }
        }
        sumireLmLastTop = topKey to top
        Timber.d(
            "sumire-lm: input=[%s] sumire=[%s] rerank=[%s] margin=%s",
            insertString, sumireTop.string, top.string, margin,
        )
        return RerankOutcome(
            top = top,
            changed = top.string != sumireTop.string,
            inferred = false,
            beforeHybrid = beforeHybrid?.takeIf { it.string != top.string },
        )
    }

    /**
     * 画面文脈の同音の対（[ScreenPairSelector]）: 文脈（画面・入力欄・最近の確定）にある語が、1 位のある語と同じ読みの区間の
     * 別候補としてプールにあるときだけ、その語に替えた候補（無ければ null）。
     */
    private suspend fun screenPairMerge(
        insertString: String,
        top: Candidate,
        poolCandidates: List<Candidate>,
        poolSegments: Map<String, List<CandidateConversionSegment>>,
    ): Candidate? {
        val lex = screenContextLexicon() ?: return null
        if (top.type == CANDIDATE_TYPE_LEARNED_DICTIONARY || top.type == CANDIDATE_TYPE_USER_DICTIONARY) return null
        val topSegments = top.conversionSegments.ifEmpty { poolSegments[top.string].orEmpty() }
        if (topSegments.isEmpty()) return null
        val learned = learnedSpans(insertString, topSegments)
        return withContext(Dispatchers.Default) {
            val seen = HashSet<String>()
            var topCost: Int? = null
            val pool = poolCandidates.asSequence()
                .filter { it.length.toInt() == insertString.length && seen.add(it.string) }
                .take(SumireLmGate.POOL_SIZE)
                .mapNotNull { c ->
                    if (c.string == top.string) topCost = c.score
                    poolSegments[c.string].orEmpty().ifEmpty { c.conversionSegments }.takeIf { it.isNotEmpty() }
                        ?.let { ScreenPairSelector.PoolEntry(c.score, it) }
                }
                .toList()
            val r = ScreenPairSelector.select(
                topSegments = topSegments,
                topCost = topCost,
                pool = pool,
                isContextToken = { t, prev -> lex.pairToken(t, prev) },
                protect = if (learned.isEmpty()) null else { st, en, _ -> (st to en) in learned },
            ) ?: return@withContext null
            Timber.d("screen-pair: input=[%s] top=[%s] merged=[%s] pairs=%s", insertString, top.string, r.string, r.replaced)
            top.copy(string = r.string, commitText = r.string, conversionSegments = r.segments)
        }
    }

    /**
     * 画面の人名・地名（[ScreenNames]）: ラティスで見つけた名前の区間が 1 位の語の境目とちょうど重なり、表記が画面の名前と違えば
     * 画面の表記に替えた候補（無ければ null）。学習・ユーザー辞書の 1 位と、学習辞書に生きている区間は替えない。
     */
    private suspend fun screenNameMerge(
        insertString: String,
        top: Candidate,
        poolSegments: Map<String, List<CandidateConversionSegment>>,
    ): Candidate? {
        if (!ScreenNames.enabled) return null
        if (top.type == CANDIDATE_TYPE_LEARNED_DICTIONARY || top.type == CANDIDATE_TYPE_USER_DICTIONARY) return null
        val ms = ScreenNames.matchesFor(insertString)
        if (ms.isEmpty()) return null
        val segs = top.conversionSegments.ifEmpty { poolSegments[top.string].orEmpty() }
        if (segs.isEmpty()) return null
        val lex = screenContextLexicon()
        val learned = learnedSpans(insertString, segs)
        val r = ScreenNames.select(insertString, segs, ms, { t -> (lex?.wordBonus(t) ?: 0) > 0 }) { a, b ->
            learned.any { (st, en) -> st < b && a < en }
        } ?: return null
        Timber.d("screen-names: input=[%s] top=[%s] names=[%s] %s", insertString, top.string, r.string, r.replaced)
        return top.copy(string = r.string, commitText = r.string, conversionSegments = r.segments)
    }

    /**
     * 古典の 1 位の語のうち、学習辞書に生きている（強さが下限以上の）同じ読み・同じ表記の行がある語の区間。
     * 同音の対の段で替えさせない（利用者が選び直した語が次の変換で戻る、を防ぐ。2026-12-08）。
     */
    private suspend fun learnedSpans(
        insertString: String,
        segments: List<CandidateConversionSegment>,
        minUsage: Int = 1,
        // 使用回数が [minUsage] 未満でも守る（読み, 表記）。S9 保護の「明示選択は 1 回でも」用。
        protectAnyway: (String, String) -> Boolean = { _, _ -> false },
    ): Set<Pair<Int, Int>> {
        val repo = learnedRepositoryForSuggestion() ?: return emptySet()
        val now = LearningScorePolicy.clock()
        val cache = HashMap<String, List<Pair<String, Boolean>>>()
        suspend fun live(reading: String): List<Pair<String, Boolean>> = cache.getOrPut(reading) {
            val rows = try {
                repo.findExactMatchesForConversion(reading)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "screen-pair: learned lookup failed")
                emptyList()
            }
            rows.map {
                it.out to ((it.usageCount >= minUsage || protectAnyway(reading, it.out)) &&
                    LearningScorePolicy.isLive(it.score, it.usageCount, it.lastUsedAt, now))
            }
        }
        return LearnedSpanMatcher.find(insertString, segments) { reading, output ->
            live(reading).any { (o, ok) -> ok && o == output }
        }
    }

    /**
     * 2 段バー以外の経路（並べ替えなし）の画面文脈の同音の対の段: 古典の 1 位 [first] を土台に、画面の語に替えた候補
     * （替える語が無い・画面文脈なし・学習/ユーザー辞書が 1 位なら null）。
     */
    private suspend fun legacyListScreenPair(
        insertString: String,
        first: Candidate?,
    ): Candidate? {
        if (first == null || first.length.toInt() != insertString.length) return null
        if (first.type == CANDIDATE_TYPE_LEARNED_DICTIONARY || first.type == CANDIDATE_TYPE_USER_DICTIONARY) return null
        if (!isHybridEligible(insertString) || screenContextLexicon() == null) return null
        val session = kanaKanjiConversionSession ?: return null
        val request = lastKanaKanjiQueryRequest?.copy(input = insertString) ?: return null
        val pool = withContext(Dispatchers.Default) {
            try {
                session.queryRerankPool(request, if (SumireLmGate.poolDiversity) SumireLmGate.POOL_CANDIDATES else SumireLmGate.poolSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "screen-pair: pool failed")
                null
            }
        } ?: return null
        val scr = screenPairMerge(insertString, first, pool.candidates, pool.candidateSegmentsByString) ?: return null
        lastStageSource = Triple(insertString, scr.string, "scr")
        return scr
    }

    /**
     * 画面文脈の同音の対の段の対象か: 並べ替えと同じ入力の種類（並べ替えの 32 字を超えてよいが、
     * 長文高速化のため 48 字まで。それ以上は pool クエリ＝3回目の全文ラティスを回さない）。
     */
    private fun isHybridEligible(insertString: String): Boolean =
        insertString.length >= 2 &&
            necookeyCandidateBarConfig.isHybridReadingLength(insertString.length) &&
            insertString.isAllHiraganaWithSymbols() &&
            currentInputType !in passwordTypes

    /** リランカーを回す対象か。 */
    private fun isRerankEligible(insertString: String): Boolean =
        necookeyRerankEnabled() &&
            insertString.length >= 2 &&
            insertString.length <= (
                necookeyCandidateBarConfig.maxRerankInputLength
                ) &&
            insertString.isAllHiraganaWithSymbols() &&
            currentInputType !in passwordTypes

    private fun rerankKey(context: ConversionContext, input: String, draft: String): String =
        listOf(context.leftContext, input, draft)
            .joinToString("\u0001") { "${it.length}:$it" }

    /** ユーザー辞書の候補: 読みが入力と完全一致する語を先に、その中はスコア（小さいほど強い）順。 */
    private fun userDictionaryExactFirst(input: String): Comparator<Candidate> =
        compareBy<Candidate>({ it.length.toInt() != input.length }, { it.score })

    private fun promoteRerankedCandidate(candidates: List<Candidate>, top: Candidate?, input: String? = null): List<Candidate> {
        if (top == null) return candidates
        val index = candidates.indexOfFirst { it.string == top.string }
        if (index == 0) {
            // 同じ候補でも [z]/[Z] の印を反映するため差し替える。
            return if (candidates[0] == top) candidates else listOf(top) + candidates.drop(1)
        }
        val result = candidates.toMutableList()
        if (index > 0) result.removeAt(index)
        result.add(0, top)
        // 先頭を差し替えても、短い読みのかなそのままは上位 3 件に残す（KanaCandidateOrder）。
        return if (input == null) result else KanaCandidateOrder.ensureKanaNearTop(result, input)
    }

    /** 1 段バー（従来の候補欄）用。結果で先頭を差し替えて再表示する。 */
    private fun launchRerankForList(
        requestToken: Long,
        insertString: String,
        baseCandidates: List<Candidate>,
        context: ConversionContext,
        mainView: MainLayoutBinding,
        candidateToken: CandidateRequestToken,
    ) {
        val sumireTop = baseCandidates.firstOrNull {
            it.length.toInt() == insertString.length
        } ?: return
        rerankJob = scope.launch {
            // 待たずに始める（次の打鍵でキャンセル）。
            if (requestToken != rerankRequestToken ||
                !shouldApplyCandidateResult(insertString, candidateToken)
            ) return@launch
            /** [provisional] = 途中の結果: 候補欄だけ更新し、入力欄は変えない（入力欄は最終 1 位だけ）。 */
            suspend fun show(top: Candidate, provisional: Boolean) {
                if (requestToken != rerankRequestToken ||
                    !shouldApplyCandidateResult(insertString, candidateToken)
                ) return
                val reranked = promoteRerankedCandidate(baseCandidates, top, insertString)
                if (reranked == baseCandidates) return
                if (!provisional &&
                    (requestToken != rerankRequestToken ||
                        !shouldApplyCandidateResult(insertString, candidateToken))
                ) return
                // 最終結果だけを出す: 持っていたラティスの結果は捨てる
                heldCandidateUi.drop(insertString)
                withContext(Dispatchers.Main.immediate) { adoptRerankBunsetsuPath(insertString, top) }
                updateDisplayedCandidates(
                    insertString = insertString,
                    candidates = reranked,
                    token = candidateToken,
                )
                updateBunsetsuSpaceKeyIfNeeded(mainView, reranked, insertString)
                if (provisional) return
                writeRerankFinalComposing(insertString, reranked.first()) {
                    requestToken == rerankRequestToken &&
                        shouldStartLiveConversion(insertString) &&
                        !hasConvertedKatakana &&
                        inputString.value == insertString
                }
            }
            val outcome = try {
                runSumireLmStep(insertString, sumireTop, context, baseCandidates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "sumire-lm rerank (list) failed")
                null
            }
            if (requestToken != rerankRequestToken) return@launch // 古い打鍵: 捨てる
            if (outcome != null) show(outcome.top, provisional = false)
            // 1 位が変わらない・失敗・使えない: 持っていたラティスの結果を今 1 回出す
            if (requestToken == rerankRequestToken) releaseHeldRerankResult(insertString)
        }
    }

    private fun getKeyboardSizePreferences(): KeyboardSizePreferences {
        val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return if (isPortrait) {
            KeyboardSizePreferences(
                heightPref = tenkeyHeightPreferenceValue ?: 280,
                widthPref = tenkeyWidthPreferenceValue ?: 100,
                bottomMargin = tenkeyBottomMarginPreferenceValue ?: 0,
                positionIsEnd = tenkeyPositionPreferenceValue ?: true,
                candidateHeight = (candidateViewHeightPreferenceValue ?: 60) + necookeyPredictionRowBudgetDp(),
                candidateEmptyHeight = (candidateViewHeightEmptyPreferenceValue ?: 60) + necookeyPredictionRowBudgetDp(),
                keyboardMarginStart = tenkeyStartMarginPreferenceValue ?: 0,
                keyboardMarginEnd = tenkeyEndMarginPreferenceValue ?: 0
            )
        } else {
            KeyboardSizePreferences(
                heightPref = tenkeyHeightLandScapePreferenceValue ?: 280,
                widthPref = tenkeyWidthLandScapePreferenceValue ?: 100,
                bottomMargin = tenkeyLandScapeBottomMarginPreferenceValue ?: 0,
                positionIsEnd = tenkeyLandScapePositionPreferenceValue ?: true,
                candidateHeight = (candidateViewLandScapeHeightPreferenceValue ?: 60) + necookeyPredictionRowBudgetDp(),
                candidateEmptyHeight = (candidateViewLandScapeHeightEmptyPreferenceValue ?: 60) + necookeyPredictionRowBudgetDp(),
                keyboardMarginStart = tenkeyLandScapeStartMarginPreferenceValue ?: 0,
                keyboardMarginEnd = tenkeyLandScapeEndMarginPreferenceValue ?: 0
            )
        }
    }

    /**
     * キーボードのレイアウトサイズを計算し、ビューに適用する統合関数
     * @param mainView バインディングオブジェクト
     * @param isSymbolOverride シンボルキーボード状態を強制的に上書きする場合にtrue/falseを指定
     * @param isFloating フローティングモードの場合にtrue
     * @param addCandidateTabHeight 候補タブの高さを追加する場合にtrue
     */
    private fun updateKeyboardLayout(
        mainView: MainLayoutBinding,
        isSymbolOverride: Boolean? = null,
        isFloating: Boolean = false,
        addCandidateTabHeight: Boolean = false
    ) {
        // 1. 設定値の読み込み
        val prefs = getKeyboardSizePreferences()
        val orientation = resources.configuration.orientation
        val isPortrait = orientation == Configuration.ORIENTATION_PORTRAIT
        val density = resources.displayMetrics.density
        val screenWidth = resources.displayMetrics.widthPixels
        val isSymbol = isSymbolOverride ?: keyboardSymbolViewState.value.isShown
        // 文節チップ方式: 候補欄をキーボードのルートから外し、画面幅の浮いた帯にする（docs/CHIP_BAR.md「浮いた候補帯」）
        val floatCandidateBand = FloatingCandidateBand.shouldFloat(
            chipBarPreference = true,
            twoRowBarPreference = isNecookeyTwoRowSurfaceAvailable(),
            symbolKeyboardShown = isSymbol,
            candidateOnlyMode = physicalKeyboardCandidateOnlyMode,
            fullscreen = isFullscreenMode,
        )
        syncFloatingCandidateBand(mainView, floatCandidateBand)
        val forceFullLayout = !addCandidateTabHeight && (
            lastKeyboardLayoutRootView !== mainView.root ||
                lastKeyboardLayoutOrientation != orientation
            )
        applyShortcutToolbarSize(
            mainView = mainView,
            forceLayout = forceFullLayout
        )

        // 2. ピクセル値の計算
        val heightPx = run {
            val clampedHeight = if (isPortrait) {
                prefs.heightPref.coerceIn(100, 420)
            } else if (isFloating) {
                prefs.heightPref
            } else {
                prefs.heightPref.coerceIn(100, 420)
            }
            (clampedHeight * density).toInt()
        }

        val widthPx = when {
            prefs.widthPref == 100 -> ViewGroup.LayoutParams.MATCH_PARENT
            else -> (screenWidth * (prefs.widthPref / 100f)).toInt()
        }


        // 3. 最終的な高さ、幅、Gravity、マージンの決定
        val candidatesShown = isCandidateStripActive(
            candidatesShown = addCandidateTabHeight || shortcutToolbarHiddenForCandidates,
            inputStringEmpty = inputString.value.isEmpty(),
            suggestionsSuppressed = suppressSuggestions
        )
        val presentation = resolveCandidateStripPresentation(
            candidatesShown = candidatesShown,
            symbolKeyboardShown = false,
        )
        val configuredCandidateStripHeightDp = resolveCandidateStripHeightDp(
            candidatesShown = candidatesShown,
            candidateHeightDp = prefs.candidateHeight,
            emptyHeightDp = prefs.candidateEmptyHeight
        )
        val candidateStripHeightDp = if (
            !false && keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC
        ) {
            com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome
                .resolveDockedStripHeightDp(configuredCandidateStripHeightDp)
        } else {
            configuredCandidateStripHeightDp
        }
        val baseKeyboardHeight = heightPx + if (false) 0 else applicationContext.dpToPx(candidateStripHeightDp)

        // Insets や画面構成の変化による再計算でも、現在表示中の候補タブ領域を
        // 失わないよう、呼び出し元のフラグではなく実際の表示状態から決定する。
        val candidateTabHeightPx = if (false) {
            0
        } else {
            candidateTabHeightPx(mainView)
        }
        val candidateTabOffset = resolveCandidateTabOffsetPx(
            presentation = presentation,
            candidateTabHeightPx = candidateTabHeightPx
        )
        val dockedCandidateChromeHeight = if (false) {
            0
        } else {
            resolveDockedCandidateChromeHeightPx(
                presentation = presentation,
                candidateTabHeightPx = candidateTabHeightPx,
                shortcutToolbarHeightPx = shortcutToolbarHeightPx()
            )
        }
        val contentKeyboardHeight = if (false) {
            heightPx
        } else {
            baseKeyboardHeight + dockedCandidateChromeHeight
        }
        // Keep the candidate/body budget independent from the navigation-bar safe area.
        // The visible input view includes the safe area, while its bottom padding keeps content
        // above it. This prevents the inset from shrinking the configured candidate view.
        val inputViewHeight = contentKeyboardHeight + systemBottomInset
        val floatingBandGeometry = if (isFloatingCandidateBandActive(mainView)) {
            FloatingCandidateBand.geometry(
                inputViewHeightPx = inputViewHeight,
                candidateStripHeightPx = applicationContext.dpToPx(candidateStripHeightDp),
                keyboardBottomMarginPx = prefs.bottomMargin,
                sideMarginPx = applicationContext.dpToPx(FloatingCandidateBand.SIDE_MARGIN_DP),
                gapPx = applicationContext.dpToPx(FloatingCandidateBand.GAP_DP),
                topMarginPx = applicationContext.dpToPx(FloatingCandidateBand.TOP_MARGIN_DP),
            )
        } else {
            null
        }
        fun candidateHeightPx(configuredHeightDp: Int): Int = applicationContext.dpToPx(
            if (keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC) {
                com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CupertinoClassicCandidateChrome
                    .resolveDockedStripHeightDp(configuredHeightDp)
            } else {
                configuredHeightDp
            }
        )
        val independentToolbarEnabled = shortcutTollbarVisibility == true &&
            shortcutToolbarIntegratedInSuggestion != true
        val reserveCandidateDrawingSpace = !isSymbol && !false &&
            true &&
            true && !isFullscreenMode &&
            (presentation.showIndependentShortcutToolbar ||
                presentation.reserveIndependentShortcutToolbarSpace)
        val transparentContainerHeight = if (reserveCandidateDrawingSpace) {
            resolveDockedCandidateContainerHeightPx(
                keyboardBodyHeightPx = heightPx,
                emptyCandidateHeightPx = candidateHeightPx(prefs.candidateEmptyHeight),
                activeCandidateHeightPx = candidateHeightPx(prefs.candidateHeight),
                candidateTabHeightPx = if (candidateTabVisibility == true) candidateTabHeightPx else 0,
                shortcutToolbarHeightPx = if (independentToolbarEnabled) shortcutToolbarHeightPx() else 0,
                bottomInsetPx = systemBottomInset
            )
        } else {
            null
        }
        val backgroundSurfaceHeight = if (false) {
            heightPx
        } else {
            contentKeyboardHeight - candidateTabOffset - (floatingBandGeometry?.bandHeightPx ?: 0)
        }

        val finalKeyboardWidth =
            widthPx

        val finalStartMargin =
            dpToPx(prefs.keyboardMarginStart)

        val finalEndMargin =
            dpToPx(prefs.keyboardMarginEnd)

        val finalBottomMargin =
            prefs.bottomMargin

        updateDockedCandidateContainerHeight(
            heightPx = transparentContainerHeight?.plus(finalBottomMargin)
                ?.plus(floatingBandGeometry?.extraHeightPx ?: 0),
        )

        val positionIsEnd =
            prefs.positionIsEnd
        val gravity =
            if (positionIsEnd) (Gravity.BOTTOM or Gravity.END) else (Gravity.BOTTOM or Gravity.START)

        // 4. レイアウトパラメータの適用
        applyKeyboardLayoutParameters(
            mainView = mainView,
            heightPx = heightPx,
            candidateStripHeightPx = when {
                false -> null
                keyboardSkinId == KeyboardSkinId.CUPERTINO_CLASSIC ->
                    applicationContext.dpToPx(candidateStripHeightDp)
                else -> ViewGroup.LayoutParams.WRAP_CONTENT
            },
            finalKeyboardHeight = floatingBandGeometry?.rootHeightPx ?: inputViewHeight,
            backgroundSurfaceHeight = backgroundSurfaceHeight,
            floatingBand = floatingBandGeometry,
            finalKeyboardWidth = finalKeyboardWidth,
            gravity = gravity,
            finalBottomMargin = finalBottomMargin,
            finalStartMargin = finalStartMargin,
            finalEndMargin = finalEndMargin,
            forceLayout = forceFullLayout
        )

        if (isSymbol) {
            (mainView.keyboardSymbolView.layoutParams as? FrameLayout.LayoutParams)?.let { param ->
                // The root reserves the navigation-bar inset as bottom padding, so the
                // symbol surface should consume the complete content budget. Shrinking
                // it by a fixed portrait-only amount leaves an empty strip above the
                // bottom-aligned view.
                param.height = contentKeyboardHeight.coerceAtLeast(0)
                param.width = finalKeyboardWidth
                mainView.keyboardSymbolView.layoutParams = param
            }
        }

        // 5. 個別処理
        if (addCandidateTabHeight) {
            val params = mainView.suggestionVisibility.layoutParams as ConstraintLayout.LayoutParams
            if (params.bottomToBottom != ConstraintLayout.LayoutParams.UNSET) {
                params.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
                mainView.suggestionVisibility.layoutParams = params
            }
        }

        lastKeyboardLayoutRootView = mainView.root
        lastKeyboardLayoutOrientation = orientation
    }

    /**
     * 計算されたレイアウトパラメータを各ビューに適用するヘルパー関数
     */
    private fun updateNormalKeyboardBackgroundBounds(
        mainView: MainLayoutBinding,
        heightPx: Int
    ) {
        if (heightPx <= 0) return

        (mainView.keyboardBackgroundContainer.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            var changed = false

            if (params.height != heightPx) {
                params.height = heightPx
                changed = true
            }

            if (params.gravity != Gravity.BOTTOM) {
                params.gravity = Gravity.BOTTOM
                changed = true
            }

            if (changed) {
                mainView.keyboardBackgroundContainer.layoutParams = params
            }
        }
    }

    private fun updateDockedCandidateContainerHeight(heightPx: Int?) {
        val container = keyboardContainer ?: return
        dockedCandidateContainerActive = heightPx != null
        val height = heightPx ?: ViewGroup.LayoutParams.WRAP_CONTENT
        val params = container.layoutParams ?: FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, height
        )
        if (params.height != height || container.layoutParams == null) {
            params.height = height
            container.layoutParams = params
        }
    }

    private fun applyKeyboardLayoutParameters(
        mainView: MainLayoutBinding,
        heightPx: Int,
        candidateStripHeightPx: Int?,
        finalKeyboardHeight: Int,
        backgroundSurfaceHeight: Int,
        finalKeyboardWidth: Int,
        gravity: Int,
        finalBottomMargin: Int,
        finalStartMargin: Int,
        finalEndMargin: Int,
        forceLayout: Boolean,
        floatingBand: FloatingCandidateBand.Geometry? = null,
    ) {
        if (shouldUseIndependentShortcutToolbar()) {
            (mainView.shortcutToolbarRecyclerview.layoutParams as? FrameLayout.LayoutParams)?.let { param ->
                // 浮いた候補帯のときは候補欄がルートの外なので、ツールバーはキーボードのすぐ上
                val bottomMargin = heightPx + if (floatingBand != null) 0 else mainView.suggestionViewParent.height
                if (forceLayout || param.bottomMargin != bottomMargin) {
                    param.bottomMargin = bottomMargin
                    mainView.shortcutToolbarRecyclerview.layoutParams = param
                }
            }
        }

        floatingBand?.let { applyFloatingCandidateBandParams(mainView, it, forceLayout) }
        listOfNotNull(
            mainView.suggestionViewParent.takeIf { floatingBand == null },
            mainView.customLayoutDefault,
            mainView.candidatesRowView
        ).forEach { view ->
            (view.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                var changed = false
                if (view != mainView.suggestionViewParent) {
                    if (forceLayout || params.height != heightPx) {
                        params.height = heightPx
                        changed = true
                    }
                } else {
                    candidateStripHeightPx?.let { candidateHeight ->
                        if (forceLayout || params.height != candidateHeight) {
                            params.height = candidateHeight
                            changed = true
                        }
                    }
                    if (forceLayout || params.bottomMargin != heightPx) {
                        params.bottomMargin = heightPx
                        changed = true
                    }
                }
                if (forceLayout || params.gravity != gravity) {
                    params.gravity = gravity
                    changed = true
                }
                if (changed) {
                    view.layoutParams = params
                }
            }
        }

        (mainView.root.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            var changed = false
            // All themes share the same content budget and bottom padding.
            val windowHeight = finalKeyboardHeight
            if (forceLayout || params.height != windowHeight) {
                params.height = windowHeight
                changed = true
            }
            if (forceLayout || params.width != finalKeyboardWidth) {
                params.width = finalKeyboardWidth
                changed = true
            }
            if (forceLayout || params.bottomMargin != finalBottomMargin) {
                params.bottomMargin = finalBottomMargin
                changed = true
            }
            if (forceLayout || params.leftMargin != finalStartMargin) {
                params.leftMargin = finalStartMargin
                changed = true
            }
            if (forceLayout || params.rightMargin != finalEndMargin) {
                params.rightMargin = finalEndMargin
                changed = true
            }
            if (forceLayout || params.gravity != gravity) {
                params.gravity = gravity
                changed = true
            }
            if (changed) {
                mainView.root.layoutParams = params
            }
        }

        updateNormalKeyboardBackgroundBounds(
            mainView = mainView,
            heightPx = backgroundSurfaceHeight
        )

        if (
            mainView.root.paddingLeft != 0 ||
            mainView.root.paddingTop != 0 ||
            mainView.root.paddingRight != 0 ||
            mainView.root.paddingBottom != systemBottomInset
        ) {
            mainView.root.setPadding(0, 0, 0, systemBottomInset)
        }
    }

    private fun setKeyboardHeightWithAdditionalOriginal(mainView: MainLayoutBinding) {
        Timber.d("Keyboard Height: setKeyboardHeightWithAdditional called")
        if (currentInputType.isPassword()) return
        val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val screenWidth = resources.displayMetrics.widthPixels
        val density = resources.displayMetrics.density

        val heightPref = if (isPortrait) {
            tenkeyHeightPreferenceValue ?: 280
        } else {
            tenkeyHeightLandScapePreferenceValue ?: 220
        }
        val widthPref = if (isPortrait) {
            tenkeyWidthPreferenceValue ?: 100
        } else {
            tenkeyWidthLandScapePreferenceValue ?: 100
        }
        val keyboardBottomMargin = if (isPortrait) {
            tenkeyBottomMarginPreferenceValue ?: 0
        } else {
            tenkeyLandScapeBottomMarginPreferenceValue ?: 0
        }

        val positionPref = if (isPortrait) {
            tenkeyPositionPreferenceValue ?: true
        } else {
            tenkeyLandScapePositionPreferenceValue ?: true
        }

        val heightPx = when {
            keyboardSymbolViewState.value.isShown -> {
                val height = if (isPortrait) 320 else 220
                (height * density).toInt()
            }

            else -> {
                val clampedHeight = heightPref.coerceIn(60, 420)
                (clampedHeight * density).toInt()
            }
        }

        val widthPx = when {
            widthPref == 100 -> {
                ViewGroup.LayoutParams.MATCH_PARENT
            }

            else -> {
                (screenWidth * (widthPref / 100f)).toInt()
            }
        }


        val suggestionHeightInDp = if (isPortrait) {
            candidateViewHeightPreferenceValue ?: 60
        } else {
            candidateViewLandScapeHeightPreferenceValue ?: 60
        }

        val keyboardHeight = if (isPortrait) {
            if (keyboardSymbolViewState.value.isShown) heightPx + applicationContext.dpToPx(50) else heightPx + applicationContext.dpToPx(
                suggestionHeightInDp
            )
        } else {
            if (keyboardSymbolViewState.value.isShown) heightPx else heightPx + applicationContext.dpToPx(
                suggestionHeightInDp
            )
        }

        val presentation = resolveCandidateStripPresentation(candidatesShown = true)
        val candidateTabOffset = resolveCandidateTabOffsetPx(
            presentation = presentation,
            candidateTabHeightPx = candidateTabHeightPx(mainView)
        )
        val finalKeyboardHeight = keyboardHeight + candidateTabOffset
        val backgroundSurfaceHeight = finalKeyboardHeight - candidateTabOffset

        val finalKeyboardWidth =
            widthPx

        val gravity =
            if (positionPref) {
                Gravity.BOTTOM or Gravity.END
            } else {
                Gravity.BOTTOM or Gravity.START
            }

        val finalBottomMargin =
            keyboardBottomMargin

        listOf(
            mainView.suggestionViewParent,
            mainView.customLayoutDefault,
        ).forEach { view ->
            (view.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                if (view != mainView.suggestionViewParent) params.height = heightPx
                else params.bottomMargin = heightPx
                params.gravity = gravity
                view.layoutParams = params
            }
        }

        (mainView.root.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            params.height = finalKeyboardHeight
            params.width = finalKeyboardWidth
            params.bottomMargin = finalBottomMargin
            mainView.root.layoutParams = params
        }

        updateNormalKeyboardBackgroundBounds(
            mainView = mainView,
            heightPx = backgroundSurfaceHeight
        )

        // Adjust suggestion view constraints since it's no longer attached to the parent bottom
        val params = mainView.suggestionVisibility.layoutParams as ConstraintLayout.LayoutParams
        params.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
        mainView.suggestionVisibility.layoutParams = params

        mainView.root.setPadding(0, 0, 0, systemBottomInset)
    }

    private fun setKeyboardSizeForHeightSymbol(mainView: MainLayoutBinding, isSymbol: Boolean) {
        Timber.d("Keyboard Height: setKeyboardSizeForHeightSymbol called")
        updateKeyboardLayout(mainView, isSymbolOverride = isSymbol)
    }

    private fun setKeyboardHeightWithAdditional(mainView: MainLayoutBinding) {
        Timber.d("Keyboard Height: setKeyboardHeightWithAdditional called")
        // Password fields can allow candidates. Their tab offset and content height
        // must be updated together, just as for any other composing field.
        if (suppressSuggestions) return
        updateKeyboardLayout(
            mainView = mainView,
            addCandidateTabHeight = true
        )
    }

    private fun setKeyboardHeightDefault(mainView: MainLayoutBinding) {
        Timber.d("Keyboard Height: setKeyboardHeightDefault called")
        updateKeyboardLayout(mainView)
    }

    private fun setKeyboardSizeSwitchKeyboard(mainView: MainLayoutBinding) {
        Timber.d("Keyboard Height: setKeyboardSizeSwitchKeyboard called")
        updateKeyboardLayout(mainView)
    }

    private fun updateSuggestionViewVisibility(
        mainView: MainLayoutBinding, isVisible: Boolean
    ) {
        applyCandidateExpandedSurfaceBackground(
            mainView.candidatesRowView,
            transparentWithLiquidGlass = true,
        )
        animateViewVisibility(mainView.candidatesRowView, !isVisible)
        mainView.candidatesRowView.scrollToPosition(0)
        hideFirstRowCandidatesInFullScreen(mainView)
        if (isVisible) {
            mainLayoutBinding?.apply {
                when {
                    customLayoutDefault.isInvisible -> {
                        animateViewVisibility(
                            customLayoutDefault, isVisible = true, true
                        )
                    }



                }
            }
        } else {
            mainLayoutBinding?.apply {
                when {
                    customLayoutDefault.isVisible -> customLayoutDefault.visibility = View.INVISIBLE
                }
            }
        }
        mainView.suggestionVisibility.apply {
            this.setImageDrawable(if (isVisible) cachedArrowDropDownDrawable else cachedArrowDropUpDrawable)
            isSelected = !isVisible
        }
        if (!isVisible) {
            // The full candidate view was intentionally not diffed while hidden. Submit the
            // latest state after it becomes the active surface.
            refreshCandidateStripContent(candidatesShown = true)
        }
    }

    private fun animateViewVisibility(
        mainView: View, isVisible: Boolean, withAnimation: Boolean = true
    ) {
        mainView.animate().cancel()

        if (isVisible) {
            mainView.visibility = View.VISIBLE

            if (withAnimation) {
                mainView.translationY = mainView.height.toFloat() // Start from hidden position
                mainView.animate().translationY(0f) // Animate to visible position
                    .setDuration(150).setInterpolator(AccelerateDecelerateInterpolator()).start()
            } else {
                mainView.translationY = 0f
            }
        } else {
            if (withAnimation) {
                mainView.translationY = 0f
                mainView.animate().translationY(mainView.height.toFloat()).setDuration(200)
                    .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction {
                        mainView.visibility = View.GONE
                    }.start()
            } else {
                mainView.visibility = View.GONE
            }
        }
    }

    private fun animateSuggestionImageViewVisibility(
        mainView: View, isVisible: Boolean
    ) {
        mainView.post {
            mainView.pivotX = mainView.width / 2f
            mainView.pivotY = mainView.height / 2f

            if (isVisible) {
                mainView.visibility = View.VISIBLE
                mainView.scaleX = 0f
                mainView.scaleY = 0f

                mainView.animate().scaleX(1f).scaleY(1f).setDuration(200)
                    .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction {
                        mainView.scaleX = 1f
                        mainView.scaleY = 1f
                    }.start()
            } else {
                mainView.visibility = View.VISIBLE
                mainView.scaleX = 1f
                mainView.scaleY = 1f

                mainView.animate().scaleX(0f).scaleY(0f).setDuration(200)
                    .setInterpolator(AccelerateDecelerateInterpolator()).withEndAction {
                        mainView.visibility = View.GONE
                        mainView.scaleX = 1f
                        mainView.scaleY = 1f
                    }.start()
            }
        }
    }

    private fun hideFirstRowCandidatesInFullScreen(
        mainView: MainLayoutBinding
    ) {
        assertMainThread("hideFirstRowCandidatesInFullScreen")
        mainView.candidatesRowView.post {
            if (!mainView.candidatesRowView.canScrollVertically(-1)) {
                val flexboxManager =
                    mainView.candidatesRowView.layoutManager as? FlexboxLayoutManager ?: return@post
                val flexLines = flexboxManager.flexLines

                if (flexLines.isNotEmpty()) {
                    val firstRowHeight = flexLines[0].crossSize
                    mainView.candidatesRowView.scrollBy(0, firstRowHeight)
                }
            }
        }
    }

    private fun processInputString(
        string: String, mainView: MainLayoutBinding,
    ) {
        defaultInputFinalizeJob?.cancel()
        defaultInputFinalizeJob = null
        if (string.isNotEmpty()) {
            hasConvertedKatakana = false
            if (isRestoringReconversionInput) {
                isRestoringReconversionInput = false
            } else {
                clearPendingReconversionEntry()
            }
            if (preserveBunsetsuReconversionDraftOnNextProcessInput) {
                preserveBunsetsuReconversionDraftOnNextProcessInput = false
            } else {
                clearBunsetsuReconversionDraft()
            }
            if (deleteLongPressConversionGate.shouldRenderRawComposing(string)) {
                Timber.d("deleteLongPress: render raw composing input=[%s]", string)
                applyRawComposingFallback(string)
                refreshReconversionUi()
                return
            }
            if (suppressSuggestions) {
                setComposingText(string, 1)
                refreshReconversionUi()
                return
            }
            handleDefaultInput(string)
        } else {
            if (stringInTail.get().isNotEmpty()) {
                setComposingText(stringInTail.get(), 1)
                onLeftKeyLongPressUp.set(true)
                onDeleteLongPressUp.set(true)
            } else {
                setDrawableToEnterKeyCorrespondingToImeOptions(mainView)
                onLeftKeyLongPressUp.set(true)
                onRightKeyLongPressUp.set(true)
                onDeleteLongPressUp.set(true)
            }
            hasConvertedKatakana = false
            clearComposingGate()
            heldCandidateUi.clear()
            filteredCandidateList = emptyList()
            resetInputString()
            lastCandidate = ""
            hardKeyboardShiftPressd = false

        }
        refreshReconversionUi()
    }

    /**
     * TenKeyQWERTY以外のモードの入力処理を担当します。
     */
    private fun handleDefaultInput(string: String) {
        if (qwertyMode.value == TenKeyQWERTYMode.Custom) {
            // ライブ変換が最終形を書く入力では生かなを先に書かない（最終形だけを1回書く）。
            if (!shouldStartLiveConversion(string)) renderCustomKeyboardComposingText(string)
            requestCandidateRefresh(CandidateShowFlag.Updating, string)
            return
        }
        val spannable = createSpannableWithTail(string)
        // ちらつき対策: ライブ変換が最終形を書く入力では、生かなを先に書かない
        // （生かな→変換の2回書きが入力欄のチカチカになる。最終形だけを1回書く）。
        if (!shouldStartLiveConversion(string)) {
            setComposingTextPreEdit(
                inputString = string,
                spannableString = spannable,
                backgroundColor = if (customComposingTextPreference == true) {
                    inputCompositionBackgroundColor
                        ?: getColor(com.kazumaproject.core.R.color.char_in_edit_color)
                } else {
                    getColor(com.kazumaproject.core.R.color.char_in_edit_color)
                },
                textColor = if (customComposingTextPreference == true) inputCompositionTextColor else null
            )
        }
        requestCandidateRefresh(CandidateShowFlag.Updating, string)
        if (shouldStartLiveConversion(string)) scheduleLiveComposingWatchdog(string)
        if (isLiveConversionEnable != true) {
            scheduleDefaultInputFinalize(string)
        }
    }

    // 2026-12-29 実機「キーは反応するのに文字だけ入らない」: ライブ変換では生かなを書かず変換結果だけを書くので、
    // 候補の更新が止まると何も出ない。打鍵から一定時間たっても入力欄に何も書かれていなければ生かなを書く。
    @Volatile private var lastComposingWriteUptime: Long = 0L
    private var liveComposingWatchdogJob: Job? = null
    private var liveComposingStallCount: Int = 0

    private fun scheduleLiveComposingWatchdog(string: String) {
        liveComposingWatchdogJob?.cancel()
        val startedAt = SystemClock.uptimeMillis()
        liveComposingWatchdogJob = scope.launch {
            delay(LIVE_COMPOSING_WATCHDOG_MS)
            if (inputString.value != string || lastComposingWriteUptime >= startedAt) return@launch
            liveComposingStallCount++
            Timber.w("live composing stalled (%d): len=%d", liveComposingStallCount, string.length)
            com.kazumaproject.markdownhelperkeyboard.diagnostics.FreezeWatchdog.recordStall("打鍵から ${LIVE_COMPOSING_WATCHDOG_MS}ms 入力欄に何も書かれず、読み ${string.length} 字")
            applyRawComposingFallback(string)
        }
    }

    private fun scheduleDefaultInputFinalize(string: String) {
        if (qwertyMode.value == TenKeyQWERTYMode.Custom) return
        // フリック専用入力はすでに編集後の背景で表示されており、トグル待機は不要。
        if (isFlickOnlyMode == true) return

        val timeToDelay = delayTime?.toLong() ?: DEFAULT_DELAY_MS
        val mutationRevision = editorMutationRevision.current()
        defaultInputFinalizeJob = scope.launch {
            measureDebugStage("IMEService.input.finalizeDelay") {
                delay(timeToDelay)
            }

            if (
                inputString.value != string ||
                !editorMutationRevision.isCurrent(mutationRevision) ||
                isLiveConversionEnable == true
            ) {
                return@launch
            }

            val shouldCommitOriginalText =
                inputString.value.isNotEmpty() && !isHenkan.get() && !onDeleteLongPressUp.get() && !englishSpaceKeyPressed.get() && !deleteKeyLongKeyPressed.get() && !hasConvertedKatakana

            if (shouldCommitOriginalText) {
                isContinuousTapInputEnabled.set(true)
                lastFlickConvertedNextHiragana.set(true)
                setComposingTextAfterEdit(
                    inputString = string,
                    spannableString = createSpannableWithTail(string),
                    backgroundColor = if (customComposingTextPreference == true) {
                        inputCompositionAfterBackgroundColor
                            ?: getColor(com.kazumaproject.core.R.color.blue)
                    } else {
                        getColor(com.kazumaproject.core.R.color.blue)
                    },
                    textColor = if (customComposingTextPreference == true) {
                        inputCompositionTextColor
                    } else {
                        null
                    }
                )
            }
        }
    }

    /**
     * サジェスト候補リストの先頭にある文字列を取得し、編集後のテキストとして設定します。
     * このロジックは複数箇所で使われるため、関数として抽出しました。
     */
    private fun getCandidateCommitString(candidate: Candidate): String {
        return if (candidate.type == (15).toByte()) {
            candidate.string.correctReading().first
        } else {
            candidate.commitText
        }
    }

    private fun shouldStartLiveConversion(input: String): Boolean {
        return isLiveConversionEnable == true && input.length >= liveConversionStartLength
    }

    private fun requestCandidateRefresh(
        flag: CandidateShowFlag,
        input: String = inputString.value,
    ) {
        candidateRefreshCoordinator.request(input = input, flag = flag)
    }

    private fun restoreRawComposingTextAfterCandidateFailure(
        request: CandidateRefreshRequest,
    ) {
        if (!candidateRefreshCoordinator.isCurrent(request)) return
        if (request.input.isEmpty() || inputString.value != request.input) return
        if (!shouldStartLiveConversion(request.input)) return

        applyRawComposingFallback(request.input)
    }

    private fun applyRawComposingFallback(input: String) {
        setComposingTextAfterEdit(
            inputString = input,
            spannableString = createSpannableWithTail(input),
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionAfterBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.blue)
            } else {
                getColor(com.kazumaproject.core.R.color.blue)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            },
        )
    }

    private fun applyFirstSuggestion(
        candidate: Candidate
    ) {
        applyLiveComposingText(getCandidateCommitString(candidate))
    }

    private fun applyLiveComposingText(commitString: String) {
        beginBatchEdit()
        lastCandidate = commitString
        val newSpannable = createSpannableWithTail(commitString)
        setComposingTextAfterEdit(
            inputString = commitString,
            spannableString = newSpannable,
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionAfterBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.blue)
            } else {
                getColor(com.kazumaproject.core.R.color.blue)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            }
        )
        endBatchEdit()
    }

    /**
     * ちらつき対策の門を使うか。カスタムキーボードでも使う（配置が自由でも、並べ替え前の
     * ラティス結果を先に出すと最終結果で必ず書き換わるため）。
     */
    private fun shouldGateComposing(): Boolean = RERANK_COMPOSING_GATE_ENABLED

    /**
     * Main. [insertString] のラティスの 1 位 [base] を入力欄に書かずに待つ。期限は無い: 並べ替えの最終 1 位
     * （[writeRerankFinalComposing]）か、並べ替えが何も書かずに終わったとき（[releaseComposingGate]）だけが書く。
     */
    private fun armComposingGate(insertString: String, base: Candidate) {
        composingGate.arm(insertString, base)
    }

    /**
     * Main. 本家 #1642: 新しい打鍵 [next] の処理を始める前に、打ち切られた前の打鍵の結果（並べ替えの最終 1 位か、
     * 無ければラティスの 1 位）を 1 回だけ入力欄に出す。追加で打ったかなは後ろにそのまま付ける。
     * 前の読みの続きでない・チップを触った・カタカナ変換中なら何もしない。候補欄は古い読みのものを出さない
     * （選ぶと読みとずれるため）。次の結果で差し替わる。
     */
    private fun writeInterruptedGateComposing(next: String) {
        if (!shouldGateComposing()) return
        val (previous, candidate) = composingGate.takeInterrupted(next) ?: return
        heldCandidateUi.drop(previous)
        if (hasConvertedKatakana || inputString.value != next) return
        if (isChipBarTouched(previous) || isChipBarTouched(next)) return
        val addedKana = next.substring(previous.length)
        val text = getCandidateCommitString(candidate)
        if (text.isEmpty()) return
        composingGateWriting = true
        try {
            applyLiveComposingText(text + addedKana)
        } finally {
            composingGateWriting = false
        }
    }

    private fun clearComposingGate() {
        if (!composingGate.isWaiting()) return
        composingGate.clear()
    }

    /** 並べ替えが入力欄を書かずに終わった（失敗・1 位が変わらない）: まだ待っていれば今書く。 */
    private suspend fun releaseComposingGate(insertString: String) {
        val candidate = composingGate.release(insertString) ?: return
        writeGatedComposing(insertString, candidate)
    }

    /**
     * 並べ替えが候補欄・入力欄を変えずに終わった（失敗・使えない・1 位が変わらない）: 持っていたラティスの結果を
     * 候補欄に 1 回出し、待っていたラティスの 1 位を入力欄に 1 回書く。古い打鍵のものは何もしない。
     */
    private suspend fun releaseHeldRerankResult(insertString: String) {
        // 候補欄と入力欄を同じタイミングで1回だけ反映する（遅延なし）。
        heldCandidateUi.take(insertString)?.invoke()
        releaseComposingGate(insertString)
    }

    /** 門が持っていた候補を入力欄に書く（従来のラティスの 1 位の書き込みと同じ条件）。 */
    private suspend fun writeGatedComposing(insertString: String, candidate: Candidate) {
        withContext(Dispatchers.Main.immediate) {
            if (isChipBarTouched(insertString)) return@withContext
            composingGateWriting = true
            try {
                applyFirstSuggestionOnMainIfCurrent(insertString = insertString, candidate = candidate)
            } finally {
                composingGateWriting = false
            }
        }
    }

    /** Main. 確定・欄を離れる直前: 待っていれば（最終 1 位か、無ければラティスの 1 位を）書く。古い・空の文字列は確定しない。 */
    private fun flushComposingGateBeforeCommit() {
        if (!composingGate.isWaiting()) return
        val (_, candidate) = composingGate.flush() ?: return
        if (hasConvertedKatakana) return
        composingGateWriting = true
        try {
            applyFirstSuggestion(candidate)
        } finally {
            composingGateWriting = false
        }
    }

    /**
     * 並べ替えの最終 1 位を入力欄にすぐ書く（[launchRerankForList]・[launchRerankForTwoRow] の show）。
     * [canWrite] は Main で書く直前に確かめる（次の打鍵で読みが変わっていたら書かない）。
     */
    private suspend fun writeRerankFinalComposing(
        insertString: String,
        primary: Candidate,
        canWrite: () -> Boolean,
    ) {
        composingGate.offerFinal(insertString, primary)
        withContext(Dispatchers.Main.immediate) {
            composingGate.close(insertString)
            if (!canWrite()) return@withContext
            if (getCandidateCommitString(primary) == lastCandidate) return@withContext
            composingGateWriting = true
            try {
                applyFirstSuggestion(primary)
            } finally {
                composingGateWriting = false
            }
        }
    }

    /**
     * 末尾文字列を結合したSpannableStringを生成します。
     */
    private fun createSpannableWithTail(text: String): SpannableString {
        return SpannableString(text + stringInTail.get())
    }

    private fun isBunsetsuCursorMoveSessionActive(): Boolean {
        return isHenkan.get() &&
                bunsetsuConversionSession != null
    }

    private fun sanitizeSplitPositions(
        input: String,
        splitPositions: List<Int>
    ): List<Int> {
        return splitPositions
            .filter { it in 1 until input.length }
            .distinct()
            .sorted()
    }

    private fun normalizeBunsetsuSplitPatterns(
        input: String,
        splitPatterns: List<List<Int>>,
        initialSplitPositions: List<Int>,
    ): List<List<Int>> {
        val initialPattern = sanitizeSplitPositions(input, initialSplitPositions)
        val normalizedPatterns = splitPatterns
            .map { sanitizeSplitPositions(input, it) }
            .distinct()

        return buildList {
            add(initialPattern)
            normalizedPatterns.forEach { pattern ->
                if (pattern != initialPattern) {
                    add(pattern)
                }
            }
        }
    }

    private fun resolveInitialBunsetsuSplitPositions(
        input: String,
        mergedCandidates: List<Candidate>,
        engineResult: BunsetsuCandidateResult?
    ): List<Int> {
        val firstCandidate = mergedCandidates.firstOrNull() ?: return emptyList()
        val result = engineResult ?: return emptyList()
        if (!result.candidates.contains(firstCandidate)) {
            return emptyList()
        }

        val candidatePattern = result.splitPatternByCandidateString[firstCandidate.string]
            ?: if (result.candidates.firstOrNull() == firstCandidate) {
                result.primarySplitPositions
            } else {
                emptyList()
            }

        return sanitizeSplitPositions(input, candidatePattern)
    }

    /**
     * Zenzai が採用した（FIX 制約で再探索した）経路を文節区切りの基準にする。矢印での文節伸縮・
     * 文節変換は Sumire の元の最良経路ではなく、この経路の conversionSegments に従う。
     */
    private fun adoptRerankBunsetsuPath(input: String, accepted: Candidate) {
        // sumire_lm ではリランカーの 1 位（zenz の印なし）も、その文節経路を採る。
        if (accepted.length.toInt() != input.length) return
        val segments = accepted.conversionSegments
        if (segments.isEmpty() || segments.last().inputEnd != input.length) return
        val splits = sanitizeSplitPositions(input, segments.map { it.inputEnd }.dropLast(1))
        bunsetsuPositionList = splits
        bunsetsuSplitPatterns = (listOf(splits) + bunsetsuSplitPatterns).distinct()
        val snapshot = latestBunsetsuConversionSnapshot?.takeIf { it.input == input } ?: return
        latestBunsetsuConversionSnapshot = snapshot.copy(
            candidates = listOf(accepted) + snapshot.candidates.filter { it.string != accepted.string },
            paths = snapshot.paths + (accepted.string to segments),
            splitPatterns = (listOf(splits) + snapshot.splitPatterns).distinct(),
            initialSplitPositions = splits,
        )
    }

    private fun updateBunsetsuStateAfterCandidateMerge(
        input: String,
        mergedCandidates: List<Candidate>,
        engineResult: BunsetsuCandidateResult?,
        candidateSegments: Map<String, List<CandidateConversionSegment>>,
    ) {
        if (engineResult == null) {
            latestBunsetsuConversionSnapshot = null
            bunsetsuSplitPatterns = emptyList()
            bunsetsuPositionList = emptyList()
            return
        }

        bunsetsuSplitPatterns = engineResult.splitPatterns
            .map { sanitizeSplitPositions(input, it) }
            .distinct()
        bunsetsuPositionList = resolveInitialBunsetsuSplitPositions(
            input = input,
            mergedCandidates = mergedCandidates,
            engineResult = engineResult
        )
        latestBunsetsuConversionSnapshot = BunsetsuConversionSnapshot(
            input, mergedCandidates, candidateSegments, bunsetsuSplitPatterns,
            bunsetsuPositionList.orEmpty(),
        )
    }

    private fun buildBunsetsuSegments(
        input: String,
        splitPositions: List<Int>,
        snapshot: BunsetsuConversionSnapshot?,
    ): List<BunsetsuSegmentState> {
        val ngWords = if (isNgWordEnable == true) ngWordsList.value else emptyList()
        return buildConvertedBunsetsuSegments(
            input, sanitizeSplitPositions(input, splitPositions), snapshot, ::displayTextFromCandidate,
        ).map { segment ->
            // A full-input candidate can pass an exact NG rule that matches one of its segments.
            // Invalidate before preparation so even unfocused segments load a permitted alternative.
            if (NgWordMatcher.matchesAny(segment.reading, segment.displayText, ngWords)) {
                segment.copy(displayText = segment.reading, hasConvertedDisplay = false)
            } else {
                segment
            }
        }
    }

    private fun displayTextFromCandidate(candidate: Candidate): String {
        return if (candidate.type == (15).toByte()) {
            candidate.string.correctReading().first
        } else {
            candidate.string
        }
    }

    private suspend fun queryBunsetsuConversion(input: String): KanaKanjiQueryResult {
        // Query the converter directly: suggestion lookup also mutates the whole-input split state.
        val result = withContext(kanaKanjiConversionDispatcher) {
            queryKanaKanjiCore(
                input = input,
                mode = CandidateQueryMode.CONVERSION,
                learnRepository = learnedRepositoryForSuggestion(),
            )
        }
        val romajiCandidates = if (conversionCandidatesRomajiEnablePreference == true) {
            getRomajiCandidates(input)
        } else {
            emptyList()
        }
        val ngWords = if (isNgWordEnable == true) ngWordsList.value else emptyList()
        val candidates = (result.candidates + romajiCandidates).filter {
            it.length.toInt() == input.length &&
                !NgWordMatcher.matchesAny(input, it.string, ngWords)
        }.withoutHentaiganaCandidatesIfNeeded().distinctBy { it.string }
        return result.copy(candidates = candidates)
    }

    private suspend fun loadCandidatesForBunsetsuSegment(
        session: BunsetsuConversionSession,
        segmentIndex: Int,
    ): BunsetsuConversionSession {
        val targetSegment = session.segments.getOrNull(segmentIndex) ?: return session
        if (targetSegment.candidatesLoaded) return session

        val candidates = queryBunsetsuConversion(targetSegment.reading).candidates
        val updatedSegments = session.segments.toMutableList()
        updatedSegments[segmentIndex] = mergeBunsetsuCandidates(
            targetSegment, candidates, ::displayTextFromCandidate,
        )
        return session.copy(segments = updatedSegments)
    }

    private suspend fun prepareBunsetsuSegments(
        session: BunsetsuConversionSession,
    ): BunsetsuConversionSession {
        var prepared = session
        for (index in session.segments.indices) {
            if (index == session.focusedIndex || !session.segments[index].hasConvertedDisplay) {
                prepared = loadCandidatesForBunsetsuSegment(prepared, index)
            }
        }
        return prepared
    }

    private fun launchBunsetsuOperation(
        operation: suspend (BunsetsuConversionSession) -> Unit,
    ) {
        val generation = bunsetsuConversionSession?.generation ?: return
        scope.launch {
            bunsetsuOperationMutex.withLock {
                val current = bunsetsuConversionSession ?: return@withLock
                if (current.generation != generation || !isBunsetsuCursorMoveSessionActive()) {
                    return@withLock
                }
                operation(current)
            }
        }
    }

    private suspend fun activateBunsetsuConversionSession(
        input: String,
        mainView: MainLayoutBinding,
    ): Boolean {
        val requestedGeneration = bunsetsuSessionGeneration
        return bunsetsuOperationMutex.withLock {
            if (requestedGeneration != bunsetsuSessionGeneration || inputString.value != input) {
                return@withLock true
            }
            if (isBunsetsuCursorMoveSessionActive()) return@withLock true

            val tailText = stringInTail.get()
            val snapshot = latestBunsetsuConversionSnapshot?.takeIf { it.input == input }
                ?: queryBunsetsuConversion(input).let { result ->
                    BunsetsuConversionSnapshot(
                        input = input,
                        candidates = result.candidates,
                        paths = result.candidateSegmentsByString,
                        splitPatterns = result.bunsetsuResult?.splitPatterns.orEmpty(),
                        initialSplitPositions = resolveInitialBunsetsuSplitPositions(
                            input, result.candidates, result.bunsetsuResult,
                        ),
                    )
                }
            if (requestedGeneration != bunsetsuSessionGeneration || inputString.value != input) {
                return@withLock true
            }
            val splitPatterns = normalizeBunsetsuSplitPatterns(
                input, snapshot.splitPatterns, snapshot.initialSplitPositions,
            )
            val initialSplitPositions = splitPatterns.firstOrNull().orEmpty()
            val initialSegments = buildBunsetsuSegments(input, initialSplitPositions, snapshot)
            if (initialSegments.isEmpty()) {
                clearBunsetsuConversionSession()
                return@withLock false
            }

            val initialSession = BunsetsuConversionSession(
                rawInput = input + tailText,
                generation = ++bunsetsuSessionGeneration,
                conversionSnapshot = snapshot,
                conversionInput = input,
                segments = initialSegments,
                tailText = tailText,
                focusedIndex = 0,
                splitPatterns = splitPatterns,
                activeSplitPatternIndex = 0
            )

            isHenkan.set(true)
            henkanPressedWithBunsetsuDetect = true
            bunsetusMultipleDetect = true
            stringInTail.set("")
            suggestionClickNum = 0
            currentHighlightIndex = RecyclerView.NO_POSITION
            bunsetsuPositionList = initialSplitPositions
            bunsetsuSplitPatterns = splitPatterns
            bunsetsuConversionSession = initialSession
            val prepared = prepareBunsetsuSegments(initialSession)
            if (bunsetsuConversionSession !== initialSession || !isBunsetsuCursorMoveSessionActive()) {
                return@withLock true
            }
            bunsetsuConversionSession = prepared
            renderBunsetsuConversionSession(mainView)
            true
        }
    }

    private fun buildBunsetsuSegmentRanges(
        segments: List<BunsetsuSegmentState>
    ): List<IntRange> {
        var start = 0
        return segments.map { segment ->
            val endExclusive = start + segment.reading.length
            val range = start until endExclusive
            start = endExclusive
            range
        }
    }

    private fun overlapLength(first: IntRange, second: IntRange): Int {
        val start = maxOf(first.first, second.first)
        val endExclusive = minOf(first.last + 1, second.last + 1)
        return (endExclusive - start).coerceAtLeast(0)
    }

    private fun findFocusedSegmentIndexForSplitPattern(
        currentSegments: List<BunsetsuSegmentState>,
        currentFocusedIndex: Int,
        nextSegments: List<BunsetsuSegmentState>
    ): Int {
        if (currentSegments.size == 1 && nextSegments.size > 1) {
            return 0
        }

        val currentRanges = buildBunsetsuSegmentRanges(currentSegments)
        val currentRange = currentRanges.getOrNull(currentFocusedIndex) ?: return 0
        val nextRanges = buildBunsetsuSegmentRanges(nextSegments)

        return nextRanges.indices.maxWithOrNull(
            compareBy<Int> { index ->
                overlapLength(currentRange, nextRanges[index])
            }.thenByDescending { index ->
                -kotlin.math.abs(nextRanges[index].first - currentRange.first)
            }
        ) ?: 0
    }

    private fun switchBunsetsuSplitPattern(
        delta: Int = 1,
    ): Boolean {
        if (!isBunsetsuCursorMoveSessionActive()) return false
        val mainView = mainLayoutBinding ?: return false
        if ((bunsetsuConversionSession?.splitPatterns?.size ?: 0) <= 1) return false

        launchBunsetsuOperation { session ->
            val nextPatternIndex =
                ((session.activeSplitPatternIndex + delta) % session.splitPatterns.size + session.splitPatterns.size) % session.splitPatterns.size
            val nextSplitPositions = session.splitPatterns[nextPatternIndex]
            val rebuiltSegments = buildBunsetsuSegments(
                input = session.conversionInput,
                splitPositions = nextSplitPositions,
                snapshot = session.conversionSnapshot,
            )
            if (rebuiltSegments.isEmpty()) {
                return@launchBunsetsuOperation
            }

            val nextFocusedIndex = findFocusedSegmentIndexForSplitPattern(
                currentSegments = session.segments,
                currentFocusedIndex = session.focusedIndex,
                nextSegments = rebuiltSegments
            )

            val switchedSession = session.copy(
                segments = rebuiltSegments,
                focusedIndex = nextFocusedIndex,
                activeSplitPatternIndex = nextPatternIndex
            )
            val prepared = prepareBunsetsuSegments(switchedSession)
            if (bunsetsuConversionSession !== session || !isBunsetsuCursorMoveSessionActive()) {
                return@launchBunsetsuOperation
            }
            bunsetsuPositionList = nextSplitPositions
            bunsetsuSplitPatterns = session.splitPatterns
            bunsetsuConversionSession = prepared
            renderBunsetsuConversionSession(mainView)
        }
        return true
    }

    private fun updateSuggestionViewsForBunsetsuSegment(
        session: BunsetsuConversionSession,
        focusedIndex: Int,
        mainView: MainLayoutBinding,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                updateSuggestionViewsForBunsetsuSegment(
                    session = session,
                    focusedIndex = focusedIndex,
                    mainView = mainView
                )
            }
            return
        }
        if (session.segments.isEmpty()) return
        val safeFocusedIndex = focusedIndex.coerceIn(0, session.segments.lastIndex)
        val segment = session.segments[safeFocusedIndex]
        val displayedCandidates = segment.candidates
        setSuggestionAdaptersOnMain(
            candidates = displayedCandidates,
            fullCandidates = segment.candidates
        )

        val segmentHighlightIndex = if (segment.candidates.isEmpty()) {
            RecyclerView.NO_POSITION
        } else {
            segment.selectedIndex.coerceIn(0, segment.candidates.lastIndex)
        }
        val displayedHighlightIndex = when {
            segmentHighlightIndex == RecyclerView.NO_POSITION -> RecyclerView.NO_POSITION
            else -> bunsetsuCandidateIndexToDisplayedIndex(
                segmentIndex = segmentHighlightIndex,
                displayedCandidates = displayedCandidates
            )
        }
        suggestionAdapter?.updateHighlightPosition(displayedHighlightIndex)

        if (displayedHighlightIndex != RecyclerView.NO_POSITION) {
            mainView.suggestionRecyclerView.smoothScrollToPosition(displayedHighlightIndex)
        }

        if (false
        ) {
        }
    }

    private fun renderBunsetsuConversionSession(
        mainView: MainLayoutBinding,
    ) {
        val session = bunsetsuConversionSession ?: return
        val focusedIndex = session.focusedIndex.coerceIn(0, session.segments.lastIndex)
        val segments = session.segments
        val convertedText = segments.joinToString(separator = "") { it.displayText }
        val text = convertedText + session.tailText
        val highlightStart = segments
            .take(focusedIndex)
            .sumOf { it.displayText.length }
        val focusedSegment = segments[focusedIndex]
        val highlightEnd = highlightStart + focusedSegment.displayText.length

        updateSuggestionViewsForBunsetsuSegment(
            session = session,
            focusedIndex = focusedIndex,
            mainView = mainView
        )

        applyBunsetsuComposingText(
            text = text,
            segments = segments,
            tailText = session.tailText,
            highlightStart = highlightStart,
            highlightEnd = highlightEnd,
            backgroundColor = if (customComposingTextPreference == true) {
                inputConversionBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.orange)
            } else {
                getColor(com.kazumaproject.core.R.color.orange)
            },
            textColor = if (customComposingTextPreference == true) {
                inputConversionTextColor
            } else {
                null
            }
        )
        updateUIinHenkan(mainView, session.rawInput)
    }

    private fun applyBunsetsuComposingText(
        text: String,
        segments: List<BunsetsuSegmentState>,
        tailText: String,
        highlightStart: Int,
        highlightEnd: Int,
        @ColorInt backgroundColor: Int,
        @ColorInt textColor: Int? = null
    ) {
        val spannableString = SpannableString(text)
        val safeStart = highlightStart.coerceIn(0, text.length)
        val safeEnd = highlightEnd.coerceIn(safeStart, text.length)
        val spanFlag = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING

        spannableString.apply {
            setSpan(
                BackgroundColorSpan(backgroundColor),
                safeStart,
                safeEnd,
                spanFlag
            )

            textColor?.let { color ->
                setSpan(
                    ForegroundColorSpan(color),
                    safeStart,
                    safeEnd,
                    spanFlag
                )
            }

            var segmentStart = 0
            segments.forEach { segment ->
                val segmentEnd = (segmentStart + segment.displayText.length).coerceAtMost(length)
                if (segmentEnd > segmentStart) {
                    setSpan(
                        UnderlineSpan(),
                        segmentStart,
                        segmentEnd,
                        spanFlag
                    )
                }
                segmentStart = segmentEnd
            }

            if (tailText.isNotEmpty()) {
                val tailStart = (text.length - tailText.length).coerceAtLeast(0)
                if (tailStart < length) {
                    setSpan(
                        UnderlineSpan(),
                        tailStart,
                        length,
                        spanFlag
                    )
                }
            }
        }

        setComposingText(spannableString, 1)
    }

    private fun clearBunsetsuConversionSession() {
        bunsetsuSessionGeneration++
        bunsetsuConversionSession = null
        bunsetusMultipleDetect = false
    }

    private fun restoreRawInputFromBunsetsuSession() {
        val session = bunsetsuConversionSession ?: return
        val rawInput = session.rawInput
        val shouldForceRefresh = inputString.value == rawInput
        clearBunsetsuConversionSession()
        val spannableString = SpannableString(rawInput)
        setComposingTextAfterEdit(
            inputString = rawInput,
            spannableString = spannableString,
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionAfterBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.blue)
            } else {
                getColor(com.kazumaproject.core.R.color.blue)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            }
        )
        setSuggestionAdaptersOnMain(emptyList())
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        if (false
        ) {
            currentHighlightIndex = RecyclerView.NO_POSITION
        }
        _inputString.update { rawInput }
        if (shouldForceRefresh) {
            mainLayoutBinding?.let { mainView ->
                scope.launch {
                    processInputString(rawInput, mainView)
                }
            }
        }
    }

    private fun exitBunsetsuCursorMoveSessionToRawInput(): String {
        val rawInput = bunsetsuConversionSession?.rawInput ?: inputString.value
        restoreRawInputFromBunsetsuSession()
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        if (false
        ) {
            currentHighlightIndex = RecyclerView.NO_POSITION
        }
        isFirstClickHasStringTail = false
        return rawInput
    }

    /**
     * necookey: Mozc/ATOK-style bunsetsu resizing. Moves the end of the focused bunsetsu by one
     * character; the reading after it is re-converted and re-split by Sumire. Bunsetsu before the
     * focused one keep their current choice. Returns false when no bunsetsu session is active.
     */
    private fun resizeFocusedBunsetsuSegment(
        delta: Int,
    ): Boolean {
        if (!isBunsetsuCursorMoveSessionActive()) return false
        val mainView = mainLayoutBinding ?: return false
        launchBunsetsuOperation { session ->
            val reading = session.conversionInput
            val readings = session.segments.map { it.reading }
            if (readings.joinToString(separator = "") != reading) return@launchBunsetsuOperation
            val focusedIndex = session.focusedIndex.coerceIn(0, session.segments.lastIndex)
            val resize = BunsetsuRangeEditor.resizeFocused(
                reading = reading,
                boundaries = BunsetsuRangeEditor.boundariesOf(readings),
                focusedIndex = focusedIndex,
                delta = delta,
            ) ?: return@launchBunsetsuOperation

            val focusedReading = reading.substring(resize.focusedStart, resize.focusedEnd)
            val remainder = reading.substring(resize.remainderStart)
            val remainderSegments: List<BunsetsuSegmentState>
            val remainderSplits: List<Int>
            if (remainder.isEmpty()) {
                remainderSegments = emptyList()
                remainderSplits = emptyList()
            } else {
                val result = queryBunsetsuConversion(remainder)
                if (bunsetsuConversionSession !== session) return@launchBunsetsuOperation
                remainderSplits = resolveInitialBunsetsuSplitPositions(
                    remainder, result.candidates, result.bunsetsuResult,
                )
                val remainderSnapshot = BunsetsuConversionSnapshot(
                    input = remainder,
                    candidates = result.candidates,
                    paths = result.candidateSegmentsByString,
                    splitPatterns = result.bunsetsuResult?.splitPatterns.orEmpty(),
                    initialSplitPositions = remainderSplits,
                )
                remainderSegments = buildBunsetsuSegments(remainder, remainderSplits, remainderSnapshot)
                    .ifEmpty { listOf(BunsetsuSegmentState(reading = remainder, displayText = remainder)) }
            }
            val segments = session.segments.take(focusedIndex) +
                BunsetsuSegmentState(reading = focusedReading, displayText = focusedReading) +
                remainderSegments
            if (segments.joinToString(separator = "") { it.reading } != reading) {
                Timber.w("resizeFocusedBunsetsuSegment: segment readings do not cover the input")
                return@launchBunsetsuOperation
            }
            val boundaries = BunsetsuRangeEditor.boundariesOf(segments.map { it.reading })
            val splits = BunsetsuRangeEditor.interiorSplits(boundaries)
            val resized = session.copy(
                segments = segments,
                focusedIndex = focusedIndex,
                splitPatterns = listOf(splits) + session.splitPatterns.filter { it != splits },
                activeSplitPatternIndex = 0,
            )
            val prepared = prepareBunsetsuSegments(resized)
            if (bunsetsuConversionSession !== session || !isBunsetsuCursorMoveSessionActive()) {
                return@launchBunsetsuOperation
            }
            bunsetsuPositionList = splits
            bunsetsuSplitPatterns = prepared.splitPatterns
            bunsetsuConversionSession = prepared
            renderBunsetsuConversionSession(mainView)
        }
        return true
    }

    /** Custom keyboard arrow tap during conversion always resizes the focused bunsetsu; long-press moves focus. */
    private fun handleBunsetsuArrowTap(delta: Int): Boolean = resizeFocusedBunsetsuSegment(delta)

    private fun moveFocusedBunsetsuSegment(
        delta: Int,
    ): Boolean {
        if (!isBunsetsuCursorMoveSessionActive()) return false
        val mainView = mainLayoutBinding ?: return false
        launchBunsetsuOperation { session ->
            val nextIndex = (session.focusedIndex + delta).coerceIn(0, session.segments.lastIndex)
            if (nextIndex == session.focusedIndex) return@launchBunsetsuOperation
            val movedSession = session.copy(focusedIndex = nextIndex)
            val loadedSession = loadCandidatesForBunsetsuSegment(
                movedSession,
                segmentIndex = nextIndex
            )
            if (bunsetsuConversionSession !== session || !isBunsetsuCursorMoveSessionActive()) {
                return@launchBunsetsuOperation
            }
            bunsetsuConversionSession = loadedSession
            renderBunsetsuConversionSession(mainView)
        }
        return true
    }

    private fun cycleFocusedBunsetsuCandidate(
        delta: Int,
    ): Boolean {
        if (!isBunsetsuCursorMoveSessionActive()) return false
        val mainView = mainLayoutBinding ?: return false
        launchBunsetsuOperation { session ->
            val loadedSession = loadCandidatesForBunsetsuSegment(
                session,
                segmentIndex = session.focusedIndex
            )
            if (bunsetsuConversionSession !== session || !isBunsetsuCursorMoveSessionActive()) {
                return@launchBunsetsuOperation
            }
            val segment = loadedSession.segments[loadedSession.focusedIndex]
            if (segment.candidates.isEmpty()) {
                bunsetsuConversionSession = loadedSession
                renderBunsetsuConversionSession(mainView)
                return@launchBunsetsuOperation
            }

            val candidateCount = segment.candidates.size
            val nextIndex =
                ((segment.selectedIndex + delta) % candidateCount + candidateCount) % candidateCount
            val updatedSegment = segment.copy(
                selectedIndex = nextIndex,
                displayText = displayTextFromCandidate(segment.candidates[nextIndex]),
                overrideDisplayCandidate = null,
                explicitlySelected = true,
            )
            val updatedSegments = loadedSession.segments.toMutableList()
            updatedSegments[loadedSession.focusedIndex] = updatedSegment
            bunsetsuConversionSession = loadedSession.copy(segments = updatedSegments)
            renderBunsetsuConversionSession(mainView)
        }
        return true
    }

    private fun commitBunsetsuConversionSession(explicitlySelected: Boolean): Boolean {
        val session = bunsetsuConversionSession ?: return false
        val commitString = session.segments.joinToString(separator = "") { it.displayText }
        val tailText = session.tailText
        if (tailText.isEmpty()) {
            var pos = 0
            Phase1Diagnostics.resolveTeacherOnCommit(
                session.segments.map { segment ->
                    Triple(pos, pos + segment.reading.length, segment.displayText)
                        .also { pos += segment.reading.length }
                },
                reading = session.rawInput,
            )
            // Hark案B影評価: 長い間と文節境界の一致を数える（既定オフ）。
            var boundaryPos = 0
            Phase1Diagnostics.finishPauseBoundary(
                session.rawInput.length,
                session.segments.mapNotNull { segment ->
                    boundaryPos += segment.reading.length
                    boundaryPos.takeIf { it in 1 until session.rawInput.length }
                }.toSet(),
                route = "bunsetsu_commit",
            )
            if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
        } else {
            Phase1Diagnostics.discardPauseBoundary("partial_bunsetsu", seedBaseline = true)
        }
        recordBunsetsuLearning(
            originalReading = session.rawInput,
            segments = session.segments,
            complete = tailText.isEmpty(),
            explicitlySelected = explicitlySelected,
        )
        if (tailText.isEmpty()) {
            finalizeBunsetsuReconversion(
                originalReading = session.rawInput,
                committedText = commitString
            )
        }
        beginBatchEdit()
        try {
            setComposingText("", 0)
            finishComposingText()
            commitText(commitString, 1)
            if (tailText.isNotEmpty()) {
                val spannableString = SpannableString(tailText)
                setComposingTextAfterEdit(
                    inputString = tailText,
                    spannableString = spannableString,
                    backgroundColor = if (customComposingTextPreference == true) {
                        inputCompositionAfterBackgroundColor
                            ?: getColor(com.kazumaproject.core.R.color.blue)
                    } else {
                        getColor(com.kazumaproject.core.R.color.blue)
                    },
                    textColor = if (customComposingTextPreference == true) {
                        inputCompositionTextColor
                    } else {
                        null
                    }
                )
            }
        } finally {
            endBatchEdit()
        }
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        if (tailText.isNotEmpty()) retainSuggestionRowsUntilNextResult() else setSuggestionAdaptersOnMain(emptyList())
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        if (false
        ) {
            currentHighlightIndex = RecyclerView.NO_POSITION
        }
        isFirstClickHasStringTail = false
        stringInTail.set("")
        _inputString.update { tailText }
        clearBunsetsuConversionSession()
        return true
    }

    private fun resetInputString() {
        Timber.d("resetInputString detect: $bunsetusMultipleDetect [${stringInTail.get()}]")
        val henkanActive = isHenkan.get()
        val tailIsEmpty = stringInTail.get().isEmpty()
        val shouldCommitIdle = !bunsetusMultipleDetect || tailIsEmpty
        if (!henkanActive && shouldCommitIdle) {
            requestCandidateRefresh(CandidateShowFlag.Idle)
        }
    }

    private fun resolveBaselineInputBehavior(): ResolvedInputBehavior {
        return inputBehaviorResolver.resolve(currentInputType)
    }

    private fun applyEffectiveInputBehavior(reason: String) {
        val previousInputBehavior = currentInputBehavior
        val forceQwertyEnglishDirectInput = false
        currentInputBehavior = RuntimeInputBehaviorPolicy.effective(
            baseline = baselineInputBehavior,
            shortcutOverride = shortcutInputBehaviorOverride,
            forceDirectCommit = forceQwertyEnglishDirectInput,
        )
        Timber.d(
            "applyEffectiveInputBehavior: reason=$reason baseline=$baselineInputBehavior " +
                    "override=$shortcutInputBehaviorOverride " +
                    "forceQwertyEnglishDirectInput=$forceQwertyEnglishDirectInput " +
                    "current=$currentInputBehavior"
        )

        when (
            RuntimeInputBehaviorPolicy.directCommitTransition(
                previous = previousInputBehavior,
                current = currentInputBehavior,
                startingNewInput = reason == "start input",
                canToggleSafely = canToggleRuntimeInputBehaviorSafely(),
                replaceComposingOnNextInput = false,
            )
        ) {
            DirectCommitTransition.NONE -> Unit
            DirectCommitTransition.CLEAR -> clearDirectCommitCompositionState("direct commit $reason")
            DirectCommitTransition.FINISH_AND_CLEAR -> {
                // commitText would replace the editor's active composing span.
                finishComposingText()
                clearDirectCommitCompositionState("direct commit $reason")
            }
        }
        updateShortcutActiveStates()
    }

    private fun resetRuntimeInputBehaviorForCurrentInput() {
        shortcutInputBehaviorOverride = null
        baselineInputBehavior = resolveBaselineInputBehavior()
        applyEffectiveInputBehavior("start input")
    }

    private fun refreshBaselineInputBehaviorForCurrentKeyboard(reason: String) {
        baselineInputBehavior = resolveBaselineInputBehavior()
        applyEffectiveInputBehavior(reason)
    }

    private fun toggleRuntimeInputBehaviorFromShortcut() {
        if (!canToggleRuntimeInputBehaviorSafely()) {
            return
        }

        shortcutInputBehaviorOverride =
            RuntimeInputBehaviorPolicy.toggledOverride(currentInputBehavior)
        applyEffectiveInputBehavior("shortcut input behavior toggle")
    }

    private fun canToggleRuntimeInputBehaviorSafely(): Boolean {
        return RuntimeInputBehaviorPolicy.canToggle(
            RuntimeInputBehaviorSafetyState(
                inputStringEmpty = inputString.value.isEmpty(),
                tailEmpty = stringInTail.get().isEmpty(),
                henkanActive = isHenkan.get(),
                bunsetsuMultipleDetect = bunsetusMultipleDetect,
                henkanPressedWithBunsetsuDetect = henkanPressedWithBunsetsuDetect,
                bunsetsuConversionSessionActive = bunsetsuConversionSession != null,
                bunsetsuCursorMoveSessionActive = isBunsetsuCursorMoveSessionActive(),
                candidateHighlightActive = currentHighlightIndex != RecyclerView.NO_POSITION,
            )
        )
    }

    private fun setCurrentInputType(attribute: EditorInfo?) {
        attribute?.apply {
            currentInputType = getCurrentInputTypeForIME2(this)
            currentInputModeForSession = defaultInputModeFor(currentInputType)
            Timber.d("setCurrentInputType: $currentInputType $inputType ${attribute.hintText} ${attribute.actionId} ${attribute.fieldName} ${attribute.inputType} ")
            when (currentInputType) {
                InputTypeForIME.Number,
                InputTypeForIME.NumberDecimal,
                InputTypeForIME.NumberPassword,
                InputTypeForIME.NumberSigned,
                InputTypeForIME.Phone,
                InputTypeForIME.Date,
                InputTypeForIME.Datetime,
                InputTypeForIME.Time,
                    -> _tenKeyQWERTYMode.update { TenKeyQWERTYMode.Number }

                else -> setFirstKeyboardType()
            }

            resetRuntimeInputBehaviorForCurrentInput()
            if (inputString.value.isEmpty() && stringInTail.get().isEmpty() && !isHenkan.get()) {
                mainLayoutBinding?.let { setDrawableToEnterKeyCorrespondingToImeOptions(it) }
            }
        }
    }

    private fun setFirstKeyboardType() {
        val firstItem = resolveKeyboardForDisplay(
            requestedType = null,
            savedPosition = null,
            source = "setFirstKeyboardType",
            applyOrientation = false
        ).resolvedKeyboard
        when (firstItem) {
            KeyboardType.CUSTOM -> _tenKeyQWERTYMode.update { TenKeyQWERTYMode.Custom }
        }
    }

    private fun setTabsToTabLayout(
        mainView: MainLayoutBinding
    ) {
        mainView.candidateTabLayout.removeAllTabs()

        candidateTabOrder.forEach { tabType ->
            val tab = mainView.candidateTabLayout.newTab()
            tab.text = getCandidateTabDisplayName(tabType)
            mainView.candidateTabLayout.addTab(tab)
        }
        // TabLayout recreates each TabView background; style the new views, not the old ones.
        applyCandidateTabAppearance(mainView.candidateTabLayout)
    }

    private fun getCandidateTabDisplayName(candidateTab: CandidateTab): String {
        return when (candidateTab) {
            CandidateTab.PREDICTION -> "予測"
            CandidateTab.CONVERSION -> "変換"
            CandidateTab.EISUKANA -> "英数カナ"
        }
    }

    private fun setCandidateTabLayout(
        mainView: MainLayoutBinding
    ) {
        mainView.candidateTabLayout.apply {
            applyCandidateTabAppearance(this)
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab?) {
                    tab?.let { t ->
                        val input = inputString.value
                        if (input.isNotEmpty()) {
                            val mode = CandidateQueryModeResolver.resolve(
                                tabVisible = true,
                                tabOrder = candidateTabOrder,
                                selectedPosition = t.position,
                            )
                            val token = candidateRequestTracker.begin(
                                input = input,
                                mode = mode,
                                editorMutationRevision = editorMutationRevision.current(),
                            )
                            ioScope.launch {
                                setCandidatesForMode(input, mainView, mode, token)
                                withContext(Dispatchers.Main) {
                                    hideFirstRowCandidatesInFullScreen(mainView)
                                }
                            }
                        }
                    }
                }

                override fun onTabUnselected(tab: TabLayout.Tab?) {

                }

                override fun onTabReselected(tab: TabLayout.Tab?) {

                }

            })
        }
    }

    private fun setSuggestionRecyclerView(
        mainView: MainLayoutBinding, flexboxLayoutManagerRow: FlexboxLayoutManager
    ) {
        suggestionAdapter?.let { adapter ->
            adapter.setOnItemClickListener { candidate, position ->
                val insertString = inputString.value
                // 並べ替え待ちで出したままの古い候補はタップさせない（最終結果で差し替わる）。
                if (heldCandidateUi.isHolding(insertString)) return@setOnItemClickListener
                val currentInputMode: InputMode = currentInputModeForSession
                setCandidateClick(
                    candidate = candidate,
                    insertString = insertString,
                    currentInputMode = currentInputMode,
                    position = position,
                    displayedCandidates = adapter.suggestions
                )
            }
            adapter.setOnItemLongClickListener { candidate, i ->
                Timber.d("Candidate long tap: $candidate $i")
                val insertString = inputString.value
                if (shouldShowCandidateLongPressActions(candidate)) {
                    val candidatePosition = resolveCandidateLongPressPosition(
                        candidate = candidate,
                        position = i,
                        displayedCandidates = adapter.suggestions
                    ) ?: return@setOnItemLongClickListener
                    showCandidateLongPressActions(
                        insertString = insertString,
                        candidate = candidate,
                        candidatePosition = candidatePosition
                    )
                }
            }

            adapter.setOnPhysicalKeyboardListener {
                mainView.apply {
                    if (customLayoutDefault.isVisible) {
                        disableKeyboardLayoutEditMode()
                        hideAllKeyboards()
                        // 候補だけの表示は従来の配置（浮いた候補帯をルートに戻す）
                        physicalKeyboardCandidateOnlyMode = true
                        syncFloatingCandidateBand(mainView, false)
                        val heightPx = dpToPx(40f)
                        val widthPx = ViewGroup.LayoutParams.MATCH_PARENT
                        (mainView.suggestionViewParent.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                            params.bottomMargin = heightPx
                            mainView.suggestionViewParent.layoutParams = params
                        }
                        (mainView.root.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                            params.width = widthPx
                            mainView.root.layoutParams = params
                        }
                    } else {
                        physicalKeyboardCandidateOnlyMode = false
                        val resolution = resolveKeyboardForDisplay(
                            requestedType = null,
                            savedPosition = null,
                            source = "physicalKeyboardToggle",
                            applyOrientation = false
                        )
                        currentKeyboardOrder = resolution.resolvedIndex ?: 0
                        showKeyboard(resolution.resolvedKeyboard, source = "physicalKeyboardToggle.display")
                        setKeyboardSizeSwitchKeyboard(mainView)
                    }
                }
            }

            adapter.setOnItemHelperIconClickListener { helperIcon ->
                when (helperIcon) {
                    SuggestionAdapter.HelperIcon.UNDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconClickListener
                        undoLastHistoryEntry()
                    }

                    SuggestionAdapter.HelperIcon.REDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconClickListener
                        redoLastHistoryEntry()
                    }

                    SuggestionAdapter.HelperIcon.RECONVERT -> {
                        performPendingReconversion()
                    }

                    SuggestionAdapter.HelperIcon.PASTE -> {
                        Timber.d("SuggestionAdapter.HelperIcon.PASTE: clicked")
                        pasteAction()
                        if (clipboardPreviewTapToDelete == true) {
                            refreshCandidateStripContent()
                        }
                    }
                }
            }
            adapter.setOnItemHelperIconLongClickListener { helperIcon ->
                when (helperIcon) {
                    SuggestionAdapter.HelperIcon.UNDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconLongClickListener
                        undoAllHistoryEntries()
                    }

                    SuggestionAdapter.HelperIcon.REDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconLongClickListener
                        redoAllHistoryEntries()
                    }

                    SuggestionAdapter.HelperIcon.RECONVERT -> Unit

                    SuggestionAdapter.HelperIcon.PASTE -> {
                        clipboardUtil.clearClipboard()
                        refreshCandidateStripContent()
                    }
                }
            }
            adapter.setOnCustomLayoutItemClickListener { position ->
                Unit
                selectCustomKeyboardTab(
                    index = position,
                    reason = CustomKeyboardSelectionReason.UserTabClick
                )
            }
            adapter.setOnShortcutItemClickListener { type ->
                handleShortcutAction(type, mainView)
            }
            adapter.setOnShortcutEntryClickListener {
                integratedShortcutEntryExpanded = !integratedShortcutEntryExpanded
                refreshCandidateStripContent()
            }
        }
        necookeyPredictionAdapter?.let { adapter ->
            adapter.setOnItemClickListener { candidate, position ->
                val insertString = inputString.value
                if (candidate.type == CANDIDATE_TYPE_FULL_TEXT_CHECK) {
                    // Hark案Dの提示: 確定済み区間の置換だけ（通常確定には流さない）。
                    applyFullTextSuggestion(candidate)
                    return@setOnItemClickListener
                }
                if (insertString.isEmpty()) {
                    // 未入力時の下段は後続候補。そのまま確定する。
                    commitZeroQuerySuccessor(candidate, position)
                    return@setOnItemClickListener
                }
                // 変換中に出したままの古い予測行はタップさせない。
                if (necookeyPredictionRowInput != insertString) return@setOnItemClickListener
                if (handleChipBarLowerRowClick(candidate, position)) return@setOnItemClickListener
                setCandidateClick(
                    candidate = candidate,
                    insertString = insertString,
                    currentInputMode = currentInputModeForSession,
                    position = position,
                    displayedCandidates = adapter.suggestions
                )
            }
            adapter.setOnItemLongClickListener { candidate, position ->
                val insertString = inputString.value
                if (insertString.isEmpty()) {
                    // 後続候補の長押しは学習削除（助詞の定番は学習行が無いので何も出ない）。
                    if (candidate in zeroQuerySuccessorCandidates &&
                        shouldShowCandidateLongPressActions(candidate)
                    ) {
                        showCandidateLongPressActions(
                            insertString = candidate.yomi.orEmpty(),
                            candidate = candidate,
                            candidatePosition = position,
                        )
                    }
                    return@setOnItemLongClickListener
                }
                if (necookeyPredictionRowInput != insertString) return@setOnItemLongClickListener
                if (isNecookeyActionCandidate(candidate) ||
                    ChipBarPresenter.isChipCandidate(candidate)
                ) {
                    return@setOnItemLongClickListener
                }
                if (shouldShowCandidateLongPressActions(candidate)) {
                    showCandidateLongPressActions(
                        insertString = insertString,
                        candidate = candidate,
                        candidatePosition = position,
                    )
                }
            }
        }
        suggestionAdapterFull?.let { adapter ->
            adapter.setOnItemClickListener { candidate, position ->
                val insertString = inputString.value
                val currentInputMode: InputMode = currentInputModeForSession
                setCandidateClick(
                    candidate = candidate,
                    insertString = insertString,
                    currentInputMode = currentInputMode,
                    position = position,
                    displayedCandidates = adapter.suggestions
                )
            }
            adapter.setOnItemLongClickListener { candidate, i ->
                Timber.d("Candidate long tap: $candidate $i")
                val insertString = inputString.value
                if (shouldShowCandidateLongPressActions(candidate)) {
                    val candidatePosition = resolveCandidateLongPressPosition(
                        candidate = candidate,
                        position = i,
                        displayedCandidates = adapter.suggestions
                    ) ?: return@setOnItemLongClickListener
                    showCandidateLongPressActions(
                        insertString = insertString,
                        candidate = candidate,
                        candidatePosition = candidatePosition
                    )
                }
            }
            adapter.setOnItemHelperIconClickListener { helperIcon ->
                when (helperIcon) {
                    SuggestionAdapter.HelperIcon.UNDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconClickListener
                        undoLastHistoryEntry()
                    }

                    SuggestionAdapter.HelperIcon.REDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconClickListener
                        redoLastHistoryEntry()
                    }

                    SuggestionAdapter.HelperIcon.RECONVERT -> {
                        performPendingReconversion()
                    }

                    SuggestionAdapter.HelperIcon.PASTE -> {
                        pasteAction()
                    }
                }
            }
            adapter.setOnItemHelperIconLongClickListener { helperIcon ->
                when (helperIcon) {
                    SuggestionAdapter.HelperIcon.UNDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconLongClickListener
                        undoAllHistoryEntries()
                    }

                    SuggestionAdapter.HelperIcon.REDO -> {
                        if (!isEditHistoryEnabled()) return@setOnItemHelperIconLongClickListener
                        redoAllHistoryEntries()
                    }

                    SuggestionAdapter.HelperIcon.RECONVERT -> Unit

                    SuggestionAdapter.HelperIcon.PASTE -> {
                        clipboardUtil.clearClipboard()
                        refreshCandidateStripContent()
                    }
                }
            }
        }
        mainView.suggestionRecyclerView.apply {
            itemAnimator = null
            isFocusable = false
        }

        mainView.candidatesRowView.apply {
            itemAnimator = null
            isFocusable = false
        }
        suggestionAdapter.apply {
            mainView.candidatesRowView.layoutManager = flexboxLayoutManagerRow
        }
        mainView.suggestionVisibility.setOnClickListener {
            _suggestionViewStatus.update { !it }
        }
        mainView.necookeyKanaButton?.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            commitKanaAsIs()
        }
    }

    private fun updateMainCandidateStripAfterListUpdated() {
        assertMainThread("updateMainCandidateStripAfterListUpdated")
        val binding = mainLayoutBinding ?: return
        measureDebugSection("IMEService.updateMainCandidateStripAfterListUpdated") {
            measureDebugSection("IMEService.scrollToPosition0") {
                binding.suggestionRecyclerView.scrollToPosition(0)
            }
        }
    }

    private fun anchorActiveSuggestionStripStartForLeadingContent() {
        assertMainThread("anchorActiveSuggestionStripStartForLeadingContent")
        measureDebugSection("IMEService.anchorActiveSuggestionStripStartForLeadingContent") {
            val binding = mainLayoutBinding ?: return@measureDebugSection
            binding.suggestionRecyclerView.scrollToPosition(0)
        }
    }

    private fun anchorActiveSuggestionStripStartIfLeadingContentExpected() {
        assertMainThread("anchorActiveSuggestionStripStartIfLeadingContentExpected")
        if (suggestionAdapter?.isStartAnchoredContentExpected() != true) return
        anchorActiveSuggestionStripStartForLeadingContent()
    }

    private fun setMainSuggestionColumn(
        mainView: MainLayoutBinding
    ) {
        assertMainThread("setMainSuggestionColumn")
        measureDebugSection("IMEService.setMainSuggestionColumn") {
            val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

            val columnNum = if (isPortrait) {
                candidateColumns ?: "1"
            } else {
                candidateColumnsLandscape ?: "1"
            }

            val recyclerView = mainView.suggestionRecyclerView
            val adapter = recyclerView.adapter ?: run {
                // Do not cache a layout created before the active adapter is attached.
                // Grid span lookup needs the adapter to keep shortcut items on one row.
                lastSuggestionLayoutKey = null
                return@measureDebugSection
            }

            val key = SuggestionLayoutKey(
                isPortrait = isPortrait,
                columnNum = columnNum,
                layoutKind = if (
                    columnNum == "1" ||
                    CandidateStripLayoutPolicy.shouldUseLinearHorizontalLayout(
                        currentCandidateStripContent
                    )
                ) {
                    SuggestionLayoutKind.LinearHorizontal
                } else {
                    SuggestionLayoutKind.GridHorizontal
                },
            )
            if (lastSuggestionLayoutKey == key && recyclerView.layoutManager != null) {
                return@measureDebugSection
            }

            lastSuggestionLayoutKey = key

            mainSuggestionGridSpacingDecoration?.let { decoration ->
                recyclerView.removeItemDecoration(decoration)
                mainSuggestionGridSpacingDecoration = null
            }

            if (key.layoutKind == SuggestionLayoutKind.LinearHorizontal) {
                recyclerView.layoutManager =
                    LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
                return@measureDebugSection
            }

            when (columnNum) {
                "1" -> {
                    recyclerView.layoutManager =
                        LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
                }

                "2", "3" -> {
                    val spanCount = columnNum.toInt()
                    val gridLayoutManager = GridLayoutManager(
                        this@IMEService, spanCount, GridLayoutManager.HORIZONTAL, false
                    )

                    gridLayoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                        override fun getSpanSize(position: Int): Int {
                            return when (adapter.getItemViewType(position)) {
                                SuggestionAdapter.VIEW_TYPE_EMPTY,
                                SuggestionAdapter.VIEW_TYPE_CLIPBOARD_PREVIEW,
                                SuggestionAdapter.VIEW_TYPE_SHORTCUT_ENTRY,
                                SuggestionAdapter.VIEW_TYPE_CUSTOM_LAYOUT_PICKER,
                                SuggestionAdapter.VIEW_TYPE_SHORTCUT -> spanCount
                                else -> 1
                            }
                        }
                    }

                    val spacingInPixels =
                        resources.getDimensionPixelSize(com.kazumaproject.core.R.dimen.grid_spacing)
                    val decoration = GridSpacingItemDecoration(
                        spanCount, spacingInPixels, true
                    )

                    recyclerView.layoutManager = gridLayoutManager
                    recyclerView.addItemDecoration(decoration)
                    mainSuggestionGridSpacingDecoration = decoration
                }
            }
        }
    }

    private fun toggleKeyboardLayoutEditMode(mainView: MainLayoutBinding) {
        if (keyboardLayoutEditState.value is KeyboardLayoutEditState.Enabled) {
            disableKeyboardLayoutEditMode()
            return
        }

        val surface = KeyboardLayoutEditSurface.Normal

        if (surface == KeyboardLayoutEditSurface.Normal && mainView.root.alpha == 0f) {
            disableKeyboardLayoutEditMode()
            return
        }

        closeViewsThatConflictWithKeyboardLayoutEdit()

        val target = KeyboardLayoutEditTarget.from(qwertyMode.value)
        val orientation = currentKeyboardLayoutEditOrientation()
        val state = KeyboardLayoutEditState.Enabled(
            surface = surface,
            target = target,
            orientation = orientation,
            values = when (surface) {
                KeyboardLayoutEditSurface.Normal -> readNormalKeyboardLayoutEditValues(
                    target = target,
                    orientation = orientation,
                )

                KeyboardLayoutEditSurface.Floating -> return
            },
        )

        val surfaceAdapter = when (surface) {
            KeyboardLayoutEditSurface.Normal -> {
                val targetView = resolveNormalKeyboardLayoutEditTargetView(mainView) ?: return
                val overlayParent = keyboardContainer
                    ?: (mainView.root.parent as? FrameLayout)
                    ?: mainView.root
                NormalKeyboardLayoutEditSurface(
                    parent = overlayParent,
                    targetView = targetView,
                    availableWidthProvider = {
                        overlayParent.width.takeIf { it > 0 }
                            ?: resources.displayMetrics.widthPixels
                    },
                )
            }

            KeyboardLayoutEditSurface.Floating -> return
        }

        _keyboardLayoutEditState.value = state
        keyboardLayoutEditController?.start(
            state = state,
            surfaceAdapter = surfaceAdapter,
            callbacks = KeyboardLayoutEditOverlayView.Callbacks(
                onNormalDraftChanged = { values ->
                    applyNormalKeyboardLayoutEditValues(values, persist = false)
                },
                onNormalEditCommitted = { values ->
                    applyNormalKeyboardLayoutEditValues(values, persist = true)
                },
                onFloatingDraftChanged = { values ->
                    Unit
                },
                onFloatingEditCommitted = { values ->
                    Unit
                },
                onReset = {
                    resetKeyboardLayoutEditValues()
                },
                onDone = {
                    disableKeyboardLayoutEditMode()
                },
            ),
        )
        updateShortcutActiveStates()
    }

    private fun isKeyboardLayoutEditModeActive(): Boolean {
        return keyboardLayoutEditState.value is KeyboardLayoutEditState.Enabled
    }

    private fun disableKeyboardLayoutEditMode(updateSurface: Boolean = true) {
        val activeState = keyboardLayoutEditState.value as? KeyboardLayoutEditState.Enabled

        if (
            keyboardLayoutEditState.value == KeyboardLayoutEditState.Disabled &&
            keyboardLayoutEditController?.isActive != true
        ) {
            return
        }
        keyboardLayoutEditController?.stop()
        _keyboardLayoutEditState.value = KeyboardLayoutEditState.Disabled
        updateShortcutActiveStates()
        if (updateSurface) {
            reloadKeyboardLayoutEditCachesFromPreferences()
            mainLayoutBinding?.let { updateKeyboardLayout(it) }
        }
    }

    private fun resetKeyboardLayoutEditValues() {
        val enabled = keyboardLayoutEditState.value as? KeyboardLayoutEditState.Enabled ?: return
        when (enabled.surface) {
            KeyboardLayoutEditSurface.Normal -> {
                val values = KeyboardLayoutEditValues.Normal(
                    heightDp = KeyboardLayoutEditConstraints.DefaultHeightDp,
                    widthPercent = KeyboardLayoutEditConstraints.DefaultWidthPercent,
                    bottomMarginDp = KeyboardLayoutEditConstraints.DefaultMarginDp,
                    marginStartDp = KeyboardLayoutEditConstraints.DefaultMarginDp,
                    marginEndDp = KeyboardLayoutEditConstraints.DefaultMarginDp,
                    positionIsEnd = true,
                )
                applyNormalKeyboardLayoutEditValues(values, persist = true)
                keyboardLayoutEditController?.updateValues(values)
            }

            KeyboardLayoutEditSurface.Floating -> {
                val values = KeyboardLayoutEditValues.Floating(
                    heightDp = KeyboardLayoutEditConstraints.DefaultHeightDp,
                    widthPercent = KeyboardLayoutEditConstraints.DefaultWidthPercent,
                )
                keyboardLayoutEditController?.updateValues(values)
            }
        }
    }

    private fun updateShortcutActiveStates() {
        val activeTypes = resolveShortcutActiveTypes(
            keyboardLayoutEditActive = keyboardLayoutEditState.value is KeyboardLayoutEditState.Enabled,
            inputBehavior = currentInputBehavior,
            liveConversionEnabled = isLiveConversionEnable == true,
            learningPaused = learningPausedForSession,
        )

        shortcutAdapter?.setActiveShortcutTypes(activeTypes)
        suggestionAdapter?.setActiveShortcutTypes(activeTypes)
    }

    private fun refreshShortcutAvailability() {
        val visibleItems = configuredShortcutItems
        currentShortcutItems = visibleItems
        shortcutAdapter?.submitList(visibleItems) {
            updateShortcutActiveStates()
        }
        updateShortcutActiveStates()
        refreshCandidateStripContent()
    }

    private fun toggleLiveConversionFromShortcut() {
        val next = isLiveConversionEnable != true

        isLiveConversionEnable = next
        val shouldShowLiveConversionCandidateYomi =
            next && showLiveConversionCandidateYomi
        listOfNotNull(suggestionAdapter, suggestionAdapterFull).forEach { adapter ->
            adapter.setShowCandidateYomiForLiveConversion(shouldShowLiveConversionCandidateYomi)
        }
        updateShortcutActiveStates()
        refreshCandidateStripContent()
    }

    private fun toggleLearningPauseFromShortcut() {
        learningPausedForSession = !learningPausedForSession
        if (learningPausedForSession) {
            conversionLearningSession.cancel()
        }
        updateShortcutActiveStates()
        Toast.makeText(
            this,
            if (learningPausedForSession) {
                R.string.learning_paused_message
            } else {
                R.string.learning_resumed_message
            },
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun closeViewsThatConflictWithKeyboardLayoutEdit() {
        if (keyboardSymbolViewState.value.isShown) {
            _keyboardSymbolViewState.value = SymbolKeyboardState()
        }
    }

    private fun currentKeyboardLayoutEditOrientation(): KeyboardLayoutEditOrientation {
        return KeyboardLayoutEditOrientation.from(
            resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        )
    }

    private fun resolveNormalKeyboardLayoutEditTargetView(mainView: MainLayoutBinding): View? {
        return listOf(
            mainView.customLayoutDefault,
            mainView.candidatesRowView,
        ).firstOrNull { it.isVisible } ?: mainView.customLayoutDefault
    }

    private fun readNormalKeyboardLayoutEditValues(
        target: KeyboardLayoutEditTarget,
        orientation: KeyboardLayoutEditOrientation,
    ): KeyboardLayoutEditValues.Normal {
        return when (orientation to target) {
            KeyboardLayoutEditOrientation.Portrait to KeyboardLayoutEditTarget.TenKeyFamily ->
                KeyboardLayoutEditValues.Normal(
                    heightDp = tenkeyHeightPreferenceValue ?: KeyboardLayoutEditConstraints.DefaultHeightDp,
                    widthPercent = tenkeyWidthPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultWidthPercent,
                    bottomMarginDp = tenkeyBottomMarginPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultMarginDp,
                    marginStartDp = tenkeyStartMarginPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultMarginDp,
                    marginEndDp = tenkeyEndMarginPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultMarginDp,
                    positionIsEnd = tenkeyPositionPreferenceValue ?: true,
                )

            else ->
                KeyboardLayoutEditValues.Normal(
                    heightDp = tenkeyHeightLandScapePreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultHeightDp,
                    widthPercent = tenkeyWidthLandScapePreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultWidthPercent,
                    bottomMarginDp = tenkeyLandScapeBottomMarginPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultMarginDp,
                    marginStartDp = tenkeyLandScapeStartMarginPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultMarginDp,
                    marginEndDp = tenkeyLandScapeEndMarginPreferenceValue
                        ?: KeyboardLayoutEditConstraints.DefaultMarginDp,
                    positionIsEnd = tenkeyLandScapePositionPreferenceValue ?: true,
                )
        }
    }

    private fun applyNormalKeyboardLayoutEditValues(
        values: KeyboardLayoutEditValues.Normal,
        persist: Boolean,
    ) {
        val enabled = keyboardLayoutEditState.value as? KeyboardLayoutEditState.Enabled ?: return
        val normalized = if (persist) {
            KeyboardLayoutEditConstraints.normalizeNormalForCommit(values)
        } else {
            KeyboardLayoutEditConstraints.normalizeNormalForDraft(values)
        }
        updateNormalKeyboardLayoutEditCaches(
            target = enabled.target,
            orientation = enabled.orientation,
            values = normalized,
        )
        if (persist) {
            saveNormalKeyboardLayoutEditValues(
                target = enabled.target,
                orientation = enabled.orientation,
                values = normalized,
            )
        }
        _keyboardLayoutEditState.value = enabled.copy(values = normalized)
        mainLayoutBinding?.let { updateKeyboardLayout(it) }
        keyboardLayoutEditController?.requestOverlayLayout()
    }

    private fun updateNormalKeyboardLayoutEditCaches(
        target: KeyboardLayoutEditTarget,
        orientation: KeyboardLayoutEditOrientation,
        values: KeyboardLayoutEditValues.Normal,
    ) {
        when (orientation to target) {
            KeyboardLayoutEditOrientation.Portrait to KeyboardLayoutEditTarget.TenKeyFamily -> {
                tenkeyHeightPreferenceValue = values.heightDp
                tenkeyWidthPreferenceValue = values.widthPercent
                tenkeyBottomMarginPreferenceValue = values.bottomMarginDp
                tenkeyStartMarginPreferenceValue = values.marginStartDp
                tenkeyEndMarginPreferenceValue = values.marginEndDp
                tenkeyPositionPreferenceValue = values.positionIsEnd
            }

            else -> {
                tenkeyHeightLandScapePreferenceValue = values.heightDp
                tenkeyWidthLandScapePreferenceValue = values.widthPercent
                tenkeyLandScapeBottomMarginPreferenceValue = values.bottomMarginDp
                tenkeyLandScapeStartMarginPreferenceValue = values.marginStartDp
                tenkeyLandScapeEndMarginPreferenceValue = values.marginEndDp
                tenkeyLandScapePositionPreferenceValue = values.positionIsEnd
            }
        }
    }

    private fun saveNormalKeyboardLayoutEditValues(
        target: KeyboardLayoutEditTarget,
        orientation: KeyboardLayoutEditOrientation,
        values: KeyboardLayoutEditValues.Normal,
    ) {
        when (orientation to target) {
            KeyboardLayoutEditOrientation.Portrait to KeyboardLayoutEditTarget.TenKeyFamily -> {
                appPreference.keyboard_height = values.heightDp
                appPreference.keyboard_width = values.widthPercent
                appPreference.keyboard_vertical_margin_bottom = values.bottomMarginDp
                appPreference.keyboard_margin_start_dp = values.marginStartDp
                appPreference.keyboard_margin_end_dp = values.marginEndDp
                appPreference.keyboard_position = values.positionIsEnd
            }

            else -> {
                appPreference.keyboard_height_landscape = values.heightDp
                appPreference.keyboard_width_landscape = values.widthPercent
                appPreference.keyboard_vertical_margin_bottom_landscape = values.bottomMarginDp
                appPreference.keyboard_margin_start_dp_landscape = values.marginStartDp
                appPreference.keyboard_margin_end_dp_landscape = values.marginEndDp
                appPreference.keyboard_position_landscape = values.positionIsEnd
            }
        }
    }

    private fun reloadKeyboardLayoutEditCachesFromPreferences() {
        tenkeyHeightPreferenceValue = appPreference.keyboard_height
        tenkeyWidthPreferenceValue = appPreference.keyboard_width
        tenkeyPositionPreferenceValue = appPreference.keyboard_position
        tenkeyBottomMarginPreferenceValue = appPreference.keyboard_vertical_margin_bottom
        tenkeyStartMarginPreferenceValue = appPreference.keyboard_margin_start_dp
        tenkeyEndMarginPreferenceValue = appPreference.keyboard_margin_end_dp
        tenkeyHeightLandScapePreferenceValue = appPreference.keyboard_height_landscape
        tenkeyWidthLandScapePreferenceValue = appPreference.keyboard_width_landscape
        tenkeyLandScapePositionPreferenceValue = appPreference.keyboard_position_landscape
        tenkeyLandScapeBottomMarginPreferenceValue =
            appPreference.keyboard_vertical_margin_bottom_landscape
        tenkeyLandScapeStartMarginPreferenceValue =
            appPreference.keyboard_margin_start_dp_landscape
        tenkeyLandScapeEndMarginPreferenceValue =
            appPreference.keyboard_margin_end_dp_landscape
    }

    private fun resolvedFixedHeightPx(view: View, fallbackDp: Float): Int {
        val layoutHeight = view.layoutParams?.height ?: 0
        return when {
            view.height > 0 -> view.height
            view.measuredHeight > 0 -> view.measuredHeight
            layoutHeight > 0 -> layoutHeight
            else -> dpToPx(fallbackDp)
        }
    }

    private fun candidateTabHeightPx(mainView: MainLayoutBinding): Int {
        return resolvedFixedHeightPx(mainView.candidateTabLayout, fallbackDp = 36f)
    }

    private fun shortcutToolbarHeightPx(): Int {
        val toolbarHeightDp = shortcutToolbarHeightDp.coerceIn(
            AppPreference.SHORTCUT_TOOLBAR_HEIGHT_MIN_DP,
            AppPreference.SHORTCUT_TOOLBAR_HEIGHT_MAX_DP
        )
        return applicationContext.dpToPx(toolbarHeightDp)
    }

    private fun shortcutToolbarIconSizePx(toolbarHeightDp: Int = shortcutToolbarHeightDp): Int {
        val normalizedToolbarHeightDp = toolbarHeightDp.coerceIn(
            AppPreference.SHORTCUT_TOOLBAR_HEIGHT_MIN_DP,
            AppPreference.SHORTCUT_TOOLBAR_HEIGHT_MAX_DP
        )
        val iconSizeDp = appPreference.resolveShortcutToolbarIconSizeDp(
            toolbarHeightDp = normalizedToolbarHeightDp,
            iconSizeDp = shortcutToolbarIconSizeDp
        )
        return applicationContext.dpToPx(iconSizeDp)
    }

    private fun applyShortcutToolbarSize(
        mainView: MainLayoutBinding,
        forceLayout: Boolean
    ) {
        val toolbarHeightDp = shortcutToolbarHeightDp.coerceIn(
            AppPreference.SHORTCUT_TOOLBAR_HEIGHT_MIN_DP,
            AppPreference.SHORTCUT_TOOLBAR_HEIGHT_MAX_DP
        )
        val toolbarHeightPx = applicationContext.dpToPx(toolbarHeightDp)
        val iconSizePx = shortcutToolbarIconSizePx(toolbarHeightDp)
        val toolbarLayoutParams = mainView.shortcutToolbarRecyclerview.layoutParams
        if (forceLayout || toolbarLayoutParams.height != toolbarHeightPx) {
            mainView.shortcutToolbarRecyclerview.layoutParams =
                toolbarLayoutParams.apply {
                    height = toolbarHeightPx
                }
        }
        shortcutAdapter?.setShortcutToolbarSize(
            toolbarHeightPx = toolbarHeightPx,
            iconSizePx = iconSizePx
        )
    }

    // ------------------------------------------------------------------------------------------
    // necookey 浮いた候補帯（docs/CHIP_BAR.md「2026-10-30 浮いた候補帯」）
    //
    // 文節チップ方式のとき、候補欄（suggestionView_parent）をキーボードのルート（幅・位置・左右の余白の設定で狭くなる）から
    // IME のコンテナ（常に画面幅）へ移し、キーボードの上に少し離して浮かべる。中身（上段チップ列・下段の候補、
    // 未入力時の従来の候補行・ツールバー、展開ボタン）とその処理は変えない。設定オフ・記号キーボード・物理キーボード用の
    // 候補だけの表示ではルートの元の位置に戻す（従来の配置）。
    // ------------------------------------------------------------------------------------------

    private fun isFloatingCandidateBandActive(mainView: MainLayoutBinding): Boolean {
        val band = mainView.suggestionViewParent
        val container = keyboardContainer ?: return false
        return floatingBandView === band && band.parent === container
    }

    /** Main. 候補欄をコンテナ（浮いた帯）とキーボードのルートの間で付け替える。 */
    private fun syncFloatingCandidateBand(mainView: MainLayoutBinding, float: Boolean) {
        val band = mainView.suggestionViewParent
        val root = mainView.root
        val container = keyboardContainer
        if (floatingBandView != null && floatingBandView !== band) {
            // setupKeyboardView で作り直した（古い帯はコンテナごと捨てられている）
            floatingBandView = null
            floatingBandSavedParams = null
        }
        if (float && container != null && root.parent === container) {
            if (band.parent === container) {
                floatingBandView = band
                return
            }
            (band.parent as? ViewGroup)?.let { parent ->
                if (parent === root) floatingBandRootIndex = root.indexOfChild(band).coerceAtLeast(0)
                parent.removeView(band)
            }
            floatingBandSavedParams = (band.layoutParams as? FrameLayout.LayoutParams)
                ?.let { FrameLayout.LayoutParams(it) }
            container.addView(
                band,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
                )
            )
            floatingBandView = band
            applyFloatingCandidateBandChrome(band, floating = true)
            return
        }
        if (band.parent === root) {
            floatingBandView = null
            return
        }
        (band.parent as? ViewGroup)?.removeView(band)
        val params = floatingBandSavedParams ?: FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        root.addView(band, floatingBandRootIndex.coerceIn(0, root.childCount), params)
        floatingBandView = null
        floatingBandSavedParams = null
        applyFloatingCandidateBandChrome(band, floating = false)
    }

    /** 浮いた見た目: 背景（テーマ・スキン・独自配色が塗ったもの）はそのまま、角を丸めて切り抜き、少し影を付ける。 */
    private fun applyFloatingCandidateBandChrome(band: View, floating: Boolean) {
        if (floating) {
            val radius = applicationContext.dpToPx(FloatingCandidateBand.CORNER_RADIUS_DP).toFloat()
            band.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                    outline.alpha = 1f
                }
            }
            band.clipToOutline = true
            band.elevation = applicationContext.dpToPx(FloatingCandidateBand.ELEVATION_DP).toFloat()
        } else {
            band.outlineProvider = ViewOutlineProvider.BACKGROUND
            band.clipToOutline = false
            band.elevation = 0f
        }
    }

    /** 帯の位置: 画面幅（左右に少し余白）、キーボードのルートの上端から少し上。高さは候補欄の予算そのまま。 */
    private fun applyFloatingCandidateBandParams(
        mainView: MainLayoutBinding,
        geometry: FloatingCandidateBand.Geometry,
        forceLayout: Boolean,
    ) {
        val band = mainView.suggestionViewParent
        val params = band.layoutParams as? FrameLayout.LayoutParams ?: return
        val gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        val changed = forceLayout ||
            params.width != ViewGroup.LayoutParams.MATCH_PARENT ||
            params.height != geometry.bandHeightPx ||
            params.bottomMargin != geometry.bandBottomMarginPx ||
            params.topMargin != geometry.bandTopMarginPx ||
            params.leftMargin != geometry.bandSideMarginPx ||
            params.rightMargin != geometry.bandSideMarginPx ||
            params.gravity != gravity
        if (!changed) return
        params.width = ViewGroup.LayoutParams.MATCH_PARENT
        params.height = geometry.bandHeightPx
        params.bottomMargin = geometry.bandBottomMarginPx
        params.topMargin = geometry.bandTopMarginPx
        params.leftMargin = geometry.bandSideMarginPx
        params.rightMargin = geometry.bandSideMarginPx
        params.gravity = gravity
        band.layoutParams = params
    }

    private fun applyCandidateTabSuggestionOffset(
        mainView: MainLayoutBinding,
        showCandidateTab: Boolean
    ) {
        // 浮いた候補帯の余白は applyFloatingCandidateBandParams が持つ（タブはルートの上端、帯の下に出る）
        if (isFloatingCandidateBandActive(mainView)) return
        val tabOffset = if (showCandidateTab) candidateTabHeightPx(mainView) else 0
        (mainView.suggestionViewParent.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            if (params.topMargin != tabOffset) {
                params.topMargin = tabOffset
                mainView.suggestionViewParent.layoutParams = params
            }
        }
    }

    private fun shouldUseIndependentShortcutToolbar(): Boolean {
        return resolveCandidateStripPresentation(
            content = currentCandidateStripContent
        ).showIndependentShortcutToolbar
    }

    private fun resolveCandidateStripPresentation(
        candidatesShown: Boolean = shortcutToolbarHiddenForCandidates,
        resetCandidateTabSelection: Boolean = false,
        content: CandidateStripContent = currentCandidateStripContent,
        symbolKeyboardShown: Boolean = keyboardSymbolViewState.value.isShown,
    ): CandidateStripPresentation {
        return CandidateStripPresentationPolicy.resolve(
            CandidateStripPresentationState(
                candidateTabVisible = candidateTabVisibility == true,
                candidatesShown = candidatesShown && !suppressSuggestions,
                resetCandidateTabSelection = resetCandidateTabSelection,
                shortcutToolbarVisible = shortcutTollbarVisibility == true,
                shortcutToolbarIntegratedInSuggestion = shortcutToolbarIntegratedInSuggestion == true,
                inputStringEmpty = inputString.value.isEmpty(),
                tailEmpty = stringInTail.get().isEmpty(),
                clipboardPreviewShown = content.hasClipboardPreview(),
                suggestionsEmpty = content !is CandidateStripContent.Candidates,
                customLayoutPickerShown = content is CandidateStripContent.CustomLayoutPicker,
                symbolKeyboardShown = symbolKeyboardShown,
                shortcutToolbarHiddenForCandidates = shortcutToolbarHiddenForCandidates,
            )
        )
    }

    private fun updateCandidateStripPresentation(
        mainView: MainLayoutBinding,
        candidatesShown: Boolean = shortcutToolbarHiddenForCandidates,
        resetCandidateTabSelection: Boolean = false
    ) {
        assertMainThread("updateCandidateStripPresentation")
        val presentation = resolveCandidateStripPresentation(
            candidatesShown = candidatesShown,
            resetCandidateTabSelection = resetCandidateTabSelection,
            content = currentCandidateStripContent
        )
        applyCandidateStripPresentation(presentation)
    }

    private fun CandidateStripContent.hasClipboardPreview(): Boolean {
        return this is CandidateStripContent.EmptyState && clipboardPreview != null
    }

    private fun applyCandidateStripPresentation(presentation: CandidateStripPresentation) {
        val mainView = mainLayoutBinding ?: return
        applyCandidateTabSuggestionOffset(mainView, presentation.showCandidateTab)
        mainView.candidateTabLayout.isVisible = presentation.showCandidateTab
        if (presentation.resetCandidateTabSelection) {
            val tab = mainView.candidateTabLayout.getTabAt(0)
            mainView.candidateTabLayout.selectTab(tab)
        }
        if (presentation.showIndependentShortcutToolbar) {
            mainView.shortcutToolbarRecyclerview.isVisible = true
        } else {
            mainView.shortcutToolbarRecyclerview.isVisible = false
        }
    }

    private fun collapseShortcutEntryExpansion(refreshContent: Boolean = true) {
        if (!integratedShortcutEntryExpanded) return
        integratedShortcutEntryExpanded = false
        if (refreshContent) {
            refreshCandidateStripContent()
        }
    }

    private fun handleShortcutAction(type: ShortcutType, mainView: MainLayoutBinding) {
        when (type) {
            ShortcutType.SETTINGS -> {
                launchSettingsActivity("setting_fragment_request")
            }

            ShortcutType.EMOJI -> {
                _keyboardSymbolViewState.value = SymbolKeyboardState(
                    isShown = !_keyboardSymbolViewState.value.isShown
                )
                stringInTail.set("")
                finishComposingText()
                setComposingText("", 0)
            }

            ShortcutType.KEYBOARD_PICKER -> {
                showKeyboardPicker()
            }

            ShortcutType.KEYBOARD_LAYOUT_EDIT -> {
                toggleKeyboardLayoutEditMode(mainView)
            }

            ShortcutType.INPUT_BEHAVIOR_TOGGLE -> {
                toggleRuntimeInputBehaviorFromShortcut()
            }

            ShortcutType.LIVE_CONVERSION_TOGGLE -> {
                toggleLiveConversionFromShortcut()
            }

            ShortcutType.LEARNING_PAUSE -> {
                toggleLearningPauseFromShortcut()
            }

            ShortcutType.SELECT_ALL -> {
                selectAllText()
            }

            ShortcutType.COPY -> {
                copyAction()
            }

            ShortcutType.PASTE -> {
                pasteAction()
            }

            ShortcutType.VOICE_INPUT -> {
                startVoiceInput(mainView)
            }

            ShortcutType.CLIP_BOARD -> {
                _keyboardSymbolViewState.value = SymbolKeyboardState(
                    isShown = true,
                    mode = SymbolMode.CLIPBOARD
                )
                stringInTail.set("")
                finishComposingText()
                setComposingText("", 0)
            }
        }
    }

    private fun setShortCutAdapter(
        mainView: MainLayoutBinding
    ) {
        mainView.shortcutToolbarRecyclerview.apply {
            layoutManager =
                LinearLayoutManager(this@IMEService, LinearLayoutManager.HORIZONTAL, false)
            adapter = shortcutAdapter
        }
        val iconColor = resolveCandidateShortcutIconColor()
        shortcutAdapter?.setIconColor(iconColor)
        suggestionAdapter?.setShortcutIconColor(iconColor)
        shortcutAdapter?.onItemClicked = { type ->
            handleShortcutAction(type, mainView)
        }
    }

    private fun setSymbolKeyboard(
        mainView: MainLayoutBinding,
        symbolView: CustomSymbolKeyboardView = mainView.keyboardSymbolView,
    ) {
        symbolView.apply {
            setLifecycleOwner(this@IMEService)
            setOnReturnToTenKeyButtonClickListener(object : ReturnToTenKeyButtonClickListener {
                override fun onClick() {
                    _keyboardSymbolViewState.value = SymbolKeyboardState(
                        isShown = !_keyboardSymbolViewState.value.isShown
                    )
                    finishComposingText()
                    setComposingText("", 0)
                }
            })
            setOnDeleteButtonSymbolViewClickListener(object : DeleteButtonSymbolViewClickListener {
                override fun onClick() {
                    if (!deleteKeyLongKeyPressed.get()) {
                        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                    }
                    stopDeleteLongPress()
                }
            })

            setOnDeleteButtonFingerUpListener {
                stopDeleteLongPress()
            }
            setOnDeleteButtonSymbolViewLongClickListener(object :
                DeleteButtonSymbolViewLongClickListener {
                override fun onLongClickListener() {
                    onDeleteLongPressUp.set(true)
                    deleteLongPress()
                    _dakutenPressed.value = false
                    englishSpaceKeyPressed.set(false)
                    deleteKeyLongKeyPressed.set(true)
                }
            })
            /** ここで絵文字を追加 **/
            setOnSymbolRecyclerViewItemClickListener(object : SymbolRecyclerViewItemClickListener {
                override fun onClick(symbol: ClickedSymbol) {
                    commitText(symbol.symbol, 1)
                    CoroutineScope(Dispatchers.IO).launch {
                        clickedSymbolRepository.insert(
                            mode = symbol.mode, symbol = symbol.symbol
                        )
                    }
                }
            })
            setOnSymbolRecyclerViewItemLongClickListener(object :
                SymbolRecyclerViewItemLongClickListener {
                override fun onLongClick(symbol: ClickedSymbol, position: Int) {
                    CoroutineScope(Dispatchers.IO).launch {
                        clickedSymbolRepository.delete(
                            mode = symbol.mode, symbol = symbol.symbol
                        )
                    }
                }
            })
            setOnImageItemClickListener { bitmap -> pasteImageAction(bitmap) }
            setOnClipboardItemClickListener { item ->
                pasteClipboardHistoryItem(item)
            }
            setOnClipboardItemLongClickListener { item, action ->
                handleClipboardHistoryItemAction(item, action)
            }
            setClipboardHistoryEnabled(isClipboardHistoryFeatureEnabled)
            setOnClipboardHistoryToggleListener(this@IMEService)
            setDefaultEmojiSkinTone(defaultEmojiSkinTonePreference)
            setOnDefaultEmojiSkinToneChangeListener { skinTone ->
                // 既定の肌色は 2026-10-30 に固定（設定削除）。記号キーボードでの変更はこの入力の間だけ効き、保存しない。
                defaultEmojiSkinTonePreference = skinTone
            }
        }

    }

    private suspend fun setSymbols(mainView: MainLayoutBinding) {
        val engine = awaitKanaKanjiEngineOrNull() ?: return
        coroutineScope {
            if (cachedEmoji == null || cachedEmoticons == null || cachedSymbols == null) {
                val emojiDeferred =
                    async(Dispatchers.Default) { engine.getSymbolEmojiCandidates() }
                val emoticonDeferred =
                    async(Dispatchers.Default) { engine.getSymbolEmoticonCandidates() }
                val symbolDeferred =
                    async(Dispatchers.Default) { engine.getSymbolCandidates() }
                cachedEmoji = emojiDeferred.await()
                cachedEmoticons = emoticonDeferred.await()
                cachedSymbols = symbolDeferred.await()
            }
            val historyDeferred = async(Dispatchers.Default) { clickedSymbolRepository.getAll() }
            cachedClickedSymbolHistory =
                historyDeferred.await().sortedByDescending { it.timestamp }.distinctBy { it.symbol }
        }
        Timber.d("setSymbols: ${cachedEmoji?.size}")
        mainView.keyboardSymbolView.setSymbolLists(
            emojiList = cachedEmoji ?: emptyList(),
            emoticons = cachedEmoticons ?: emptyList(),
            symbols = cachedSymbols ?: emptyList(),
            clipBoardItems = currentClipboardItems,
            symbolsHistory = cachedClickedSymbolHistory ?: emptyList(),
            symbolMode = symbolKeyboardFirstItem ?: SymbolMode.EMOJI,
            defaultEmojiSkinTone = defaultEmojiSkinTonePreference

        )
    }

    private suspend fun setSymbolsClipboard(mainView: MainLayoutBinding) {
        val engine = awaitKanaKanjiEngineOrNull() ?: return
        coroutineScope {
            if (cachedEmoji == null || cachedEmoticons == null || cachedSymbols == null) {
                val emojiDeferred =
                    async(Dispatchers.Default) { engine.getSymbolEmojiCandidates() }
                val emoticonDeferred =
                    async(Dispatchers.Default) { engine.getSymbolEmoticonCandidates() }
                val symbolDeferred =
                    async(Dispatchers.Default) { engine.getSymbolCandidates() }
                cachedEmoji = emojiDeferred.await()
                cachedEmoticons = emoticonDeferred.await()
                cachedSymbols = symbolDeferred.await()
            }
            val historyDeferred = async(Dispatchers.Default) { clickedSymbolRepository.getAll() }
            cachedClickedSymbolHistory =
                historyDeferred.await().sortedByDescending { it.timestamp }.distinctBy { it.symbol }
        }
        Timber.d("setSymbols: ${cachedEmoji?.size}")
        mainView.keyboardSymbolView.setSymbolLists(
            emojiList = cachedEmoji ?: emptyList(),
            emoticons = cachedEmoticons ?: emptyList(),
            symbols = cachedSymbols ?: emptyList(),
            clipBoardItems = currentClipboardItems,
            symbolsHistory = cachedClickedSymbolHistory ?: emptyList(),
            symbolMode = SymbolMode.CLIPBOARD,
            defaultEmojiSkinTone = defaultEmojiSkinTonePreference

        )
    }

    private fun clearSymbols() {
        cachedEmoji = null
        cachedEmoticons = null
        cachedSymbols = null
        cachedClickedSymbolHistory = null
    }

    private fun resolveCandidateLongPressPosition(
        candidate: Candidate,
        position: Int,
        displayedCandidates: List<Candidate>
    ): Int? {
        val session = bunsetsuConversionSession
        if (session == null || !isBunsetsuCursorMoveSessionActive()) {
            return position
        }
        if (session.segments.isEmpty()) return null

        val focusedIndex = session.focusedIndex.coerceIn(0, session.segments.lastIndex)
        val targetSegment = session.segments[focusedIndex]
        return when (
            val selection = displayedIndexToBunsetsuSelection(
                displayedCandidates = displayedCandidates,
                segmentCandidates = targetSegment.candidates,
                displayedIndex = position
            )
        ) {
            null -> null

            is BunsetsuDisplayedSelection.SegmentCandidate -> {
                if (selection.candidate == candidate) selection.segmentIndex else null
            }
        }
    }

    private fun setCandidateClick(
        candidate: Candidate,
        insertString: String,
        currentInputMode: InputMode,
        position: Int,
        displayedCandidates: List<Candidate>
    ) {
        Timber.d("setCandidateClick: $candidate")
        if (
            handleBunsetsuCandidateClick(
                candidate = candidate,
                position = position,
                displayedCandidates = displayedCandidates
            )
        ) {
            if (!isBunsetsuCursorMoveSessionActive()) {
                setCursorLeftAfterCommitPair(candidate.string)
                restoreKeyboardFromFullSuggestionViewIfNeeded()
            }
            return
        }
        Phase1Diagnostics.notePredictionPicked(candidate.string, candidate.commitText)
        Phase1Diagnostics.noteChipEffortPick(
            position,
            isS9 = chipBarState?.let { st ->
                st.aiMarks.any { it.surface == candidate.string } ||
                    st.aiSuggestions.any { it.surface == candidate.string }
            } == true,
        )
        recordListCorrection(candidate, insertString)
        if (insertString.isNotEmpty() && candidate.length.toInt() == insertString.length &&
            stringInTail.get().isEmpty()
        ) {
            // 候補タップで読み全体を確定したら教師も確定する（前は次文で abandoned になっていた）。
            Phase1Diagnostics.resolveTeacherOnCommit(
                teacherSegmentsOf(candidate, insertString), reading = insertString,
            )
            Phase1Diagnostics.finishPauseBoundary(
                insertString.length,
                pauseBoundaryBoundariesOf(candidate, insertString.length),
                route = "candidate_tap",
            )
            finishCorrectionDiagnostics(
                insertString,
                edited = chipBarState?.whole?.primary?.output?.let {
                    it != candidate.string
                } ?: true,
                route = "candidate_tap",
            )
            if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
            clearChipBarState()
        } else if (insertString.isNotEmpty()) {
            // 部分確定・尾ありは残りの読みと位置がずれるので照合しない。
            Phase1Diagnostics.discardPauseBoundary("partial_candidate", seedBaseline = true)
        }
        if (insertString.isNotEmpty()) {
            isHenkan.set(false)
            henkanPressedWithBunsetsuDetect = false
            withTopRowLearningInput(insertString) {
                processCandidate(
                    candidate = candidate,
                    insertString = insertString,
                    currentInputMode = currentInputMode,
                    position = position,
                    explicitlySelected = true,
                )
            }
            setCursorLeftAfterCommitPair(candidate.string)
        }
        resetFlagsSuggestionClick()
    }

    private fun handleBunsetsuCandidateClick(
        candidate: Candidate,
        position: Int,
        displayedCandidates: List<Candidate>
    ): Boolean {
        val session = bunsetsuConversionSession ?: return false
        if (!isBunsetsuCursorMoveSessionActive()) return false
        val mainView = mainLayoutBinding ?: return false

        val focusedIndex = session.focusedIndex.coerceIn(0, session.segments.lastIndex)
        val targetSegment = session.segments[focusedIndex]
        val selection = displayedIndexToBunsetsuSelection(
            displayedCandidates = displayedCandidates,
            segmentCandidates = targetSegment.candidates,
            displayedIndex = position
        )
        val segmentSelection = when (selection) {

            null -> {
                Timber.d("Bunsetsu candidate click ignored because displayed index is stale: %s", position)
                return true
            }

            is BunsetsuDisplayedSelection.SegmentCandidate -> selection
        }
        if (segmentSelection.candidate != candidate) {
            Timber.d("Bunsetsu candidate click ignored because candidate is stale: %s", position)
            return true
        }

        val segmentIndex = segmentSelection.segmentIndex
        val segmentCandidate = segmentSelection.candidate
        // チップ手数（診断、数字のみ）: 文節セッションの候補タップも数える
        // （setCandidateClick の早期 return で漏れていた経路）。
        Phase1Diagnostics.noteChipEffortPick(
            position,
            isS9 = chipBarState?.let { st ->
                st.aiMarks.any { it.surface == segmentCandidate.string } ||
                    st.aiSuggestions.any { it.surface == segmentCandidate.string }
            } == true,
        )
        val candidateDisplayText = displayTextFromCandidate(segmentCandidate)

        val updatedSegments = session.segments.toMutableList()
        updatedSegments[focusedIndex] = targetSegment.copy(
            displayText = candidateDisplayText,
            selectedIndex = segmentIndex,
            overrideDisplayCandidate = null,
            explicitlySelected = true,
        )
        bunsetsuConversionSession = session.copy(segments = updatedSegments)
        commitBunsetsuConversionUntilFocusedSegment(
            mainView = mainView,
            session = session.copy(segments = updatedSegments)
        )
        return true
    }

    private fun commitBunsetsuConversionUntilFocusedSegment(
        mainView: MainLayoutBinding,
        session: BunsetsuConversionSession
    ): Boolean {
        if (session.segments.isEmpty()) return false

        val focusedIndex = session.focusedIndex.coerceIn(0, session.segments.lastIndex)
        val committedText = session.segments
            .take(focusedIndex + 1)
            .joinToString(separator = "") { it.displayText }
        val remainingSegmentInput = session.segments
            .drop(focusedIndex + 1)
            .joinToString(separator = "") { it.reading }
        val sessionTailText = session.tailText
        val nextInput = if (remainingSegmentInput.isNotEmpty()) {
            remainingSegmentInput
        } else {
            sessionTailText
        }
        val nextTailText = if (remainingSegmentInput.isNotEmpty()) {
            sessionTailText
        } else {
            ""
        }

        recordBunsetsuLearning(
            originalReading = session.rawInput,
            segments = session.segments.take(focusedIndex + 1),
            complete = nextInput.isEmpty(),
        )
        if (nextInput.isEmpty()) {
            var boundaryPos = 0
            Phase1Diagnostics.finishPauseBoundary(
                session.rawInput.length,
                session.segments.mapNotNull { segment ->
                    boundaryPos += segment.reading.length
                    boundaryPos.takeIf { it in 1 until session.rawInput.length }
                }.toSet(),
                route = "bunsetsu_until_focused",
            )
        } else {
            Phase1Diagnostics.discardPauseBoundary("partial_bunsetsu", seedBaseline = true)
        }
        if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }

        if (nextInput.isEmpty()) {
            finalizeBunsetsuReconversion(
                originalReading = session.rawInput,
                committedText = committedText
            )
        } else {
            appendBunsetsuReconversionDraft(
                originalReading = session.rawInput,
                committedText = committedText
            )
            preserveBunsetsuReconversionDraftOnNextProcessInput = true
        }

        beginBatchEdit()
        try {
            setComposingText("", 0)
            finishComposingText()
            if (committedText.isNotEmpty()) {
                commitText(committedText, 1)
            }

            if (nextInput.isNotEmpty()) {
                stringInTail.set(nextTailText)
                val spannableString = SpannableString(nextInput + nextTailText)
                setComposingTextAfterEdit(
                    inputString = nextInput,
                    spannableString = spannableString,
                    backgroundColor = if (customComposingTextPreference == true) {
                        inputCompositionAfterBackgroundColor
                            ?: getColor(com.kazumaproject.core.R.color.blue)
                    } else {
                        getColor(com.kazumaproject.core.R.color.blue)
                    },
                    textColor = if (customComposingTextPreference == true) {
                        inputCompositionTextColor
                    } else {
                        null
                    }
                )
            }
        } finally {
            endBatchEdit()
        }

        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        if (nextInput.isNotEmpty()) retainSuggestionRowsUntilNextResult() else setSuggestionAdaptersOnMain(emptyList())
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        if (false
        ) {
            currentHighlightIndex = RecyclerView.NO_POSITION
        }
        isFirstClickHasStringTail = false
        _inputString.update { nextInput }
        clearBunsetsuConversionSession()

        if (nextInput.isNotEmpty()) {
            scope.launch {
                processInputString(nextInput, mainView)
            }
        } else {
            stringInTail.set("")
        }
        return true
    }


    private fun isEditHistoryEnabled(): Boolean {
        return appPreference.undo_enable_preference == true
    }

    private fun isDeleteHistoryRecordingEnabled(): Boolean {
        return appPreference.undo_enable_preference == true ||
                appPreference.delete_key_down_flick_preference == true
    }

    private fun isDeleteKeyDownFlickUndoEnabled(): Boolean {
        return appPreference.delete_key_down_flick_preference == true
    }

    private fun updateSideKeyPreviousDrawableForHistory() {
        val drawableRes = if (deletedBuffer.hasUndoHistory()) {
            com.kazumaproject.core.R.drawable.baseline_delete_24
        } else {
            com.kazumaproject.core.R.drawable.undo_24px
        }
    }

    private fun refreshEditHistoryUi() {
        updateSideKeyPreviousDrawableForHistory()
        refreshCandidateStripContent()
    }

    private fun shouldShowReconversionButton(): Boolean {
        if (!reconversionEnabledPreference) return false
        if (inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()) return false
        if (isHenkan.get()) return false
        return pendingReconversionEntry != null && pendingReconversionValid
    }

    private fun refreshReconversionUi() {
        val entry = pendingReconversionEntry
        val requestId = reconversionValidationRequestId.incrementAndGet()
        pendingReconversionValid = false
        refreshCandidateStripContent()
        if (!reconversionEnabledPreference ||
            inputString.value.isNotEmpty() ||
            stringInTail.get().isNotEmpty() ||
            isHenkan.get() ||
            entry == null ||
            entry.committedText.isEmpty() ||
            entry.reading.isEmpty()
        ) {
            return
        }

        val inputConnection = currentInputConnection ?: return
        ioScope.launch {
            val valid = editorConnectionReadMutex.withLock {
                withContext(Dispatchers.IO) {
                    val textBeforeCursor = inputConnection
                        .getTextBeforeCursor(entry.committedText.length, 0)
                        ?.toString()
                        .orEmpty()
                    textBeforeCursor.endsWith(entry.committedText)
                }
            }
            withContext(Dispatchers.Main.immediate) {
                if (reconversionValidationRequestId.get() != requestId ||
                    pendingReconversionEntry !== entry ||
                    currentInputConnection !== inputConnection
                ) {
                    return@withContext
                }
                pendingReconversionValid = valid
                refreshCandidateStripContent()
            }
        }
    }

    private fun clearPendingReconversionEntry() {
        pendingReconversionEntry = null
        refreshReconversionUi()
    }

    private fun clearBunsetsuReconversionDraft() {
        bunsetsuReconversionDraft = null
        preserveBunsetsuReconversionDraftOnNextProcessInput = false
    }

    private fun rememberCommittedTextForReconversion(
        reading: String,
        committedText: String
    ) {
        if (reading.isEmpty() || committedText.isEmpty()) return
        val draft = bunsetsuReconversionDraft
        val entry = if (draft != null) {
            ReconversionEntry(
                committedText = draft.committedText + committedText,
                reading = draft.originalReading
            )
        } else {
            ReconversionEntry(
                committedText = committedText,
                reading = reading
            )
        }
        pendingReconversionEntry = entry
        clearBunsetsuReconversionDraft()
        refreshReconversionUi()
        // Hark案D（既定オフ）: 確定した塊を積み、止まったら全文チェックする。
        noteFullTextCommit(entry.reading, entry.committedText)
    }

    private fun appendBunsetsuReconversionDraft(
        originalReading: String,
        committedText: String
    ) {
        if (originalReading.isEmpty() || committedText.isEmpty()) return
        val existing = bunsetsuReconversionDraft
        bunsetsuReconversionDraft = if (existing != null) {
            existing.copy(committedText = existing.committedText + committedText)
        } else {
            BunsetsuReconversionDraft(
                originalReading = originalReading,
                committedText = committedText
            )
        }
        // Hark案D: 文節の部分確定は塊の読みが割れない。追跡を切り、
        // finalize 側で文全体の塊として積み直す。
        if (fullTextCheckEnabled()) fullTextTracker.clear()
    }

    private fun finalizeBunsetsuReconversion(
        originalReading: String,
        committedText: String
    ) {
        if (committedText.isEmpty()) return
        val draft = bunsetsuReconversionDraft
        val entry = if (draft != null) {
            ReconversionEntry(
                committedText = draft.committedText + committedText,
                reading = draft.originalReading
            )
        } else {
            ReconversionEntry(
                committedText = committedText,
                reading = originalReading
            )
        }
        pendingReconversionEntry = entry
        clearBunsetsuReconversionDraft()
        refreshReconversionUi()
        // Hark案D（既定オフ）: 確定した塊を積み、止まったら全文チェックする。
        noteFullTextCommit(entry.reading, entry.committedText)
    }

    private fun restoreReadingToPreEdit(
        reading: String,
        mainView: MainLayoutBinding
    ) {
        if (reading.isEmpty()) return
        resetHistoryInteractionFlags()
        stringInTail.set("")
        _inputString.update { reading }
        val spannable = createSpannableWithTail(reading)
        setComposingTextPreEdit(
            inputString = reading,
            spannableString = spannable,
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.char_in_edit_color)
            } else {
                getColor(com.kazumaproject.core.R.color.char_in_edit_color)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            }
        )
        isRestoringReconversionInput = true
        scope.launch {
            processInputString(reading, mainView)
        }
    }

    private fun performPendingReconversion() {
        val entry = pendingReconversionEntry ?: return
        val mainView = mainLayoutBinding ?: return
        if (!pendingReconversionValid) {
            clearPendingReconversionEntry()
            return
        }

        var restored = false
        suppressedSelectionCleanupCount += 1
        beginBatchEdit()
        try {
            if (!deleteCommittedTextBeforeCursor(entry.committedText)) {
                return
            }
            restoreReadingToPreEdit(entry.reading, mainView)
            restored = true
        } finally {
            endBatchEdit()
        }

        if (restored) {
            clearPendingReconversionEntry()
        }
    }

    /**
     * 削除バッファをまるごとクリアしたいときに呼ぶ
     */
    private fun clearDeletedBuffer() {
        if (!isDeleteHistoryRecordingEnabled()) return
        deletedBuffer.clear()
        activeDeleteHistoryBatch = null
        updateSideKeyPreviousDrawableForHistory()
    }

    private fun clearDeletedBufferWithoutResetLayout() {
        if (!isDeleteHistoryRecordingEnabled()) return
        deletedBuffer.clear()
        activeDeleteHistoryBatch = null
    }

    private fun pushEditHistoryEntry(entry: EditHistoryEntry) {
        if (!isDeleteHistoryRecordingEnabled()) return
        deletedBuffer.push(entry)
        refreshEditHistoryUi()
    }

    private fun captureDeletedTextFromConnection(inputConnection: InputConnection?): String {
        val connection = inputConnection ?: return ""
        if (editorTextSelected && selectedEditorText.isNotEmpty()) {
            return selectedEditorText
        }
        return getLastCharacterAsString(connection)
    }

    private fun removedSuffixFromComposition(beforeInput: String, afterInput: String): String {
        return if (beforeInput.startsWith(afterInput)) {
            beforeInput.substring(afterInput.length)
        } else {
            beforeInput
        }
    }

    private fun createCompositionHistoryEntry(
        beforeInput: String,
        beforeTail: String,
        afterInput: String,
        afterTail: String,
        previewText: String = removedSuffixFromComposition(beforeInput, afterInput)
    ): EditHistoryEntry.CompositionChange? {
        if (beforeInput == afterInput && beforeTail == afterTail) return null
        val normalizedPreview = previewText.ifEmpty {
            (beforeInput + beforeTail).ifEmpty { afterInput + afterTail }
        }
        return EditHistoryEntry.CompositionChange(
            beforeInput = beforeInput,
            beforeTail = beforeTail,
            afterInput = afterInput,
            afterTail = afterTail,
            previewText = normalizedPreview
        )
    }

    private fun resetHistoryInteractionFlags() {
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        isFirstClickHasStringTail = false
        clearBunsetsuConversionSession()
        conversionLearningSession.cancel()
    }

    private fun restoreCompositionState(input: String, tail: String) {
        beginBatchEdit()
        try {
            _inputString.update { input }
            stringInTail.set(tail)
            resetHistoryInteractionFlags()
            if (input.isEmpty() && tail.isEmpty()) {
                setComposingText("", 0)
                finishComposingText()
            } else {
                val spannableString = SpannableString(input + tail)
                setComposingTextAfterEdit(
                    inputString = input,
                    spannableString = spannableString,
                    backgroundColor = if (customComposingTextPreference == true) {
                        inputCompositionAfterBackgroundColor
                            ?: getColor(com.kazumaproject.core.R.color.blue)
                    } else {
                        getColor(com.kazumaproject.core.R.color.blue)
                    },
                    textColor = if (customComposingTextPreference == true) {
                        inputCompositionTextColor
                    } else {
                        null
                    }
                )
            }
        } finally {
            endBatchEdit()
        }
    }

    private fun deleteCommittedTextBeforeCursor(text: String): Boolean {
        val inputConnection = currentInputConnection ?: return false
        if (text.isEmpty()) return false
        val textBeforeCursor = inputConnection.getTextBeforeCursor(text.length, 0)?.toString() ?: ""
        if (!textBeforeCursor.endsWith(text)) return false
        return deleteSurroundingText(text.length, 0)
    }

    private fun deleteCommittedTextAfterCursor(text: String): Boolean {
        val inputConnection = currentInputConnection ?: return false
        if (text.isEmpty()) return false
        val textAfterCursor = inputConnection.getTextAfterCursor(text.length, 0)?.toString() ?: ""
        if (!textAfterCursor.startsWith(text)) return false
        return deleteSurroundingText(0, text.length)
    }

    private fun performUndo(entry: EditHistoryEntry): Boolean {
        // History edits must invalidate pending reads even when the caret stays unchanged.
        forwardDeleteCoordinator.cancel()
        return when (entry) {
            is EditHistoryEntry.DeleteCommittedText -> {
                when (entry.direction) {
                    DeleteDirection.BeforeCursor -> {
                        commitText(entry.deletedText, 1)
                    }

                    DeleteDirection.AfterCursor -> {
                        commitText(entry.deletedText, 0)
                    }
                }
            }

            is EditHistoryEntry.ReplaceCommittedText -> {
                if (!deleteCommittedTextBeforeCursor(entry.afterText)) {
                    false
                } else {
                    commitText(entry.beforeText, 1)
                }
            }

            is EditHistoryEntry.CompositionChange -> {
                restoreCompositionState(entry.beforeInput, entry.beforeTail)
                true
            }

        }
    }

    private fun performRedo(entry: EditHistoryEntry): Boolean {
        // History edits must invalidate pending reads even when the caret stays unchanged.
        forwardDeleteCoordinator.cancel()
        return when (entry) {
            is EditHistoryEntry.DeleteCommittedText -> {
                when (entry.direction) {
                    DeleteDirection.BeforeCursor -> {
                        deleteCommittedTextBeforeCursor(entry.deletedText)
                    }

                    DeleteDirection.AfterCursor -> {
                        deleteCommittedTextAfterCursor(entry.deletedText)
                    }
                }
            }

            is EditHistoryEntry.ReplaceCommittedText -> {
                if (!deleteCommittedTextBeforeCursor(entry.beforeText)) {
                    false
                } else {
                    commitText(entry.afterText, 1)
                }
            }

            is EditHistoryEntry.CompositionChange -> {
                restoreCompositionState(entry.afterInput, entry.afterTail)
                true
            }

        }
    }

    private fun undoLastHistoryEntry() {
        val entry = deletedBuffer.popUndo() ?: return
        if (performUndo(entry)) {
            deletedBuffer.pushRedo(entry)
        } else {
            deletedBuffer.pushUndoFromRedo(entry)
        }
        refreshEditHistoryUi()
    }

    private fun redoLastHistoryEntry() {
        val entry = deletedBuffer.popRedo() ?: return
        if (performRedo(entry)) {
            deletedBuffer.pushUndoFromRedo(entry)
        } else {
            deletedBuffer.pushRedo(entry)
        }
        refreshEditHistoryUi()
    }

    private fun undoAllHistoryEntries() {
        while (deletedBuffer.hasUndoHistory()) {
            val entry = deletedBuffer.popUndo() ?: break
            if (performUndo(entry)) {
                deletedBuffer.pushRedo(entry)
            } else {
                deletedBuffer.pushUndoFromRedo(entry)
                break
            }
        }
        refreshEditHistoryUi()
    }

    private fun redoAllHistoryEntries() {
        while (deletedBuffer.hasRedoHistory()) {
            val entry = deletedBuffer.popRedo() ?: break
            if (performRedo(entry)) {
                deletedBuffer.pushUndoFromRedo(entry)
            } else {
                deletedBuffer.pushRedo(entry)
                break
            }
        }
        refreshEditHistoryUi()
    }

    private fun handleExactLengthMatch(
        insertString: String,
        candidateString: String,
        candidate: Candidate,
        currentInputMode: InputMode,
        position: Int,
        explicitlySelected: Boolean,
    ) {
        recordCandidateLearning(
            currentInputMode = currentInputMode,
            typedOriginalReading = insertString + stringInTail.get(),
            typedSegmentReading = insertString,
            output = candidateString,
            candidate = candidate,
            candidateIndex = position,
            complete = stringInTail.get().isEmpty(),
            explicitlySelected = explicitlySelected,
        )
        commitLearnedCandidate(insertString, candidateString)
    }

    private fun commitAndClearInput(candidateString: String) {
        val reading = inputString.value
        if (reading.isNotEmpty() && stringInTail.get().isEmpty()) {
            rememberCommittedTextForReconversion(
                reading = reading,
                committedText = candidateString
            )
        }
        _inputString.update { "" }
        commitText(candidateString, 1)
    }

    private fun resolveCurrentHenkanCommitText(): String {
        bunsetsuConversionSession?.let { session ->
            val convertedText = session.segments.joinToString(separator = "") { it.displayText }
            return convertedText + session.tailText
        }

        val suggestions = suggestionAdapter?.suggestions.orEmpty()
        if (suggestions.isNotEmpty()) {
            val requestedIndex = if (suggestionClickNum <= 0) {
                0
            } else {
                (suggestionClickNum - 1).coerceAtMost(suggestions.lastIndex)
            }
            val selectedIndex = resolveNonLoadingCandidateIndex(
                suggestions = suggestions,
                insertString = inputString.value,
                requestedIndex = requestedIndex
            ) ?: return inputString.value + stringInTail.get()
            return getCandidateCommitString(suggestions[selectedIndex]) + stringInTail.get()
        }

        return inputString.value + stringInTail.get()
    }

    private fun commitCurrentHenkanForNewInput(currentInputMode: InputMode) {
        if (!isHenkan.get()) return
        // 次の打鍵で変換中を確定して次文へ進む経路でも教師を確定する。
        val henkanInput = inputString.value
        val henkanCandidate = suggestionAdapter?.suggestions?.getOrNull(
            (suggestionClickNum - 1).coerceAtLeast(0)
        )
        if (henkanInput.isNotEmpty() && henkanCandidate != null &&
            henkanCandidate.length.toInt() == henkanInput.length && stringInTail.get().isEmpty()
        ) {
            Phase1Diagnostics.resolveTeacherOnCommit(
                teacherSegmentsOf(henkanCandidate, henkanInput), reading = henkanInput,
            )
            Phase1Diagnostics.finishPauseBoundary(
                henkanInput.length,
                pauseBoundaryBoundariesOf(henkanCandidate, henkanInput.length),
                route = "henkan_new_input",
            )
            if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
            clearChipBarState()
        } else if (henkanInput.isNotEmpty()) {
            Phase1Diagnostics.discardPauseBoundary("partial_henkan", seedBaseline = true)
        }
        withTopRowLearningInput(inputString.value) {
            recordCurrentHenkanCandidateLearning(currentInputMode)
        }
        val currentHenkanText = resolveCurrentHenkanCommitText()
        suppressedSelectionCleanupCount += 1

        beginBatchEdit()
        try {
            setComposingText("", 0)
            finishComposingText()
            if (currentHenkanText.isNotEmpty()) {
                commitText(currentHenkanText, 1)
            }
        } finally {
            endBatchEdit()
        }

        resetFlagsEnterKeyNotHenkan()
    }

    private fun recordCurrentHenkanCandidateLearning(currentInputMode: InputMode) {
        val input = inputString.value
        if (input.isEmpty()) return
        val suggestions = suggestionAdapter?.suggestions.orEmpty()
        if (suggestions.isEmpty()) return
        val requestedIndex = if (suggestionClickNum <= 0) 0 else suggestionClickNum - 1
        val selectedIndex = resolveNonLoadingCandidateIndex(
            suggestions = suggestions,
            insertString = input,
            requestedIndex = requestedIndex,
        ) ?: return
        val candidate = suggestions[selectedIndex]
        val candidateLength = candidate.length.toInt()
        if (
            candidate.commitText.isBlank() ||
            candidateLength <= 0
        ) return
        val excludedType = when (candidate.type.toInt()) {
            9, 11, 12, 13, 14, 15, 28, 30,
            CANDIDATE_TYPE_TIME.toInt() -> true
            else -> false
        }
        if (excludedType) return
        val reading = candidate.yomi?.takeIf { it.length == candidateLength }
            ?: input.takeIf { it.length == candidateLength }
            ?: return
        val tail = stringInTail.get()
        recordCandidateLearning(
            currentInputMode = currentInputMode,
            typedOriginalReading = reading + tail,
            typedSegmentReading = reading,
            output = getCandidateCommitString(candidate),
            candidate = candidate,
            candidateIndex = selectedIndex,
            complete = tail.isEmpty(),
            explicitlySelected = selectedIndex != 0,
        )
    }

    private fun handlePartialOrExcessLength(
        insertString: String,
        candidate: Candidate,
        currentInputMode: InputMode,
        position: Int,
        explicitlySelected: Boolean,
    ) {
        val candidateLength = candidate.length.toInt()
        val candidateString = candidate.commitText
        if (insertString.length < candidateLength) {
            val fullReading = candidate.yomi?.takeIf { it.length == candidateLength }
            if (fullReading != null) {
                val tail = stringInTail.get()
                recordCandidateLearning(
                    currentInputMode = currentInputMode,
                    typedOriginalReading = fullReading + tail,
                    typedSegmentReading = fullReading,
                    output = candidateString,
                    candidate = candidate,
                    candidateIndex = position,
                    complete = tail.isEmpty(),
                    explicitlySelected = explicitlySelected,
                )
            }
        } else if (insertString.length > candidateLength) {
            recordCandidateLearning(
                currentInputMode = currentInputMode,
                typedOriginalReading = insertString,
                typedSegmentReading = insertString.substring(0, candidateLength),
                output = candidateString,
                candidate = candidate,
                candidateIndex = position,
                complete = false,
                explicitlySelected = explicitlySelected,
            )
            stringInTail.set(insertString.substring(candidateLength))
        }
        commitAndClearInput(candidateString)
    }

    private fun processCandidate(
        candidate: Candidate,
        insertString: String,
        currentInputMode: InputMode,
        position: Int,
        explicitlySelected: Boolean,
    ) {
        Timber.d("processCandidate ${candidate.type.toInt()} ${insertString.length == candidate.length.toInt()}")
        when (candidate.type.toInt()) {


            15 -> {
                val readingCorrection = candidate.string.correctReading()
                commitAndClearInput(readingCorrection.first)
            }

            9,
            11,
            12,
            13,
            14,
            28,
            30,
            CANDIDATE_TYPE_TIME.toInt() -> {
                commitAndClearInput(candidate.string)
            }

            else -> {
                if (insertString.length == candidate.length.toInt()) {
                    handleExactLengthMatch(
                        insertString = insertString,
                        candidateString = candidate.string,
                        candidate = candidate,
                        currentInputMode = currentInputMode,
                        position = position,
                        explicitlySelected = explicitlySelected,
                    )
                } else {
                    handlePartialOrExcessLength(
                        insertString = insertString,
                        candidate = candidate,
                        currentInputMode = currentInputMode,
                        position = position,
                        explicitlySelected = explicitlySelected,
                    )
                }
            }
        }
    }

    private fun commitLearnedCandidate(insertString: String, candidateString: String) {
        if (insertString.isNotEmpty() && stringInTail.get().isEmpty()) {
            rememberCommittedTextForReconversion(
                reading = insertString,
                committedText = candidateString
            )
        }
        _inputString.update { "" }
        commitText(candidateString, 1)
    }

    /**
     * Runs a commit of a candidate taken from the main candidate strip. With the two-row bar the
     * strip keeps showing the previous reading's candidates until the new result is published, so
     * the reading the list was built for is handed to the learning guard.
     */
    private inline fun withTopRowLearningInput(insertString: String, block: () -> Unit) {
        learningCandidateListInput = if (shouldUseNecookeyTwoRowBar() && insertString.isNotEmpty()) {
            necookeyTopRowInput
        } else {
            null
        }
        try {
            block()
        } finally {
            learningCandidateListInput = null
        }
    }

    private fun isLearningWriteEnabled(): Boolean =
        isLearnDictionaryMode == true && !isPrivateMode && !learningPausedForSession && dictionaryInputConnection == null

    private fun recordCandidateLearning(
        currentInputMode: InputMode,
        typedOriginalReading: String,
        typedSegmentReading: String,
        output: String,
        candidate: Candidate,
        candidateIndex: Int,
        complete: Boolean,
        explicitlySelected: Boolean,
    ) {
        if (currentInputMode != InputMode.ModeJapanese || !isLearningWriteEnabled()) {
            conversionLearningSession.cancel()
            return
        }
        if (!LearningReadingGuard.candidateMatchesReading(
                candidate = candidate,
                reading = typedSegmentReading,
                candidateInput = learningCandidateListInput,
            )
        ) {
            // The candidate was built for another reading (stale list after a same-length edit
            // such as a dakuten toggle). Learning it would pair this reading with that output.
            Timber.d("learning skipped: candidate %s does not belong to %s", candidate.string, typedSegmentReading)
            conversionLearningSession.cancel()
            return
        }
        // 本家 #1673: 末尾予測（補完）を選んだら、打った読みではなく補完後の読みに結んで覚える。
        val completion = LearningFragment.completionReading(
            reading = typedSegmentReading,
            candidateLength = candidate.length.toInt(),
            yomi = candidate.yomi,
        )
        val segmentReading = completion ?: typedSegmentReading
        val originalReading = if (completion != null) {
            completion + typedOriginalReading.removePrefix(typedSegmentReading)
        } else {
            typedOriginalReading
        }
        captureLearningSessionLeftContext(originalReading)
        conversionLearningSession.beginIfNeeded(originalReading)
        val bunsetsu = learningBunsetsuFor(segmentReading, output, candidate)
        if (bunsetsu != null && bunsetsu.size > 1) {
            bunsetsu.forEachIndexed { index, part ->
                conversionLearningSession.record(
                    LearningFragment(
                        reading = part.reading,
                        output = part.output,
                        candidateScore = candidate.score,
                        candidateIndex = candidateIndex,
                        leftId = if (index == 0) candidate.leftId else null,
                        rightId = if (index == bunsetsu.lastIndex) candidate.rightId else null,
                        explicitlySelected = explicitlySelected,
                    )
                )
            }
        } else {
            conversionLearningSession.record(
                LearningFragment(
                    reading = segmentReading,
                    output = output,
                    candidateScore = candidate.score,
                    candidateIndex = candidateIndex,
                    leftId = candidate.leftId,
                    rightId = candidate.rightId,
                    explicitlySelected = explicitlySelected,
                    // Proven single bunsetsu only when the analysis of this reading says so.
                    unsplitWhole = bunsetsu == null,
                )
            )
        }
        if (complete) persistCompletedLearningSession()
    }

    /**
     * Bunsetsu of a committed candidate, from its own conversion path and the bunsetsu
     * boundaries of the analysis made for the same reading. Null when either is unavailable.
     */
    private fun learningBunsetsuFor(
        reading: String,
        output: String,
        candidate: Candidate,
    ): List<LearnedBunsetsu>? {
        val analysis = necookeyLearningAnalysis?.takeIf { it.input.startsWith(reading) }
            ?: return null
        val segments = candidate.conversionSegments.takeIf { it.isNotEmpty() }
            ?: necookeyLearningSegmentsByString[candidate.string]
                ?.takeIf { analysis.input.length == reading.length }
            ?: return null
        return BunsetsuLearningSplitter.split(
            reading = reading,
            output = output,
            segments = segments,
            bunsetsuBoundaries = analysis.slots.map { it.span.end },
        )
    }

    private fun recordBunsetsuLearning(
        originalReading: String,
        segments: List<BunsetsuSegmentState>,
        complete: Boolean,
        explicitlySelected: Boolean = false,
    ) {
        if (!isLearningWriteEnabled()) {
            conversionLearningSession.cancel()
            return
        }
        captureLearningSessionLeftContext(originalReading)
        conversionLearningSession.beginIfNeeded(originalReading)
        segments.forEach { segment ->
            val candidate = segment.overrideDisplayCandidate
                ?: segment.candidates.getOrNull(segment.selectedIndex)
            conversionLearningSession.record(
                LearningFragment(
                    reading = segment.reading,
                    output = segment.displayText,
                    candidateScore = candidate?.score ?: 3000,
                    candidateIndex = segment.selectedIndex,
                    leftId = candidate?.leftId,
                    rightId = candidate?.rightId,
                    explicitlySelected = explicitlySelected || segment.explicitlySelected ||
                        segment.overrideDisplayCandidate != null,
                )
            )
        }
        if (complete) persistCompletedLearningSession()
    }

    private fun captureLearningSessionLeftContext(originalReading: String) {
        if (conversionLearningSession.isActive) return
        learningSessionLeftContext = necookeyLeftContext.takeIf {
            necookeyLeftContextInput.isNotEmpty() && originalReading.startsWith(necookeyLeftContextInput)
        }
        learningSessionShown = necookeyShownForFeedback?.takeIf { it.input == originalReading }
    }

    private fun persistCompletedLearningSession() {
        val fragments = conversionLearningSession.recordedFragments()
        val sessionLeftContext = learningSessionLeftContext
        learningSessionLeftContext = null
        val shown = learningSessionShown
        learningSessionShown = null
        val entries = conversionLearningSession.finish(
            learnFirstCandidate = learnFirstCandidateDictionaryPreference == true,
        )
        val committedText = fragments.joinToString(separator = "") { it.output }
        val committedReading = fragments.joinToString(separator = "") { it.reading }
        // 画面文脈の層 2: 最近確定した表記（アプリごと 30 分、メモリだけ）。
        if (screenContextAllowed()) {
            ScreenContextStore.recordCommit(screenContextPackage(), committedText, System.currentTimeMillis())
        }
        val committedSegments = fragments.map { it.reading to it.output }
        if (!historyLearnedByChips && isLearningWriteEnabled()) recordUserHistoryForFragments(committedReading, committedSegments)
        val revert = if (committedText.isNotEmpty() && isLearningWriteEnabled()) {
            LearningRevert(committedText, lastLearnedBunsetsuOutput, committedReading, committedSegments)
        } else {
            null
        }
        // 確定直後に消して同じ読みを別の表記で打ち直した → 元の表記を弱め、新しい表記を書く（IDEAS_NEXT_ACCURACY 4）。
        val retype = RetypeCorrection.plan(
            memory = retypeMemory,
            committedReading = committedReading,
            committedText = committedText,
            committedSegments = committedSegments,
            now = System.currentTimeMillis(),
            maxWholeReading = ConversionLearningSession.MAX_PHRASE_READING_LENGTH,
        )
        retypeMemory = null
        val retypeAfter = retypeRevertJob
        retypeRevertJob = null
        setPendingLearningRevert(revert)
        val feedback = shown?.takeIf { it.input == committedReading && committedText.isNotEmpty() }
            ?.let { LearningFeedbackPlan.of(it.primary, it.topPredictions, it.nextWords, committedText) }
        persistNextWords(sessionLeftContext, fragments, revert, feedback?.ignoredNextWords.orEmpty())
        if (revert == null || fragments.isEmpty()) return
        // 先頭候補の確定は学習対象にならないこともあるので、既に学習済みの語は「使った」ことにして忘れないようにする。
        val used = (fragments.map { it.reading to it.output } + (committedReading to committedText))
            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }
            .distinct()
        val ignoredPrimary = feedback?.ignoredPrimary?.let { committedReading to it }
        val ignoredLearnedPredictions = feedback?.ignoredLearnedPredictions.orEmpty()
        val allowMixedSymbolsAndNumbers = learnDictionaryAllowMixedSymbolsNumbersPreference
        val job = ioScope.launch {
            try {
                // 打ち直しの元になった取り消しが書き終わってから書く（順番が入れ替わると取り消しが新しい学習を消す）。
                retypeAfter?.join()
                val now = System.currentTimeMillis()
                val learned = if (entries.isEmpty()) emptyList() else {
                    learnRepository.upsertLearnedDataBatchReturningPrevious(
                        learnDataList = entries,
                        allowJapaneseWithSymbolsAndNumbers = allowMixedSymbolsAndNumbers,
                    )
                }
                val written = entries.mapTo(HashSet()) { it.input to it.out }
                val touched = learnRepository.touchExistingReturningPrevious(
                    keys = used.filterNot { it in written },
                    timestamp = now,
                )
                val weakenedPrimary = learnRepository.applyIgnoredReturningPrevious(
                    keys = listOfNotNull(ignoredPrimary),
                    factor = LearningScorePolicy.IGNORED_FACTOR_CONVERSION,
                    now = now,
                )
                val weakenedPredictions = learnRepository.applyIgnoredReturningPrevious(
                    keys = ignoredLearnedPredictions,
                    factor = LearningScorePolicy.IGNORED_FACTOR_PREDICTION,
                    now = now,
                )
                val writtenKeys = written
                val retypeWeakened = if (retype == null) emptyList() else {
                    learnRepository.applyIgnoredReturningPrevious(
                        keys = retype.weaken,
                        factor = RetypeCorrection.WEAKEN_FACTOR,
                        now = now,
                    )
                }
                val retypeLearned = retype?.reinforce
                    ?.filterNot { it in writtenKeys }
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { keys ->
                        learnRepository.upsertLearnedDataBatchReturningPrevious(
                            learnDataList = keys.map { (input, output) ->
                                LearnEntity(
                                    input = input,
                                    out = output,
                                    score = LearningScorePolicy.initial(RETYPE_LEARNING_CANDIDATE_SCORE, 1),
                                    usageCount = 1,
                                    lastUsedAt = now,
                                    isPhrase = input == committedReading && committedSegments.size > 1,
                                )
                            },
                            allowJapaneseWithSymbolsAndNumbers = allowMixedSymbolsAndNumbers,
                        )
                    }.orEmpty()
                if (retype != null) Timber.d("learning retype correction: %s", retype)
                // 取り消しは書いた順の逆に戻す。
                revert.learned = retypeLearned + retypeWeakened +
                    weakenedPredictions + weakenedPrimary + touched + learned
                learnRepository.pruneExpiredOccasionally(now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Saving conversion learning session failed")
            }
        }
        revert.jobs.add(job)
    }

    private fun setPendingLearningRevert(revert: LearningRevert?) {
        pendingLearningRevert = revert
        learningRevertAnchor = -1
    }

    /** 確定後にカーソルが動いた・入力が始まった・範囲選択になったら、学習の取り消し対象から外す。 */
    private fun observeSelectionForLearningRevert(newSelStart: Int, newSelEnd: Int) {
        if (pendingLearningRevert == null) return
        if (inputString.value.isNotEmpty() || newSelStart != newSelEnd) {
            setPendingLearningRevert(null)
        } else if (learningRevertAnchor < 0) {
            learningRevertAnchor = newSelStart
        } else if (newSelStart != learningRevertAnchor) {
            setPendingLearningRevert(null)
        }
    }

    /**
     * 確定直後（ほかの入力・カーソル移動なし）の後退: その確定で増やした学習（学習辞書・後続語）を書く前に戻す。
     * カーソルの直前が確定した文字列そのものでなければ何もしない。後退そのもの（1 文字削除）は呼び出し側が続けて行う。
     */
    private fun revertLearningOnImmediateBackspace() {
        val revert = pendingLearningRevert ?: return
        setPendingLearningRevert(null)
        if (editorTextSelected || inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()) return
        val before = currentInputConnection
            ?.getTextBeforeCursor(revert.committedText.length, 0)
            ?.toString()
        if (before != revert.committedText) return
        lastLearnedBunsetsuOutput = revert.previousBunsetsuOutput
        Timber.d("learning reverted by immediate backspace: %s", revert.committedText)
        UserHistoryStage.revertLast()
        saveUserHistory()
        retypeMemory = revert.committedReading.takeIf { it.isNotEmpty() }?.let {
            RetypeCorrection.Memory(
                reading = it,
                surface = revert.committedText,
                segments = revert.segments,
                revertedAt = System.currentTimeMillis(),
            )
        }
        retypeRevertJob = ioScope.launch {
            try {
                revert.jobs.toList().forEach { it.join() }
                learnRepository.revertLearnedData(revert.learned)
                nextWordRepository.revert(revert.nextWords)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Reverting learning failed")
            }
        }
    }

    /** Learns (preceding bunsetsu -> next bunsetsu) pairs; never runs in private mode. */
    private fun persistNextWords(
        leftContext: String?,
        fragments: List<LearningFragment>,
        revert: LearningRevert? = null,
        ignored: List<NextWordEntity> = emptyList(),
    ) {
        val previous = lastLearnedBunsetsuOutput
        lastLearnedBunsetsuOutput = fragments.lastOrNull()?.output
        if (fragments.isEmpty() || !isLearningWriteEnabled()) return
        val preceding = previous?.takeIf { leftContext != null && leftContext.endsWith(it) }
        val pairs = NextWordPolicy.pairs(
            precedingBunsetsu = preceding,
            bunsetsu = fragments.map { it.reading to it.output },
            timestamp = System.currentTimeMillis(),
        )
        if (pairs.isEmpty() && ignored.isEmpty()) return
        val job = ioScope.launch {
            try {
                val recorded = nextWordRepository.record(pairs)
                val weakened = nextWordRepository.applyIgnored(ignored, System.currentTimeMillis())
                revert?.nextWords = weakened + recorded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Saving next words failed")
            }
        }
        revert?.jobs?.add(job)
    }

    private fun resetAllFlags() {
        Timber.d("onUpdate resetAllFlags called")
        customKeyboardRenderJob?.cancel()
        customKeyboardRenderJob = null
        _inputString.update { "" }
        _tenKeyQWERTYMode.update { TenKeyQWERTYMode.Custom }
        setSuggestionAdapterSuggestionsOnMain(emptyList())
        isPrivateMode = false
        candidateStripIncognitoVisible = false
        candidateStripIncognitoIconDrawable = null
        integratedShortcutEntryExpanded = false
        suggestionAdapter?.setIncognitoIcon(null)
        suggestionAdapterFull?.setIncognitoIcon(null)
        stringInTail.set("")
        suggestionClickNum = 0
        currentCustomKeyboardPosition = 0
        currentCustomKeyboardStableId = null
        filteredCandidateList = emptyList()
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        isContinuousTapInputEnabled.set(false)
        leftCursorKeyLongKeyPressed.set(false)
        rightCursorKeyLongKeyPressed.set(false)
        _dakutenPressed.value = false
        englishSpaceKeyPressed.set(false)
        lastFlickConvertedNextHiragana.set(false)
        onDeleteLongPressUp.set(false)
        isSpaceKeyLongPressed = false
        onKeyboardSwitchLongPressUp = false
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        isFirstClickHasStringTail = false
        lastCandidate = ""
        _keyboardSymbolViewState.update { SymbolKeyboardState() }
        conversionLearningSession.cancel()
        stopDeleteLongPress()
        clearDeletedBuffer()
        refreshEditHistoryUi()
        _selectMode.update { false }
        hasConvertedKatakana = false
        romajiConverter?.clear()
        hardKeyboardShiftPressd = false
        softwareQwertyShiftPressed = false
        resetSumireKeyboardDakutenMode()
        countToggleKatakana = 0
        currentEnterKeyIndex = 0
        currentSpaceKeyIndex = 0
        currentKatakanaKeyIndex = 0
        currentDakutenKeyIndex = 0
        clearPendingReconversionEntry()
        clearBunsetsuReconversionDraft()
        bunsetsuPositionList = emptyList()
        bunsetsuSplitPatterns = emptyList()
        clearBunsetsuConversionSession()
        henkanPressedWithBunsetsuDetect = false
        bunsetusMultipleDetect = false
    }

    private fun clearDirectCommitCompositionState(reason: String) {
        _inputString.update { "" }
        stringInTail.set("")
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        bunsetusMultipleDetect = false
        suggestionClickNum = 0
        filteredCandidateList = emptyList()
        lastCandidate = ""
        hasConvertedKatakana = false
        bunsetsuPositionList = emptyList()
        bunsetsuSplitPatterns = emptyList()
        currentHighlightIndex = RecyclerView.NO_POSITION
        clearBunsetsuConversionSession()
        clearPendingReconversionEntry()
        clearBunsetsuReconversionDraft()
        setSuggestionAdaptersOnMain(emptyList())
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        suggestionAdapterFull?.updateHighlightPosition(RecyclerView.NO_POSITION)
        requestCandidateRefresh(CandidateShowFlag.Idle)
        refreshReconversionUi()
    }

    private fun dispatchDirectTextIfNeeded(text: String): Boolean {
        val handled = keyInputBehaviorDispatcher.dispatchText(
            behavior = currentInputBehavior,
            inputConnection = currentInputConnection,
            text = text,
            composingPipeline = {}
        )
        if (handled) {
            clearDirectCommitCompositionState("direct commit text")
        }
        return handled
    }

    private fun dispatchDirectSpaceIfNeeded(): Boolean {
        return dispatchDirectTextIfNeeded(" ")
    }

    private fun dispatchDirectEnterIfNeeded(editorFacing: Boolean = false): Boolean {
        // TYPE_NULL defaults to direct *text* input. Its default Enter still honors
        // EditorInfo; explicitly selected direct modes keep their raw Enter behavior.
        if (editorFacing && usesEditorEnterPresentation() &&
            currentInputBehavior == ResolvedInputBehavior.DIRECT_COMMIT && defaultTypeNullUsesEditorEnter()
        ) {
            setEnterKeyPress()
            clearDirectCommitCompositionState("default TYPE_NULL editor enter")
            return true
        }
        val handled = keyInputBehaviorDispatcher.dispatchEnter(
            behavior = currentInputBehavior,
            inputConnection = currentInputConnection,
            composingPipeline = {}
        )
        if (handled) {
            clearDirectCommitCompositionState("direct commit enter")
        }
        return handled
    }

    private fun dispatchDirectBackspaceIfNeeded(): Boolean {
        val handled = keyInputBehaviorDispatcher.dispatchBackspace(
            behavior = currentInputBehavior,
            inputConnection = currentInputConnection,
            composingPipeline = {}
        )
        if (handled) {
            editorMutationRevision.advance()
            clearDirectCommitCompositionState("direct commit backspace")
        }
        return handled
    }

    private fun actionInDestroy() {
        mainLayoutBinding?.suggestionRecyclerView?.apply {
            layoutManager = null
            adapter = null
        }
        lastSuggestionLayoutKey = null
        mainSuggestionGridSpacingDecoration = null
        mainLayoutBinding = null
        closeConnection()
        scope.cancel()
        ioScope.cancel()
        kanaKanjiConversionDispatcher.close()
    }

    private fun resetFlagsSuggestionClick() {
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        restoreKeyboardFromFullSuggestionViewIfNeeded()
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        suggestionAdapterFull?.updateHighlightPosition(RecyclerView.NO_POSITION)
        isFirstClickHasStringTail = false
        clearBunsetsuConversionSession()
        if (stringInTail.get().isEmpty()) {
            clearSuggestionStateAfterCommit()
        }
        _inputString.update { "" }
        refreshReconversionUi()
    }

    private fun restoreKeyboardFromFullSuggestionViewIfNeeded() {
        _suggestionViewStatus.update { true }
        mainLayoutBinding?.let { mainView ->
            mainView.root.post {
                updateSuggestionViewVisibility(mainView, true)
            }
        }
    }

    private fun resetFlagsEnterKey() {
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        isFirstClickHasStringTail = false
        clearBunsetsuConversionSession()
        _inputString.update { "" }
        refreshReconversionUi()
    }

    private fun resetFlagsEnterKeyNotHenkan() {
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        suggestionClickNum = 0
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        _inputString.update { "" }
        stringInTail.set("")
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        isFirstClickHasStringTail = false
        clearBunsetsuConversionSession()
        conversionLearningSession.cancel()
        refreshReconversionUi()
    }

    private fun resetFlagsKeySpace() {
        onDeleteLongPressUp.set(false)
        _dakutenPressed.value = false
        isContinuousTapInputEnabled.set(false)
        lastFlickConvertedNextHiragana.set(false)
        englishSpaceKeyPressed.set(false)
    }

    private fun resetFlagsDeleteKey() {
        conversionLearningSession.cancel()
        suggestionClickNum = 0
        _dakutenPressed.value = false
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        isHenkan.set(false)
        henkanPressedWithBunsetsuDetect = false
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
        isFirstClickHasStringTail = false
        clearBunsetsuConversionSession()
    }

    /** Down/Moveプレビューにも通常入力と同じPreEdit装飾を適用する。 */
    private fun createFlickPreviewComposingText(
        text: String,
        composingTail: String,
    ): CharSequence {
        return applyPreEditComposingSpans(
            spannableString = SpannableString(text + composingTail),
            inputLength = text.length,
            underlineEnd = text.length + composingTail.length,
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.char_in_edit_color)
            } else {
                getColor(com.kazumaproject.core.R.color.char_in_edit_color)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            },
        )
    }

    /**
     * 編集前（PreEdit）のテキスト装飾を設定する
     * * @param backgroundColor 背景色 (Color Int)
     * @param textColor テキスト色 (Color Int, nullの場合は適用しない)
     */
    private fun setComposingTextPreEdit(
        inputString: String,
        spannableString: SpannableString,
        @ColorInt backgroundColor: Int,
        @ColorInt textColor: Int? = null
    ) {
        lastComposingWriteUptime = SystemClock.uptimeMillis()
        val inputLength = inputString.length
        val tailLength = stringInTail.get().length
        applyPreEditComposingSpans(
            spannableString = spannableString,
            inputLength = inputLength,
            underlineEnd = inputLength + tailLength,
            backgroundColor = backgroundColor,
            textColor = textColor,
        )

        Timber.d("launchInputString: setComposingTextPreEdit $spannableString")
        setComposingText(spannableString, 1)
    }

    private fun applyPreEditComposingSpans(
        spannableString: SpannableString,
        inputLength: Int,
        underlineEnd: Int,
        @ColorInt backgroundColor: Int,
        @ColorInt textColor: Int? = null,
    ): SpannableString {
        val spanFlag = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING
        // フリック専用入力にはトグル待機がないため、最初から編集後の背景を使う。
        val useAfterEditColor = if (qwertyMode.value == TenKeyQWERTYMode.Custom) {
            true
        } else {
            isFlickOnlyMode == true
        }
        val resolvedBackgroundColor = if (useAfterEditColor) {
            if (customComposingTextPreference == true) {
                inputCompositionAfterBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.blue)
            } else {
                getColor(com.kazumaproject.core.R.color.blue)
            }
        } else {
            backgroundColor
        }
        return spannableString.apply {
            setSpan(
                BackgroundColorSpan(resolvedBackgroundColor),
                0,
                inputLength,
                spanFlag,
            )
            textColor?.let { color ->
                setSpan(
                    ForegroundColorSpan(color),
                    0,
                    inputLength,
                    spanFlag,
                )
            }
            setSpan(
                UnderlineSpan(),
                0,
                underlineEnd,
                spanFlag,
            )
        }
    }

    /**
     * 編集後（AfterEdit）のテキスト装飾を設定する
     */
    private fun setComposingTextAfterEdit(
        inputString: String,
        spannableString: SpannableString,
        @ColorInt backgroundColor: Int,
        @ColorInt textColor: Int? = null
    ) {
        lastComposingWriteUptime = SystemClock.uptimeMillis()
        // stringInTail が空でなければ、下線の終了位置を延長する
        val underlineEnd = if (stringInTail.get().isNotEmpty()) {
            inputString.length + stringInTail.get().length
        } else {
            inputString.length
        }

        spannableString.apply {
            // 背景色は inputString の部分だけ
            setSpan(
                BackgroundColorSpan(backgroundColor),
                0,
                inputString.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING
            )

            // テキスト色の設定
            textColor?.let { color ->
                setSpan(
                    ForegroundColorSpan(color),
                    0,
                    inputString.length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING
                )
            }

            // 下線は stringInTail があればそこまで含める
            setSpan(
                UnderlineSpan(),
                0,
                underlineEnd,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING
            )
        }
        setComposingText(spannableString, 1)
    }

    private fun setEnterKeyAction(
        suggestions: List<Candidate>, currentInputMode: InputMode, insertString: String
    ) {
        Timber.d("setEnterKeyAction: $insertString ${stringInTail.get()} $bunsetsuPositionList $henkanPressedWithBunsetsuDetect")
        val index = resolveNonLoadingCandidateIndex(
            suggestions = suggestions,
            insertString = insertString,
            requestedIndex = (suggestionClickNum - 1).coerceAtLeast(0)
        ) ?: return
        suggestionClickNum = index + 1
        val nextSuggestion = suggestions[index]
        if (insertString.isNotEmpty() && nextSuggestion.length.toInt() == insertString.length &&
            stringInTail.get().isEmpty()
        ) {
            Phase1Diagnostics.finishPauseBoundary(
                insertString.length,
                pauseBoundaryBoundariesOf(nextSuggestion, insertString.length),
                route = "henkan_enter",
            )
        } else if (insertString.isNotEmpty()) {
            Phase1Diagnostics.discardPauseBoundary("partial_henkan", seedBaseline = true)
        }
        if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
        withTopRowLearningInput(insertString) {
            processCandidate(
                candidate = nextSuggestion,
                insertString = insertString,
                currentInputMode = currentInputMode,
                position = index,
                explicitlySelected = true,
            )
        }
        clearSuggestionStateAfterCommit()
        resetFlagsEnterKey()
    }

    private fun updateUIinHenkan(mainView: MainLayoutBinding, insertString: String) {
    }

    private suspend fun setSuggestionOnView(
        inputString: String, mainView: MainLayoutBinding
    ) {
        Timber.d("setSuggestionOnView: tabPosition first: $inputString $suggestionClickNum")
        if (inputString.isEmpty() || suppressSuggestions || suggestionClickNum > 0) return
        val tabPosition = mainView.candidateTabLayout.selectedTabPosition
        Timber.d("setSuggestionOnView: tabPosition: $tabPosition $bunsetsuPositionList")
        val mode = CandidateQueryModeResolver.resolve(
            tabVisible = candidateTabVisibility == true,
            tabOrder = candidateTabOrder,
            selectedPosition = tabPosition,
        )
        val token = candidateRequestTracker.begin(
            input = inputString,
            mode = mode,
            editorMutationRevision = editorMutationRevision.current(),
        )
        setCandidatesForMode(inputString, mainView, mode, token)
        Timber.d("setSuggestionOnView auto: $inputString $stringInTail $tabPosition $bunsetsuPositionList ${isHenkan.get()} $henkanPressedWithBunsetsuDetect $bunsetusMultipleDetect")
    }

    private suspend fun setCandidatesForMode(
        input: String,
        mainView: MainLayoutBinding,
        mode: CandidateQueryMode,
        token: CandidateRequestToken,
    ) {
        // 画面文脈（入力欄の前後）は変換の前に（ラティスの文脈ノード加点がこの変換に効くように）
        if (mode != CandidateQueryMode.EISUKANA) ensureEditorContextBeforeLattice(input)
        if (
            (mode == CandidateQueryMode.NO_TAB_DEFAULT || mode == CandidateQueryMode.CONVERSION) &&
            shouldUseNecookeyTwoRowBar()
        ) {
            setCandidatesNecookeyTwoRow(input, mainView, token)
            return
        }
        cancelNecookeyTwoRowBar()
        when (mode) {
            CandidateQueryMode.NO_TAB_DEFAULT -> setCandidatesOriginal(input, mainView, token)
            CandidateQueryMode.PREDICTION -> setCandidates(input, mainView, token)
            CandidateQueryMode.CONVERSION -> setCandidatesWithoutPrediction(input, mainView, token)
            CandidateQueryMode.EISUKANA -> setCandidatesEnglishKana(input, token)
        }
    }

    private suspend fun setCandidates(
        insertString: String,
        mainView: MainLayoutBinding,
        token: CandidateRequestToken,
    ) {
        val requestToken = beginRerankRequest()
        val candidates = getSuggestionList(insertString, mainView, token)
        val filtered = if (stringInTail.get().isNotEmpty()) {
            candidates.filter { it.length.toInt() == insertString.length }
        } else {
            candidates
        }
        val rerankContext = if (isRerankEligible(insertString)) getConversionContext(insertString) else null
        val displayedCandidates = filtered
        if (!shouldApplyCandidateResult(insertString, token)) {
            return
        }
        val shouldApplyLiveConversionNow =
            shouldStartLiveConversion(insertString) && !hasConvertedKatakana
        // ちらつき対策: 並べ替えが走るなら、ラティスの結果は候補欄にも入力欄にも出さずに待つ（並べ替えが終わってから 1 回だけ）
        val holdForRerank = rerankContext != null && shouldGateComposing() &&
            displayedCandidates.isNotEmpty() && filtered.any { it.length.toInt() == insertString.length }
        val gateComposing = shouldApplyLiveConversionNow && holdForRerank
        val shouldApplyLiveConversion = shouldApplyLiveConversionNow && !gateComposing
        if (!holdForRerank) heldCandidateUi.drop(insertString)
        // 入力欄と候補欄を同時に1回だけ反映する（遅延なし）。
        val applyLiveConversionBeforeCandidateStrip = shouldApplyLiveConversion
        if (applyLiveConversionBeforeCandidateStrip) {
            // This is the completed conversion candidate, not a raw composing fallback. Keep the
            // candidate-strip DiffUtil work out of the visible live-conversion critical path.
            if (!shouldApplyCandidateResult(insertString, token)) return
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull(),
                )
            ) return
        }
        if (holdForRerank) {
            heldCandidateUi.hold(insertString) {
                updateDisplayedCandidates(insertString = insertString, candidates = displayedCandidates, token = token)
                updateBunsetsuSpaceKeyIfNeeded(mainView, displayedCandidates, insertString)
            }
        } else {
            updateDisplayedCandidates(
                insertString = insertString,
                candidates = displayedCandidates,
                token = token,
            )
        }

        if (shouldApplyLiveConversion && !applyLiveConversionBeforeCandidateStrip) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull()
                )
            ) {
                return
            }
        } else if (isLiveConversionEnable != true && !hasConvertedKatakana && henkanPressedWithBunsetsuDetect) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull()
                )
            ) {
                return
            }
        }
        Timber.d("setCandidates called: $bunsetusMultipleDetect $bunsetsuPositionList i:[$insertString] s:[$stringInTail]")
        if (!holdForRerank) updateBunsetsuSpaceKeyIfNeededOnMain(mainView, displayedCandidates, insertString)

        if (gateComposing) {
            val current = withContext(Dispatchers.Main.immediate) {
                if (!shouldApplyCandidateResult(insertString, token)) return@withContext false
                if (!hasConvertedKatakana) armComposingGate(insertString, displayedCandidates.first())
                true
            }
            if (!current) return
        }
        if (rerankContext != null) {
            launchRerankForList(
                requestToken = requestToken,
                insertString = insertString,
                baseCandidates = filtered,
                context = rerankContext,
                mainView = mainView,
                candidateToken = token,
            )
        }

    }

    private suspend fun setCandidatesOriginal(
        insertString: String,
        mainView: MainLayoutBinding,
        token: CandidateRequestToken,
    ) {
        val requestToken = beginRerankRequest()
        val candidates = getSuggestionListOriginal(insertString, mainView, token)
        val filtered = if (stringInTail.get().isNotEmpty()) {
            candidates.filter { it.length.toInt() == insertString.length }
        } else {
            candidates
        }
        val rerankContext = if (isRerankEligible(insertString)) getConversionContext(insertString) else null
        val displayedCandidates = filtered
        if (!shouldApplyCandidateResult(insertString, token)) {
            return
        }
        val shouldApplyLiveConversionNow =
            shouldStartLiveConversion(insertString) && !hasConvertedKatakana
        // ちらつき対策: 並べ替えが走るなら、ラティスの結果は候補欄にも入力欄にも出さずに待つ（並べ替えが終わってから 1 回だけ）
        val holdForRerank = rerankContext != null && shouldGateComposing() &&
            displayedCandidates.isNotEmpty() && filtered.any { it.length.toInt() == insertString.length }
        val gateComposing = shouldApplyLiveConversionNow && holdForRerank
        val shouldApplyLiveConversion = shouldApplyLiveConversionNow && !gateComposing
        if (!holdForRerank) heldCandidateUi.drop(insertString)
        // 入力欄と候補欄を同時に1回だけ反映する（遅延なし）。
        val applyLiveConversionBeforeCandidateStrip = shouldApplyLiveConversion
        if (applyLiveConversionBeforeCandidateStrip) {
            if (!shouldApplyCandidateResult(insertString, token)) return
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull(),
                )
            ) return
        }
        if (holdForRerank) {
            heldCandidateUi.hold(insertString) {
                updateDisplayedCandidates(insertString = insertString, candidates = displayedCandidates, token = token)
                updateBunsetsuSpaceKeyIfNeeded(mainView, displayedCandidates, insertString)
            }
        } else {
            updateDisplayedCandidates(
                insertString = insertString,
                candidates = displayedCandidates,
                token = token,
            )
        }

        if (shouldApplyLiveConversion && !applyLiveConversionBeforeCandidateStrip) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull()
                )
            ) {
                return
            }
        } else if (isLiveConversionEnable != true && !hasConvertedKatakana && henkanPressedWithBunsetsuDetect) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull()
                )
            ) {
                return
            }
        }
        Timber.d("setCandidates called: $bunsetusMultipleDetect $bunsetsuPositionList i:[$insertString] s:[$stringInTail]")
        if (!holdForRerank) updateBunsetsuSpaceKeyIfNeededOnMain(mainView, displayedCandidates, insertString)

        if (gateComposing) {
            val current = withContext(Dispatchers.Main.immediate) {
                if (!shouldApplyCandidateResult(insertString, token)) return@withContext false
                if (!hasConvertedKatakana) armComposingGate(insertString, displayedCandidates.first())
                true
            }
            if (!current) return
        }
        if (rerankContext != null) {
            launchRerankForList(
                requestToken = requestToken,
                insertString = insertString,
                baseCandidates = filtered,
                context = rerankContext,
                mainView = mainView,
                candidateToken = token,
            )
        }
    }

    private suspend fun setCandidatesWithoutPrediction(
        insertString: String,
        mainView: MainLayoutBinding,
        token: CandidateRequestToken,
    ) {
        beginRerankRequest()
        val candidates = getSuggestionListWithoutPrediction(insertString, token)
        val legacyFiltered = if (stringInTail.get().isNotEmpty()) {
            candidates.filter { it.length.toInt() == insertString.length }
        } else {
            candidates
        }
        val legacyFirst = legacyFiltered.firstOrNull()
        val stageTop = if (stringInTail.get().isEmpty() && shouldApplyCandidateResult(insertString, token)) legacyListScreenPair(insertString, legacyFirst) else null
        val filtered = if (stageTop != null) {
            listOf(stageTop) + legacyFiltered.filter { it.string != stageTop.string }
        } else {
            legacyFiltered
        }
        if (stageTop != null && shouldApplyCandidateResult(insertString, token)) {
            withContext(Dispatchers.Main.immediate) { adoptRerankBunsetsuPath(insertString, stageTop) }
        }
        val displayedCandidates = filtered
        if (!shouldApplyCandidateResult(insertString, token)) {
            return
        }
        if (!suppressSuggestions) {
            updateSuggestionAdaptersOnMain(
                candidates = displayedCandidates,
                insertString = insertString,
                token = token,
            )
        }

        if (shouldStartLiveConversion(insertString) && !hasConvertedKatakana) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = filtered.firstOrNull()
                )
            ) {
                return
            }
        } else if (isLiveConversionEnable != true && !hasConvertedKatakana && henkanPressedWithBunsetsuDetect) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = displayedCandidates.firstOrNull()
                )
            ) {
                return
            }
        }
        Timber.d("setCandidates called: $bunsetusMultipleDetect $bunsetsuPositionList i:[$insertString] s:[$stringInTail]")
        bunsetsuPositionList?.let {
            if (bunsetusMultipleDetect && it.isNotEmpty()) {
                withContext(Dispatchers.Main.immediate) {
                    if (!shouldApplyCandidateResult(insertString, token)) return@withContext
                    handleJapaneseModeSpaceKeyWithBunsetsu(
                        mainView, filtered, insertString
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // necookey: two-row candidate bar
    //
    // Top row:    [Sumire bunsetsu conversion, ambiguous bunsetsu re-chosen by zenz]
    //             + alternatives for the first bunsetsu (same reading range), Sumire order.
    // Bottom row: prediction candidates (queryPrediction) not already in the top row.
    //
    // Only the docked keyboard with a software keyboard uses it, and only while composing (no
    // henkan / bunsetsu-session / tail state). Every other state falls back to Sumire's own bar.
    // ------------------------------------------------------------------------------------------

    /** 2段候補バーは常にオン（設定は 2026-10-30 に削除）。 */
    private fun isNecookeyTwoRowSurfaceAvailable(): Boolean = true

    private fun shouldUseNecookeyTwoRowBar(): Boolean =
        isNecookeyTwoRowSurfaceAvailable() &&
            stringInTail.get().isEmpty() &&
            !isHenkan.get() &&
            suggestionClickNum == 0 &&
            !isBunsetsuCursorMoveSessionActive()

    /** Extra candidate-strip height reserved for the bottom row (0 when the bar is off). */
    private fun necookeyPredictionRowBudgetDp(): Int =
        if (isNecookeyTwoRowSurfaceAvailable()) NECOOKEY_PREDICTION_ROW_HEIGHT_DP else 0

    /** SUMIRE-LM リランカーの経路を使うか（設定キーは旧 zenz ゲートのまま）。 */
    private fun necookeyRerankEnabled(): Boolean = true

    @Suppress("UNUSED_PARAMETER")
    private fun isNecookeyActionCandidate(candidate: Candidate): Boolean = false

    private fun cancelNecookeyTwoRowBar() {
        necookeyRerankJob?.cancel()
        necookeyRerankJob = null
        necookeyRerankJobKey = null
        necookeyRerankJobInput = null
        necookeyShownForFeedback = null
        necookeyShownNextWords = emptyMap()
        runOnMainThread { clearChipBarState() }
        if (necookeyPredictionRowInput.isNotEmpty() || necookeyPredictionRowCandidates.isNotEmpty()) {
            necookeyPredictionRowInput = ""
            necookeyPredictionRowCandidates = emptyList()
            runOnMainThread { syncNecookeyPredictionRow(candidatesShown = false) }
        }
    }


    /** 直近に後段（画面文脈の同音の対）が変えた 1 位（読み, 表記, 段）。変換ミスの記録の src 列に使う（メモリだけ）。 */
    @Volatile private var lastStageSource: Triple<String, String, String>? = null

    private fun stageSourceFor(reading: String, shown: String): String =
        lastStageSource?.takeIf { it.first == reading && it.second == shown }?.third.orEmpty()

    private suspend fun setCandidatesNecookeyTwoRow(
        insertString: String,
        mainView: MainLayoutBinding,
        token: CandidateRequestToken,
    ) {
        beginRerankRequest()
        // Latest-wins, but only a request for a different reading cancels the running inference.
        // A refresh for the same reading (selection update, live-conversion echo) may return early
        // below; cancelling here would drop the final keystroke's zenz result.
        if (necookeyRerankJobInput != insertString) {
            necookeyRerankJob?.cancel()
            necookeyRerankJob = null
            necookeyRerankJobKey = null
            necookeyRerankJobInput = insertString
        }
        necookeyRerankLatestToken = token
        val screenPairOn = isHybridEligible(insertString) && screenContextLexicon() != null

        // Prediction first: both lookups update the shared bunsetsu state, and the conversion
        // result must be the one left behind for space / henkan handling.
        // 長文高速化: 20字超は予測のエンジンクエリ（全文ラティス）を省略し安い予測だけ残す。
        // 計測は Phase1Diagnostics（既定オフ、数字のみ）へ読み長バケット別に記録する。
        val skipPredictionEngine =
            necookeyCandidateBarConfig.shouldSkipPredictionEngine(insertString.length)
        val predictionStartMs = SystemClock.uptimeMillis()
        val predictions = getSuggestionList(
            insertString, mainView, token,
            skipEnginePrediction = skipPredictionEngine,
        )
        Phase1Diagnostics.recordKeystrokeLatency(
            insertString.length,
            predictionMs = SystemClock.uptimeMillis() - predictionStartMs,
            predictionEngineSkipped = skipPredictionEngine,
        )
        if (!shouldApplyCandidateResult(insertString, token)) {
            Phase1Diagnostics.recordKeystrokeStale(insertString.length)
            return
        }

        var core: KanaKanjiQueryResult? = null
        val conversionStartMs = SystemClock.uptimeMillis()
        val conversion = getSuggestionListWithoutPrediction(
            insertString = insertString,
            token = token,
            nBestOverride = necookeyCandidateBarConfig.conversionNBestFor(insertString.length, nBest),
            coreResultSink = { core = it },
        )
        Phase1Diagnostics.recordKeystrokeLatency(
            insertString.length,
            conversionMs = SystemClock.uptimeMillis() - conversionStartMs,
        )
        if (!shouldApplyCandidateResult(insertString, token)) {
            Phase1Diagnostics.recordKeystrokeStale(insertString.length)
            return
        }

        val baseAnalysis = core?.let { result -> analyzeNecookeyBunsetsu(insertString, result) }
        necookeyLearningAnalysis = baseAnalysis
        necookeyLearningSegmentsByString = core?.candidateSegmentsByString.orEmpty()
        val rerankOn = baseAnalysis != null && isRerankEligible(insertString)
        // 並べ替えの対象外（33 字以上）でも画面文脈の同音の対の段は回す（古典の 1 位のまま）
        val hybridOnly = !rerankOn && baseAnalysis != null && screenPairOn
        // Capture editor context before publishing the initial bar, which may apply live
        // conversion and mutate the composing text.
        val context = if (rerankOn || hybridOnly) getConversionContext(insertString) else null
        if (!shouldApplyCandidateResult(insertString, token)) return
        val leftContext = when {
            isLearnDictionaryMode != true -> ""
            context != null -> context.leftContext
            else -> getConversionContext(insertString).leftContext
        }
        necookeyLeftContext = leftContext
        necookeyLeftContextInput = insertString
        var chipSegmentation = chipSegmentationWithLearning(
            reading = insertString,
            conversion = conversion,
            base = ChipSegmentation(
                segmentsByString = core?.candidateSegmentsByString.orEmpty(),
                splitPatternByCandidateString = core?.bunsetsuResult?.splitPatternByCandidateString.orEmpty(),
            ),
        )
        // 覚えたチップの区切り（結合・分割、2026-12-31）を語分割と文節区切りに当てる（表記は変えない）。
        if (isLearnDictionaryMode == true) {
            val beforeSeg = chipSegmentation
            chipSegmentation = LearnedChipSplit.applyBoundaries(insertString, conversion, chipSegmentation, UserHistoryStage::refineBoundaries)
            // 区切り学習の効き（診断、数字のみ）: 表示される1位候補の区切りが
            // 変わったときだけ数える。全候補の差分の和集合だと、表示されていない
            // 候補の変更まで数えたり、候補間で足し引きが相殺したりする。
            // 語分割だけが変わる場合（埋め込み範囲の切り出し）も区間開始位置で拾う。
            if (Phase1Diagnostics.enabled) {
                val primarySurface = conversion.firstOrNull {
                    it.length.toInt() == insertString.length
                }?.string
                if (primarySurface != null) {
                    fun cuts(seg: ChipSegmentation): Set<Int> =
                        (seg.splitPatternByCandidateString[primarySurface].orEmpty() +
                            seg.segmentsByString[primarySurface].orEmpty().map { it.inputStart })
                            .filter { it in 1 until insertString.length }.toSet()
                    val before = cuts(beforeSeg)
                    val after = cuts(chipSegmentation)
                    if (before != after) {
                        Phase1Diagnostics.noteBoundaryApplied(
                            insertString, after - before, before - after,
                        )
                    }
                }
            }
        }
        if (!shouldApplyCandidateResult(insertString, token)) return
        // 確定履歴の後段（learning/history、つなぎ目 1）: 学習が先頭を決めたら、それを出して並べ替えは回さない。
        refreshNotationPreference()
        val historyPick = if (isLearnDictionaryMode == true) {
            UserHistoryStage.rewrite(insertString, conversion) { c -> chipSegmentation.segmentsByString[c.string].orEmpty() }
                ?.takeUnless { conversion.firstOrNull()?.let { top -> historyDropsScreenWord(top.string, it.string) } == true }
        } else {
            null
        }
        chipBarSource = ChipBarSource(
            input = insertString,
            conversion = conversion,
            segmentsByString = withHistorySegments(chipSegmentation.segmentsByString, historyPick),
            splitPatternByCandidateString = chipSegmentation.splitPatternByCandidateString,
            editorLeftContext = context?.leftContext ?: leftContext,
        )
        val nextWords = lookupNextWords(leftContext, insertString)
        if (!shouldApplyCandidateResult(insertString, token)) return

        val sumireTop = baseAnalysis?.primary
        val cacheKey = if (sumireTop != null && context != null) {
            rerankKey(context, insertString, sumireTop.string)
        } else {
            null
        }
        val cached = cacheKey?.let { key ->
            synchronized(necookeyRerankOverrideCache) { necookeyRerankOverrideCache[key] }
        }
        val cachedOverride = historyPick ?: cached?.override


        if (!shouldApplyCandidateResult(insertString, token)) return
        val expressionBank = if (screenContextAllowed()) {
            ScreenContextStore.expressionBank(screenContextPackage(), System.currentTimeMillis())
        } else {
            null
        }
        // 予測の並びは辞書の前方一致順ではなく、後続語（左文脈）・履歴・ユーザー辞書・
        // 相手表記を主信号にする（PredictionRanker）。辞書順は弱い事前分布としてだけ残す。
        val merged = PredictionRanker.rank(
            predictions = predictions,
            textOf = { it.string },
            nextWords = nextWords,
            toCandidate = ::nextWordCandidate,
            expressionBank = expressionBank,
            now = System.currentTimeMillis(),
            input = insertString,
            sourceOf = { candidate ->
                when (candidate.type) {
                    CANDIDATE_TYPE_LEARNED_DICTIONARY -> PredictionRanker.Source.HISTORY
                    CANDIDATE_TYPE_USER_DICTIONARY -> PredictionRanker.Source.USER_DICTIONARY
                    else -> PredictionRanker.Source.ENGINE
                }
            },
            readingLengthOf = { it.length.toInt() },
        )
        necookeyShownNextWords = merged.backedBy
        // 文の途中の予測（2027-01-02）: 末尾の接頭辞で引いた文節完成を予測行の先頭に置く。
        // 表示は予測した文節だけ、確定文字列は手前の表記＋予測表記（候補の commitText）。
        val tailPredictions = tailPredictionCandidates(
            insertString, conversion, chipSegmentation, expressionBank,
        )
        if (!shouldApplyCandidateResult(insertString, token)) return
        val barPredictions = tailPredictions + merged.candidates
        // 左文脈で前に選んだ同音（本家 #1437 の考え方、NextWordHomophonePolicy）: 後続語の表で読みが入力全体と同じ表記を先頭に。
        // 使ったときは並べ替え（SUMIRE-LM）を走らせない（利用者の文脈を LM の好みで戻さない）。確定履歴の後段（historyPick）より優先（文脈つきの方が狭い）。
        val contextHomophone = NextWordHomophonePolicy.pick(
            input = insertString,
            conversion = conversion,
            textOf = { it.string },
            readingLengthOf = { it.length.toInt() },
            nextWords = nextWords,
            now = System.currentTimeMillis(),
            currentTop = (cachedOverride ?: sumireTop ?: conversion.firstOrNull())?.string,
        )
        val bar = TwoRowCandidateBarPlanner.plan(
            input = insertString,
            conversionCandidates = conversion,
            analysis = baseAnalysis,
            primaryOverride = contextHomophone ?: cachedOverride,
            predictionCandidates = barPredictions,
            config = necookeyCandidateBarConfig,
            isActionCandidate = ::isNecookeyActionCandidate,
            primaryFallback = if (contextHomophone != null) null else cached?.fallback,
        )
        // ちらつき対策（2026-12-14）: この後で並べ替え（SUMIRE-LM と後段、または画面文脈の同音の対だけ）が走るなら、
        // ラティスの結果は候補欄にも入力欄にも出さずに待ち、並べ替えが終わってから 1 回だけ出す（期限なし）。
        // cached・学習・文脈の同音が先頭なら最終なのですぐ出す。同じ読み・同じ文脈で並べ替えがもう走っているなら、
        // その並べ替えが出す（ここでは何も出さない。ラティスの結果を出し直すと、ちらつく）。
        val rerankWillRun = contextHomophone == null && historyPick == null && sumireTop != null &&
            cacheKey != null && cached == null && context != null
        val rerankAlreadyRunning = rerankWillRun && necookeyRerankJobKey == cacheKey &&
            necookeyRerankJob?.isActive == true
        val holdForRerank = rerankWillRun && shouldGateComposing()
        if (holdForRerank && rerankAlreadyRunning) {
            // 走っている並べ替えが最終結果（か、持っているラティスの結果）を出す
        } else if (holdForRerank) {
            holdNecookeyTwoRowBar(insertString, bar, token)
        } else {
            heldCandidateUi.drop(insertString)
            publishNecookeyTwoRowBar(insertString, bar, token, applyLiveConversion = true)
        }

        if (contextHomophone != null) {
            necookeyRerankJob?.cancel()
            necookeyRerankJob = null
            necookeyRerankJobKey = null
            return
        }

        // Keep a running rerank for exactly this context/reading/draft; anything else is superseded.
        val keepRunning = cacheKey != null && necookeyRerankJobKey == cacheKey && necookeyRerankJob?.isActive == true
        if (!keepRunning) {
            necookeyRerankJob?.cancel()
            necookeyRerankJob = null
            necookeyRerankJobKey = null
        }
        if (historyPick == null && sumireTop != null && cacheKey != null && cached == null && context != null && !keepRunning) {
            necookeyRerankJobKey = cacheKey
            launchRerankForTwoRow(
                screenPair = screenPairOn,
                rerank = rerankOn,
                insertString = insertString,
                analysis = baseAnalysis,
                sumireTop = if (sumireTop.conversionSegments.isNotEmpty()) sumireTop else sumireTop.copy(
                    conversionSegments = core?.candidateSegmentsByString?.get(sumireTop.string).orEmpty(),
                ),
                cacheKey = cacheKey,
                context = context,
                conversion = conversion,
                predictions = barPredictions,
                token = token,
            )
        }
    }

    private fun launchRerankForTwoRow(
        screenPair: Boolean,
        rerank: Boolean,
        insertString: String,
        analysis: BunsetsuAnalysis,
        sumireTop: Candidate,
        cacheKey: String,
        context: ConversionContext,
        conversion: List<Candidate>,
        predictions: List<Candidate>,
        token: CandidateRequestToken,
    ) {
        necookeyRerankJob = scope.launch {
            var shown: Candidate? = null
            var fallback: Candidate? = null
            fun stillCurrent(): Boolean =
                necookeyRerankJobKey == cacheKey && shouldApplyCandidateResult(insertString)
            if (!stillCurrent()) return@launch
            /** [provisional] = 途中の結果: 候補欄だけ更新し、入力欄は変えない（入力欄は最終 1 位だけ）。 */
            suspend fun show(rerankTop: Candidate, provisional: Boolean) {
                if (!stillCurrent()) return
                if (!shouldUseNecookeyTwoRowBar()) return
                // 確定履歴の後段（つなぎ目 1）: 並べ替えの 1 位の後にかける。
                val top = historyAfterRerank(insertString, rerankTop, conversion)
                val override = top.takeIf {
                    it.string != sumireTop.string
                }
                if (override == shown) return
                val bar = TwoRowCandidateBarPlanner.plan(
                    input = insertString,
                    conversionCandidates = conversion,
                    analysis = analysis,
                    primaryOverride = override,
                    predictionCandidates = predictions,
                    config = necookeyCandidateBarConfig,
                    isActionCandidate = ::isNecookeyActionCandidate,
                    primaryFallback = fallback,
                )
                if (!provisional && !stillCurrent()) return
                shown = override
                // 最終結果だけを出す: 持っていたラティスの結果は捨てる
                if (!provisional) heldCandidateUi.drop(insertString)
                publishNecookeyTwoRowBar(insertString, bar, necookeyRerankLatestToken ?: token, applyLiveConversion = false)
                if (provisional) return
                val primary = bar.primary ?: return
                writeRerankFinalComposing(insertString, primary) {
                    stillCurrent() &&
                        shouldStartLiveConversion(insertString) && !hasConvertedKatakana &&
                        inputString.value == insertString && !isChipBarTouched(insertString)
                }
            }
            val rerankStartMs = SystemClock.uptimeMillis()
            val deadlineJob = scope.launch {
                delay(RERANK_HOLD_DEADLINE_MS)
                if (stillCurrent() && heldCandidateUi.isHolding(insertString)) {
                    Timber.d("rerank hold deadline: releasing lattice result")
                    releaseHeldRerankResult(insertString)
                }
            }
            val outcome = try {
                runSumireLmStep(insertString, sumireTop, context, conversion, screenPair, rerank)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "sumire-lm rerank (two-row) failed")
                null
            } finally {
                deadlineJob.cancel()
            }
            // 候補欄・入力欄はこの並べ替え（pool クエリ＋採点）が終わるまで門で待つ。
            // 予測/変換と同じ読み長バケットで測り、待ち時間の内訳を見えるようにする。
            Phase1Diagnostics.recordKeystrokeLatency(
                insertString.length,
                rerankMs = SystemClock.uptimeMillis() - rerankStartMs,
            )
            if (outcome == null) {
                // 失敗・使えない: 持っていたラティスの結果を今 1 回出す
                if (stillCurrent()) releaseHeldRerankResult(insertString)
                return@launch
            }
            if (!stillCurrent()) return@launch
            shown = null // a same-reading refresh may have repainted the bar since the provisional
            fun remember(result: RerankOutcome) {
                synchronized(necookeyRerankOverrideCache) {
                    necookeyRerankOverrideCache[cacheKey] =
                        RerankCacheEntry(result.top.takeIf { result.changed }, result.beforeHybrid)
                }
            }
            remember(outcome)
            fallback = outcome.beforeHybrid
            show(outcome.top, provisional = false)
            // 1 位が変わらない（表示も同じ）: 持っていたラティスの結果を今 1 回出す
            if (stillCurrent()) releaseHeldRerankResult(insertString)
        }
    }

    private fun nextWordCandidate(entry: NextWordEntity): Candidate = Candidate(
        string = entry.output,
        type = CANDIDATE_TYPE_NEXT_WORD,
        length = entry.reading.length.toUByte(),
        score = 0,
        yomi = entry.reading,
    )

    /**
     * 文の途中の予測候補（2027-01-02）。読みの末尾 1〜8 字を接頭辞として、チップ層・旧履歴
     * （UserHistoryStage.tailChipPredictions）、ユーザー辞書、システム辞書（TailPrediction）から
     * 文節の完成形を引く。出すのは辞書語と学習語だけ。表示は予測した文節だけにし、
     * commitText に「手前の表記＋予測表記」、yomi に「手前の読み＋予測読み」を入れるので、
     * タップ確定は従来の予測と同じ経路で全文が確定する。
     * 手前の表記が一意に決まる（接頭辞の開始が 1 位経路の語の境目に合う）ものだけ出す。
     */
    private suspend fun tailPredictionCandidates(
        insertString: String,
        conversion: List<Candidate>,
        chipSegmentation: ChipSegmentation,
        expressionBank: ExpressionBank?,
    ): List<Candidate> {
        if (insertString.length < 5) return emptyList()
        val top = conversion.firstOrNull { it.length.toInt() == insertString.length } ?: return emptyList()
        val segs = chipSegmentation.segmentsByString[top.string].orEmpty()
            .ifEmpty { top.conversionSegments }
        if (segs.isEmpty() || segs.last().inputEnd != insertString.length) return emptyList()
        val now = System.currentTimeMillis()
        data class Scored(val start: Int, val reading: String, val surface: String, val score: Double, val type: Byte, val source: Phase1Diagnostics.PredSource)
        val items = ArrayList<Scored>()
        fun prevOf(start: Int): Pair<String, String>? =
            segs.lastOrNull { it.inputEnd <= start }?.let { seg ->
                insertString.substring(seg.inputStart, seg.inputEnd) to seg.output
            }
        if (isLearnDictionaryMode == true) {
            for ((start, cp) in UserHistoryStage.tailChipPredictions(insertString, ::prevOf, limit = 6)) {
                items += Scored(
                        start, cp.reading, cp.surface, cp.score, CANDIDATE_TYPE_LEARNED_DICTIONARY,
                        if (cp.fromChipLayer) Phase1Diagnostics.PredSource.CHIP_LAYER
                        else Phase1Diagnostics.PredSource.OLD_HISTORY,
                    )
            }
        }
        // ユーザー辞書: 語の境目に合う接尾辞だけ引く（問い合わせ回数を抑える）。
        if (isUserDictionaryEnable == true) {
            val starts = segs.map { it.inputStart }.filter { start ->
                start >= 1 && insertString.length - start in 2..TailPrediction.MAX_SUFFIX
            }
            for (start in starts) {
                val suffix = insertString.substring(start)
                val words = try {
                    withContext(Dispatchers.IO) {
                        userDictionaryRepository.searchByReadingPrefixSuspend(
                            prefix = suffix,
                            limit = userDictionaryPredictionCandidateLimit,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "tail prediction: user dictionary lookup failed")
                    emptyList()
                }
                for (word in words) {
                    if (word.reading.length <= suffix.length) continue
                    items += Scored(
                        start, word.reading, word.word,
                        score = 1.5 + TailPrediction.SUFFIX_WEIGHT * suffix.length,
                        type = CANDIDATE_TYPE_USER_DICTIONARY,
                        source = Phase1Diagnostics.PredSource.USER_DICT,
                    )
                }
            }
        }
        for (item in TailPrediction.dictionaryItems(
            reading = insertString,
            segs = segs,
            limit = 6,
            screenFeature = expressionBank?.let { bank -> { surface: String -> bank.feature(surface, now) } },
        )) {
            items += Scored(item.start, item.reading, item.surface, item.score, 1.toByte(), Phase1Diagnostics.PredSource.TAIL_DICT)
        }
        val best = LinkedHashMap<String, Candidate>()
        for (item in items.sortedByDescending { it.score }) {
            if (item.surface in best) continue
            val prefixSegs = segs.filter { it.inputEnd <= item.start }
            if (prefixSegs.isEmpty() || prefixSegs.last().inputEnd != item.start) continue
            val fullReading = insertString.substring(0, item.start) + item.reading
            if (fullReading.length > 255 || fullReading.length <= insertString.length) continue
            val prefixSurface = prefixSegs.joinToString("") { it.output }
            best[item.surface] = Candidate(
                string = item.surface,
                type = item.type,
                length = fullReading.length.toUByte(),
                score = 0,
                yomi = fullReading,
                commitText = prefixSurface + item.surface,
            )
            if (best.size >= TAIL_PREDICTION_SLOTS) break
        }
        tailPredictionSources = best.values.associate { c ->
            c.commitText to (items.firstOrNull {
                it.surface == c.string && c.commitText.endsWith(it.surface)
            }?.source ?: Phase1Diagnostics.PredSource.OTHER)
        }
        return best.values.toList()
    }

    /** Learned following words for [leftContext] whose reading starts with the current input. */
    private suspend fun lookupNextWords(
        leftContext: String,
        insertString: String,
        limit: Int = NEXT_WORD_CANDIDATE_LIMIT,
    ): List<NextWordEntity> {
        if (isLearnDictionaryMode != true || leftContext.isBlank()) return emptyList()
        if (insertString.length > NextWordPolicy.MAX_READING_LENGTH) return emptyList()
        return try {
            withContext(Dispatchers.IO) {
                nextWordRepository.lookup(leftContext, insertString, limit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "next word lookup failed")
            emptyList()
        }
    }

    /**
     * 未入力時の後続候補を下段へ（2026-12-29）。上段は戻す／クリップボード等の
     * 空状態のままにし、下段だけを左文脈の後続語＋助詞で埋める。
     * 確定直後・カーソル移動・キーボード表示のたびに呼ぶ（80ms でまとめる）。
     * 学習しない欄・パスワード・プライベートでは左文脈を読まない。
     */
    private fun refreshZeroQuerySuccessors() {
        val requestId = zeroQuerySuccessorRequestId.incrementAndGet()
        zeroQuerySuccessorJob?.cancel()
        if (inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty() ||
            currentInputModeForSession != InputMode.ModeJapanese ||
            keyboardSymbolViewState.value.isShown || suppressSuggestions ||
            editorTextSelected || !isLearningWriteEnabled() || !screenContextAllowed()
        ) {
            if (zeroQuerySuccessorCandidates.isNotEmpty()) {
                zeroQuerySuccessorCandidates = emptyList()
                zeroQuerySuccessorLeftContext = ""
                runOnMainThread { syncNecookeyPredictionRow(candidatesShown = false) }
            }
            return
        }
        val connection = currentInputConnection ?: return
        zeroQuerySuccessorJob = scope.launch {
            delay(80)
            if (zeroQuerySuccessorRequestId.get() != requestId) return@launch
            val leftContext = try {
                withContext(Dispatchers.IO) {
                    connection.getTextBeforeCursor(64, 0)?.toString().orEmpty()
                        .substringAfterLast('\n')
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "zero-query successor: left context failed")
                return@launch
            }
            if (zeroQuerySuccessorRequestId.get() != requestId ||
                inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()
            ) {
                return@launch
            }
            // 後続候補は実機でリスト848回・選択0件（2027-01-01、ZQNG停止後も
            // 学習・表現バンク由来が選ばれていない）。生成を止め、全文チェックの
            // 提示だけ残す。復活は lookupNextWords の配線を戻す。
            val planned = emptyList<ZeroQuerySuccessorPolicy.Suggestion>()
            val ngramSurfaces = planned.filter { it.ngram }.mapTo(HashSet()) { it.surface }
            val candidates = planned.map { suggestion ->
                Candidate(
                    string = suggestion.surface,
                    type = CANDIDATE_TYPE_NEXT_WORD,
                    length = suggestion.reading.length.toUByte(),
                    score = 0,
                    yomi = suggestion.reading,
                )
            }
            withContext(Dispatchers.Main.immediate) {
                if (zeroQuerySuccessorRequestId.get() != requestId ||
                    inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()
                ) {
                    return@withContext
                }
                zeroQuerySuccessorLeftContext = leftContext
                zeroQueryNgramShown = ngramSurfaces
                Phase1Diagnostics.recordZeroQueryShown(candidates.size, ngramSurfaces.size)
                // Hark案Dの提示が残っていれば後続候補の前に保つ（勝手に消さない）。
                val fullTextItems = zeroQuerySuccessorCandidates
                    .filter { it.type == CANDIDATE_TYPE_FULL_TEXT_CHECK }
                zeroQuerySuccessorCandidates = fullTextItems + candidates
                syncNecookeyPredictionRow(candidatesShown = false)
            }
        }
    }

    /** 今出している後続候補のうち ZQNG 由来の表記（診断の数え分け用。メモリ内だけ、保存しない）。 */
    private var zeroQueryNgramShown: Set<String> = emptySet()

    @Volatile
    private var zeroQueryNgramDictionaryCache: PackedZeroQueryNgramDictionary? = null

    /** 本家 #1629 の ZQNG 辞書（assets、約 2MB）。初回だけ読む（IO スレッドから呼ぶ）。読めなければ空。 */
    private fun zeroQueryNgramDictionary(): PackedZeroQueryNgramDictionary {
        zeroQueryNgramDictionaryCache?.let { return it }
        val dict = runCatching {
            val bytes = assets.open(ZERO_QUERY_NGRAM_ASSET_PATH).use { it.readBytes() }
            PackedZeroQueryNgramDictionary.read(bytes)
        }.onFailure { Timber.w(it, "zero-query ngram: load failed") }
            .getOrDefault(PackedZeroQueryNgramDictionary.EMPTY)
        zeroQueryNgramDictionaryCache = dict
        return dict
    }

    /** 下段の後続候補タップ: そのまま確定し、後続語の連なりとして学習して次の後続を出す。 */
    private fun commitZeroQuerySuccessor(candidate: Candidate, position: Int = -1) {
        if (inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()) return
        if (candidate !in zeroQuerySuccessorCandidates) return
        val surface = candidate.commitText
        if (surface.isEmpty()) return
        val reading = candidate.yomi?.takeIf { it.isNotEmpty() } ?: surface
        val leftContext = zeroQuerySuccessorLeftContext
        Phase1Diagnostics.recordZeroQueryPicked(ngram = surface in zeroQueryNgramShown)
        if (position >= 0) Phase1Diagnostics.noteChipEffortPick(position, isS9 = false)
        zeroQueryNgramShown = emptySet()
        zeroQuerySuccessorRequestId.incrementAndGet()
        zeroQuerySuccessorJob?.cancel()
        zeroQuerySuccessorCandidates = emptyList()
        zeroQuerySuccessorLeftContext = ""
        beginBatchEdit()
        try {
            commitText(surface, 1)
        } finally {
            endBatchEdit()
        }
        if (isLearningWriteEnabled()) {
            val pairs = NextWordPolicy.pairs(
                precedingBunsetsu = lastLearnedBunsetsuOutput
                    ?.takeIf { leftContext.endsWith(it) } ?: leftContext,
                bunsetsu = listOf(reading to surface),
                timestamp = System.currentTimeMillis(),
            )
            lastLearnedBunsetsuOutput = surface
            if (pairs.isNotEmpty()) {
                ioScope.launch {
                    try {
                        nextWordRepository.record(pairs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "Saving zero-query successor failed")
                    }
                }
            }
            if (screenContextAllowed()) {
                ScreenContextStore.recordCommit(
                    screenContextPackage(), surface, System.currentTimeMillis(),
                )
            }
        }
        rememberCommittedTextForReconversion(reading, surface)
        refreshCandidateStripContent(candidatesShown = false)
        refreshZeroQuerySuccessors()
    }

    private fun analyzeNecookeyBunsetsu(
        input: String,
        result: KanaKanjiQueryResult,
    ): BunsetsuAnalysis? {
        val enginePrimary = result.candidates.firstOrNull { it.length.toInt() == input.length }
            ?: return null
        val splits = result.bunsetsuResult?.splitPatternByCandidateString?.get(enginePrimary.string)
            ?: result.bunsetsuResult?.primarySplitPositions.orEmpty()
        return BunsetsuAnalyzer.analyze(
            input = input,
            nBest = result.candidates,
            segmentsByString = result.candidateSegmentsByString,
            splitPositions = splits,
        )
    }

    private suspend fun publishNecookeyTwoRowBar(
        insertString: String,
        bar: TwoRowCandidateBar,
        token: CandidateRequestToken,
        applyLiveConversion: Boolean,
    ) {
        val topRow = bar.topRow
        if (!shouldApplyCandidateResult(insertString, token)) return
        // 候補と入力欄を同時に1回だけ反映する（遅延なし）。
        val willApplyLive = applyLiveConversion && shouldStartLiveConversion(insertString) &&
            !hasConvertedKatakana && !isChipBarTouched(insertString)
        if (willApplyLive) {
            if (!shouldApplyCandidateResult(insertString, token)) return
            if (isChipBarTouched(insertString)) return
        }
        withContext(Dispatchers.Main.immediate) {
            if (!shouldApplyCandidateResult(insertString, token)) return@withContext
            necookeyPredictionRowInput = insertString
            necookeyTopRowInput = insertString
            necookeyPredictionRowCandidates = if (isChipBarMode()) {
                updateChipBarForPublish(insertString, bar)
            } else {
                clearChipBarState()
                bar.predictions
            }
            historyShown = bar.primary?.let { p ->
                val segs = p.conversionSegments.ifEmpty {
                    chipBarSource?.takeIf { it.input == insertString }?.segmentsByString?.get(p.string).orEmpty()
                }
                UserHistoryStage.segsOf(insertString, segs, p.string)?.let { insertString to it }
                    ?: (insertString to listOf(UserHistory.Seg(0, insertString.length, p.string)))
            }
            // 予測の当たり率（診断、数字のみ）: 下段に実際に載った予測だけを記録する。
            // bar.predictions 全体（最大48件のスクロール先まで）を数えると分母が
            // 表示と合わない。チップ選択中で下段がチップ候補のときは予測は
            // 表示されていないので空を渡して前のリストを閉じる。
            // shown の分母は1画面目（先頭 PREDICTION_VISIBLE_SLOTS 件）に入った分だけ。
            if (Phase1Diagnostics.enabled) {
                val predictionKeys = bar.predictions.mapTo(HashSet()) { it.string to it.commitText }
                Phase1Diagnostics.notePredictionShown(
                    insertString,
                    necookeyPredictionRowCandidates.withIndex()
                        .filter { (_, c) -> (c.string to c.commitText) in predictionKeys }
                        .map { (index, c) ->
                            Phase1Diagnostics.PredItem(
                                source = tailPredictionSources[c.commitText] ?: when (c.type) {
                                    CANDIDATE_TYPE_LEARNED_DICTIONARY -> Phase1Diagnostics.PredSource.OLD_HISTORY
                                    CANDIDATE_TYPE_USER_DICTIONARY -> Phase1Diagnostics.PredSource.USER_DICT
                                    CANDIDATE_TYPE_NEXT_WORD -> Phase1Diagnostics.PredSource.NEXT_WORD
                                    else -> Phase1Diagnostics.PredSource.ENGINE
                                },
                                surface = c.string,
                                commitText = c.commitText,
                                visible = index < Phase1Diagnostics.PREDICTION_VISIBLE_SLOTS,
                            )
                        },
                )
            }
            necookeyShownForFeedback = ShownForLearningFeedback(
                input = insertString,
                primary = bar.primary?.string,
                topPredictions = bar.predictions.take(LEARNING_FEEDBACK_PREDICTION_SLOTS),
                nextWords = necookeyShownNextWords,
            )
            bar.primary?.let { adoptRerankBunsetsuPath(insertString, it) }
        }
        if (!suppressSuggestions) {
            updateSuggestionAdaptersOnMain(
                candidates = topRow,
                insertString = insertString,
                fullCandidates = topRow + bar.predictions,
                token = token,
            )
        }
        if (willApplyLive) {
            if (!shouldApplyCandidateResult(insertString, token)) return
            if (isChipBarTouched(insertString)) return
            applyFirstSuggestionOnMainIfCurrent(
                insertString = insertString,
                candidate = bar.primary,
            )
        }
    }

    /**
     * ちらつき対策: ラティスの 2 段バー [bar] を出さずに持ち、ライブ変換の 1 位も入力欄に書かずに門で待つ。
     * 並べ替えの最終結果が出たらそれだけを出す。並べ替えが変えなければ [releaseHeldRerankResult] がこれを 1 回出す。
     */
    private suspend fun holdNecookeyTwoRowBar(
        insertString: String,
        bar: TwoRowCandidateBar,
        token: CandidateRequestToken,
    ) {
        if (!shouldApplyCandidateResult(insertString, token)) return
        heldCandidateUi.hold(insertString) {
            publishNecookeyTwoRowBar(insertString, bar, necookeyRerankLatestToken ?: token, applyLiveConversion = false)
        }
        val primary = bar.primary ?: return
        withContext(Dispatchers.Main.immediate) {
            if (shouldApplyCandidateResult(insertString, token) && shouldStartLiveConversion(insertString) &&
                !hasConvertedKatakana && !isChipBarTouched(insertString)
            ) {
                armComposingGate(insertString, primary)
            }
        }
    }

    /** Main thread. Shows the bottom row only for the input it was built for. */
    private fun syncNecookeyPredictionRow(candidatesShown: Boolean) {
        val binding = mainLayoutBinding ?: return
        val row = binding.necookeyPredictionRow
        val adapter = necookeyPredictionAdapter ?: return
        // ちらつき対策: 次の読みの変換中（rowInput != 現在の入力）でも行を消さず、
        // 前の候補を出したまま最終結果で差し替える（消す→出すの繰り返しがチカチカになる）。
        val composingShow = candidatesShown &&
            necookeyPredictionRowInput.isNotEmpty() &&
            inputString.value.isNotEmpty() &&
            shouldUseNecookeyTwoRowBar()
        // 未入力時は下段に後続候補、上段は戻す／クリップボード等の空状態のまま。
        val successorShow = !composingShow &&
            inputString.value.isEmpty() &&
            stringInTail.get().isEmpty() &&
            zeroQuerySuccessorCandidates.isNotEmpty() &&
            currentInputModeForSession == InputMode.ModeJapanese &&
            !keyboardSymbolViewState.value.isShown &&
            !suppressSuggestions &&
            shouldUseNecookeyTwoRowBar()
        val show = composingShow || successorShow
        val rowCandidates = if (successorShow) {
            zeroQuerySuccessorCandidates
        } else {
            necookeyPredictionRowCandidates
        }
        // 変換中の古い候補は表示だけ残す。タップはクリック側で止める
        // （isEnabled を切り替えると見た目が毎打鍵で変わってちらつくため）。
        syncNecookeyChipStrip(binding, show)
        // 「かな」は変換中だけ。後続候補のときは上段右端を空状態のままにする。
        syncNecookeyKanaButton(binding, composingShow)
        if (!show) {
            if (row.visibility != View.GONE) row.visibility = View.GONE
            if (adapter.suggestions.isNotEmpty()) adapter.suggestions = emptyList()
            return
        }
        if (row.adapter !== adapter) {
            row.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
            row.itemAnimator = null
            row.isFocusable = false
            row.adapter = adapter
        }
        val colors = resolveCandidatePanelColors()
        adapter.setCandidateTextColor(colors.text)
        syncChipPredictionRowStyle(row, adapter, colors)
        val heightPx = applicationContext.dpToPx(NECOOKEY_PREDICTION_ROW_HEIGHT_DP)
        row.layoutParams?.let { params ->
            if (params.height != heightPx) {
                params.height = heightPx
                row.layoutParams = params
            }
        }
        if (adapter.suggestions != rowCandidates) {
            adapter.suggestions = rowCandidates
            row.scrollToPosition(0)
        }
        if (row.visibility != View.VISIBLE) row.visibility = View.VISIBLE
        // 修正コスト実測（数字のみ）: チップ選択中の下段が1画面に何件見えるか。
        // 順位罰の境（chip_cost_shadow の VISIBLE_RANK）を実測で決めるため。
        if (Phase1Diagnostics.enabled && chipBarState?.selected?.let { it >= 0 } == true &&
            necookeyPredictionRowCandidates.any { it.type == CANDIDATE_TYPE_CHIP_CANDIDATE }
        ) {
            val total = necookeyPredictionRowCandidates.size
            val inputAtSync = necookeyPredictionRowInput
            val selectedAtSync = chipBarState?.selected ?: -1
            row.post {
                val lm = row.layoutManager as? LinearLayoutManager ?: return@post
                if (lm.findFirstVisibleItemPosition() != 0) return@post
                val visible = lm.findLastVisibleItemPosition() + 1
                if (visible <= 0) return@post
                val key = "$inputAtSync|$selectedAtSync|$total|$visible"
                if (key == lastLowerVisibleKey) return@post
                lastLowerVisibleKey = key
                Phase1Diagnostics.recordLowerVisible(visible, total)
            }
        }
    }

    // ------------------------------------------------------------------------------------------
    // necookey 文節チップ候補欄（docs/CHIP_BAR.md「組み込み」）
    //
    // 2段候補バーの流れ（予測・変換・リランカー）はそのまま使い、上段の表示だけを [ChipStripView] に替える
    // （既存の候補 RecyclerView の上に重ね、下は透明にして隠す）。下段は予測、チップ選択中はそのチップの候補。
    // チップに触った後は入力欄を [ChipBarModel.composing] で上書きし（選択チップに色）、確定キーで
    // [ChipBarModel.commit] を学習付きで確定する。触っていなければ従来どおり（ライブ変換・確定）。
    // ------------------------------------------------------------------------------------------

    private fun isChipBarMode(): Boolean = shouldUseNecookeyTwoRowBar()

    /** チップに触った後か（触った後はライブ変換・リランカーの結果で入力欄を上書きしない）。 */
    private fun isChipBarTouched(insertString: String): Boolean {
        val state = chipBarState ?: return false
        return state.reading == insertString && ChipBarPresenter.isTouched(state)
    }

    private fun clearChipBarState() {
        chipBarState = null
        chipBarSegmentTarget = null
        chipBarUndo = null
        chipBarModel = null
        chipBarCarryFrom = null
        chipBarLowerRow = null
        chipBarPredictions = emptyList()
        s9Pins = emptyList()
    }

    /**
     * S9 の判定で自動で直した範囲（2026-12-30 ユーザー「直しても古典が引き継がず、打鍵ごとに直し直している」）。
     * [prefix] = 直したときの読みの先頭から範囲の終わりまで。今の読みがこれで始まる間は、打鍵ごとの新しい古典の
     * チップ列にも同じ直しを当てる（[applyS9Pins]）。S9 がはっきり古典の表記に戻したら外す（[scheduleS9Marks]）。
     */

    private var s9Pins: List<S9MarkController.Pin> = emptyList()

    /** stale時に救済した印（読み接頭辞 to 印）。次の公開で先頭部分に重ねる（2027-01-02監査J12）。 */
    private var s9CarriedMarks: Pair<String, List<AiMark>>? = null
    /** pin_apply_null の再数え防止（同じpin・同じ理由は1回だけ）。 */
    private val s9PinNullCounted = HashSet<String>()
    /** チップ編集後の再判定を同じ読み・表記で繰り返さないためのキー（監査G5）。 */
    private var s9TouchedScheduleKey: String? = null

    /** 利用者が戻した S9 の直し（読み to 表記）。このセッションの間は自動で直さない（印も付けない）。 */
    private val s9Rejected = LinkedHashSet<Pair<String, String>>()

    /**
     * チカチカ対策（2026-12-30、仕組↔仕組み）: 前の打鍵で出していたチップと同じ範囲（読みが変わっていない部分）が
     * 表記の揺れ（送り仮名・かな漢字の違い）だけで変わったら、前の表記のまま出す。
     */
    private fun stabilizeVariants(previous: ChipBarState?, input: String, state: ChipBarState): ChipBarState {
        if (previous == null || previous.reading == input) return state
        val stable = previous.reading.commonPrefixWith(input).length
        var changed = false
        val chips = state.chips.map { c ->
            if (c.end >= stable || c.origin != Chip.Origin.BUNSETSU || c.before != null) return@map c
            val old = previous.chips.firstOrNull { it.start == c.start && it.end == c.end } ?: return@map c
            if (old.output != c.output && AiMarks.isVariant(old.output, c.output)) {
                changed = true
                c.copy(output = old.output)
            } else {
                c
            }
        }
        return if (changed) state.copy(chips = chips) else state
    }

    /** 今の読み [input] で生きている直しを [state] に当てる（当たらない直しは残すだけ）。 */
    private fun applyS9Pins(input: String, state: ChipBarState, model: ChipBarModel): ChipBarState {
        // 利用者が選び直した・区切りを変えたチップに掛かる直しは外す（戻した直しを当て直さない）
        val userChips = state.chips.filter { it.origin == Chip.Origin.PICKED || it.origin == Chip.Origin.RESIZED }
            .map { it.start to it.end }
        val part = S9MarkController.partitionPins(s9Pins, input, userChips)
        val live = part.live
        if (live.size != s9Pins.size) {
            // 利用者が戻した（選び直した）直しは覚えて、同じ読み・表記では二度と自動で直さない
            s9Rejected += part.newlyRejected
            s9Pins = live
        }
        if (live.isEmpty()) return state
        var next = state
        for (pin in live) {
            val replaced = runCatching {
                model.aiReplaceSpan(next, AiMark(pin.start, pin.end, pin.surface))
            }.getOrNull()
            if (replaced == null) {
                // 理由別・再数えなし（監査N3/計測6）。既に当て済みは無害なので分ける。
                val hitChips = next.chips.filter { it.end > pin.start && it.start < pin.end }
                val reason = when {
                    hitChips.joinToString("") { it.output } == pin.surface -> "pin_null_already"
                    hitChips.any { it.origin == Chip.Origin.PICKED || it.origin == Chip.Origin.RESIZED } ->
                        "pin_null_user_chip"
                    else -> "pin_null_boundary"
                }
                if (s9PinNullCounted.size > 512) s9PinNullCounted.clear()
                if (s9PinNullCounted.add("${pin.prefix}:${pin.start}:${pin.end}:$reason")) {
                    Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_PIN_NULL)
                    Phase1Diagnostics.noteJudgeOutcome(reason)
                }
                continue
            }
            next = replaced.copy(selected = state.selected.takeIf { it < replaced.chips.size } ?: -1, expanded = state.expanded)
        }
        return next
    }

    /**
     * Main. 2段バーの公開に合わせてチップ状態を作る（同じ読みで触った後なら保つ。触っていなければリランカーの
     * 差し替えも含めて上段の 1 位から作り直す）。読みが変わる前にチップを変えていたら、変わらなかった先頭部分の
     * 編集を引き継ぐ（[ChipBarModel.carryOver]。再変換が要るときは裏で）。下段に出す候補を返す。
     */
    private fun updateChipBarForPublish(insertString: String, bar: TwoRowCandidateBar): List<Candidate> {
        chipBarPredictions = bar.predictions
        val current = chipBarState
        val keep = current != null && chipBarModel != null && current.reading == insertString &&
            ChipBarPresenter.isTouched(current)
        if (!keep) {
            val previous = current?.takeIf { it.reading != insertString && ChipBarPresenter.isEdited(it) }
                ?: chipBarCarryFrom?.takeIf { it.reading != insertString }
            val source = chipBarSource?.takeIf { it.input == insertString }
            val whole = ChipBarPresenter.wholeConversion(
                reading = insertString,
                primary = bar.primary,
                conversion = source?.conversion ?: bar.topRow,
                segmentsByString = source?.segmentsByString.orEmpty(),
                splitPatternByCandidateString = source?.splitPatternByCandidateString.orEmpty(),
                fallback = bar.fallback,
            )
            chipBarEditorLeftContext = source?.editorLeftContext.orEmpty()
            val engine = ChipConverter { reading, context -> chipEngineConvert(reading, context) }
            val model = ChipBarModel(
                MemoChipConverter(SeededChipConverter(whole, engine)),
                exactWords = ::chipExactWords,
            )
            val fresh = model.initial(insertString)
            val carried = previous?.let { model.carryOver(it, fresh, reconvert = false) }
            val unpinned = carried ?: fresh
            // S9 の直しを打鍵ごとに引き継ぐ（新しい古典のチップ列に同じ直しを当てる）
            var state = stabilizeVariants(current, insertString, applyS9Pins(insertString, unpinned, model))
            // stale救済した印を先頭部分に重ねる（末尾に触れる印は救済対象外。次の判定で上書きされる）
            s9CarriedMarks?.let { (prefix, carried) ->
                if (insertString.startsWith(prefix) && insertString.length > prefix.length) {
                    val live = carried.filter { d ->
                        d.end < prefix.length &&
                            state.aiMarks.none { it.start == d.start && it.end == d.end } &&
                            !S9MarkController.isRejected(insertString, d, s9Rejected)
                    }
                    if (live.isNotEmpty()) {
                        state = state.copy(aiMarks = state.aiMarks + live)
                        Phase1Diagnostics.noteJudgeOutcome("stale_marks_rescued", live.size)
                    }
                } else if (!insertString.startsWith(prefix)) {
                    s9CarriedMarks = null
                }
            }
            chipBarModel = model
            chipBarState = state
            chipBarLowerRow = model.lowerRow(state)
            chipBarCarryFrom = if (carried == null) previous else null
            if (carried != null || state !== unpinned) {
                applyChipComposingText(state)
            }
            if (carried == null && previous != null) {
                carryChipEditsInBackground(insertString, previous, fresh, model)
            }
        }
        val state = chipBarState ?: return bar.predictions
        val row = chipBarLowerRow ?: return bar.predictions
        if (!keep) {
            scheduleS9Marks(insertString, bar.primary)
        } else {
            // チップ編集後も表示表記に対して再判定する（監査G5）。同じ読み・表記では1回だけ。
            val key = insertString + "\u0000" + state.text
            if (key != s9TouchedScheduleKey) {
                s9TouchedScheduleKey = key
                Phase1Diagnostics.noteJudgeOutcome("gate_touched_reschedule")
                scheduleS9Marks(insertString, bar.primary)
            }
        }
        return ChipBarPresenter.lowerRow(
            state, row, bar.predictions, undo = chipBarUndoAvailable(state), addWord = chipAddWordAvailable(),
        )
    }

    /**
     * チップの範囲の再変換（裏のスレッドで呼ばれる。待つ）。実エンジンの文節分離変換（表示用の逐次状態は使わない）に、
     * リランカーがあれば左文脈（入力欄の左＋左側チップの表記）で 1 位を差し替える。
     */
    private fun chipEngineConvert(reading: String, context: ChipContext): ChipConversion {
        val session = kanaKanjiConversionSession ?: return ChipConversion.unconverted(reading)
        val request = lastKanaKanjiQueryRequest?.copy(input = reading)
            ?: return ChipConversion.unconverted(reading)
        return try {
            runBlocking {
                val pool = session.queryRerankPool(request, CHIP_RECONVERT_N_BEST)
                var candidates = ExactInputCandidatePromotionPolicy.promote(
                    input = reading,
                    candidates = pool.candidates,
                )
                val reranker = if (necookeyRerankEnabled()) sumireLmReranker else null
                if (reranker != null) ensureRerankTablesLoaded()
                if (reranker != null && reading.length >= 2 && reading.isAllHiraganaWithSymbols() &&
                    currentInputType !in passwordTypes
                ) {
                    val left = (chipBarEditorLeftContext + context.leftText)
                        .takeLast(necookeyCandidateBarConfig.maxLeftContextChars)
                    SumireLmGate.rerank(
                        reranker = reranker,
                        input = reading,
                        leftContext = left,
                        candidates = candidates,
                        segmentsOf = { c ->
                            c.conversionSegments.ifEmpty { pool.candidateSegmentsByString[c.string].orEmpty() }
                        },
                        isContextWord = contextWordPredicate(),
                    )?.let { candidates = promoteRerankedCandidate(candidates, it.top, reading) }
                }
                ChipConversion.fromEngine(
                    reading = reading,
                    candidates = candidates,
                    segmentsByString = pool.candidateSegmentsByString,
                    splitPatternByCandidateString = pool.bunsetsuResult?.splitPatternByCandidateString.orEmpty(),
                    primarySplits = pool.bunsetsuResult?.primarySplitPositions.orEmpty(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "chip reconversion failed: %s", reading)
            ChipConversion.unconverted(reading)
        }
    }

    /** 読み → (ユーザー辞書・学習の版, 辞書の語)。チップの読みの完全一致の辞書引き（[chipExactWords]）のキャッシュ。 */
    private val chipExactWordsCache = object : LinkedHashMap<String, Pair<Long, List<String>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<String>>>?): Boolean =
            size > CHIP_EXACT_WORDS_CACHE
    }

    private fun chipExactWordsRevision(): Long =
        userDictionaryRepository.conversionRevision * 31 + (learnRepository.conversionRevision)

    /**
     * チップの読みとちょうど同じ読みの辞書の語（システム辞書・補い・ユーザー辞書・学習、単語コスト順。docs/CHIP_BAR.md
     * 「2026-12-14 辞書の全部・＋辞書に登録」）。裏のスレッド（チップ操作）で引く。メインスレッドからはキャッシュだけ（無ければ空）。
     */
    private fun chipExactWords(reading: String): List<String> {
        if (reading.isEmpty() || currentInputType in passwordTypes) return emptyList()
        val revision = chipExactWordsRevision()
        synchronized(chipExactWordsCache) {
            chipExactWordsCache[reading]?.takeIf { it.first == revision }?.let { return it.second }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return emptyList()
        val session = kanaKanjiConversionSession ?: return emptyList()
        val request = lastKanaKanjiQueryRequest?.copy(input = reading) ?: return emptyList()
        val words = try {
            runBlocking { session.exactReadingSurfaces(request) }.map { it.first }.take(CHIP_EXACT_WORDS_MAX)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "chip exact-reading lookup failed: %s", reading)
            return emptyList()
        }
        synchronized(chipExactWordsCache) { chipExactWordsCache[reading] = revision to words }
        return words
    }

    private fun chipAddWordAvailable(): Boolean =
        dictionaryInputEditor == null && currentInputType !in passwordTypes

    private var chipAddWordPopup: PopupWindow? = null
    private var chipAddWordEditors: Set<EditText> = emptySet()

    /** 「＋辞書に登録」を開く前の入力中の状態（閉じたらアプリの入力欄にそのまま戻す）。 */
    private class ChipAddWordSnapshot(
        val input: String,
        val state: ChipBarState,
        val model: ChipBarModel,
        val source: ChipBarSource?,
        val editorLeftContext: String,
        val predictions: List<Candidate>,
        val connection: InputConnection,
        val chipReading: String,
    )

    private var chipAddWordSnapshot: ChipAddWordSnapshot? = null

    /**
     * 選択チップの下段の先頭「＋辞書に登録」: 読み（チップの読み、変えられる）と単語（空・入力先）のポップアップ。
     * NG ワード登録と同じ作り（[ImeLocalTextInputEditText] に IME 自身の入力を向ける [switchDictionaryInputTarget]）。
     * ただしアプリ側の変換中の文字は確定せずに残し、閉じたら読み・チップ・選択を戻す。保存したらユーザー辞書に足して
     * チップの候補を引き直し、読みがチップと同じならその語をチップに選ぶ。
     */
    private fun showChipAddWordPopup(chipReading: String) {
        val input = inputString.value
        // 候補欄を展開したままだとポップアップで打てなくなる（実機報告）。
        // 展開を閉じてから開き、戻す状態も閉じた形にする。
        val state = (chipBarState ?: return).copy(expanded = -1)
        chipBarState = state
        val model = chipBarModel ?: return
        if (input.isEmpty() || state.reading != input || stringInTail.get().isNotEmpty() ||
            dictionaryInputEditor != null || chipReading.isEmpty()
        ) return
        val appConnection = super.getCurrentInputConnection() ?: return
        val request = beginKeyboardPopupRequest() ?: return
        val mainView = request.mainView
        val anchor = resolveShowListPopupAnchor(mainView) ?: return
        val popupView = LayoutInflater.from(mainView.root.context).inflate(
            R.layout.popup_chip_add_word, mainView.root, false,
        )
        val yomi = popupView.findViewById<ImeLocalTextInputEditText>(R.id.edit_text_chip_add_word_yomi)
        val tango = popupView.findViewById<ImeLocalTextInputEditText>(R.id.edit_text_chip_add_word_tango)
        yomi.setText(chipReading)
        val editors = setOf<EditText>(yomi, tango)
        for (editor in listOf(yomi, tango)) {
            editor.showSoftInputOnFocus = false
            editor.onSelectionChangedListener = ::onDictionaryEditorSelectionChanged
            editor.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN && editor in chipAddWordEditors &&
                    chipAddWordPopup?.isShowing == true && dictionaryInputEditor !== editor) {
                    switchDictionaryInputTarget(editor)
                }
                false
            }
            editor.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
                if (focused && editor in chipAddWordEditors && chipAddWordPopup?.isShowing == true &&
                    dictionaryInputEditor !== editor) switchDictionaryInputTarget(editor)
            }
        }
        val available = Rect().also(anchor::getWindowVisibleDisplayFrame)
        val keyboardLocation = IntArray(2)
        (requireActiveKeyboardSurface()?.rootView ?: mainView.root).getLocationOnScreen(keyboardLocation)
        available.bottom = minOf(available.bottom, keyboardLocation[1])
        val margin = (12 * resources.displayMetrics.density).toInt()
        available.inset(margin, margin)
        if (available.width() <= 0 || available.height() < margin * 4) {
            showToastMessage(getString(R.string.ime_popup_unavailable))
            return
        }
        val formWidth = minOf((320 * resources.displayMetrics.density).toInt(), available.width())
        popupView.measure(
            View.MeasureSpec.makeMeasureSpec(formWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(available.height(), View.MeasureSpec.AT_MOST),
        )
        val popup = PopupWindow(popupView, formWidth, popupView.measuredHeight, false).apply {
            setBackgroundDrawable(popupView.background)
            isOutsideTouchable = false
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setIsLaidOutInScreen(true)
        }
        chipAddWordPopup = popup
        chipAddWordEditors = editors
        var saved: Pair<String, String>? = null
        popupView.findViewById<View>(R.id.button_chip_add_word_cancel).setOnClickListener { popup.dismiss() }
        popupView.findViewById<View>(R.id.button_chip_add_word_save).setOnClickListener {
            if (chipAddWordPopup !== popup) return@setOnClickListener
            finishComposingText() // ポップアップの欄の変換中の文字を確定（入力先はポップアップ）
            val reading = yomi.text.toString().trim()
            val word = tango.text.toString().trim()
            if (reading.isEmpty() || word.isEmpty()) {
                showToastMessage(getString(R.string.enter_word_and_yomi_string))
                return@setOnClickListener
            }
            saved = reading to word
            popup.dismiss()
        }
        var x = available.left + (available.width() - formWidth) / 2
        var y = available.top + (available.height() - popupView.measuredHeight) / 2
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val screen = IntArray(2).also(anchor::getLocationOnScreen)
            val inWindow = IntArray(2).also(anchor::getLocationInWindow)
            x -= screen[0] - inWindow[0]
            y -= screen[1] - inWindow[1]
        }
        val shown = showKeyboardSelectionPopup(
            popup, anchor, Gravity.TOP or Gravity.LEFT, y, "chip add word", x = x,
            onDismiss = {
                if (chipAddWordPopup === popup) {
                    chipAddWordPopup = null
                    chipAddWordEditors = emptySet()
                    if (dictionaryInputEditor in editors) switchDictionaryInputTarget(null)
                    chipAddWordSnapshot?.let { snap ->
                        chipAddWordSnapshot = null
                        restoreChipBarAfterAddWord(snap, saved)
                    }
                }
            },
        )
        if (shown) {
            chipAddWordSnapshot = ChipAddWordSnapshot(
                input = input,
                state = state,
                model = model,
                source = chipBarSource,
                editorLeftContext = chipBarEditorLeftContext,
                predictions = chipBarPredictions,
                connection = appConnection,
                chipReading = chipReading,
            )
            tango.requestFocus()
            switchDictionaryInputTarget(tango, keepAppComposition = true)
        } else {
            showToastMessage(getString(R.string.ime_popup_unavailable))
        }
    }

    /**
     * Main. 「＋辞書に登録」を閉じた後: 入力先がアプリに戻っていれば、開く前の読み・チップ・選択を戻して入力欄に描き直す。
     * [saved] = (読み, 単語) ならユーザー辞書に足し（既にあれば足さない）、チップの候補を引き直す（読みがチップと同じなら
     * その語をチップに選ぶ）。アプリが替わった・キーボードが閉じたなら戻さず、残っていた変換中の文字を確定するだけ。
     */
    private fun restoreChipBarAfterAddWord(snap: ChipAddWordSnapshot, saved: Pair<String, String>?) {
        val connection = super.getCurrentInputConnection()
        val restorable = dictionaryInputConnection == null && connection === snap.connection && isInputViewShown &&
            inputString.value.isEmpty() && stringInTail.get().isEmpty()
        if (!restorable) {
            // 入力中の文字列が残っているときに確定すると、登録した語が
            // 既存の入力の後ろに付いてしまう（実機報告）。確定しない。
            if (inputString.value.isEmpty()) snap.connection.finishComposingText()
            saved?.let { (reading, word) -> ioScope.launch { addChipUserWord(reading, word) } }
            return
        }
        chipBarSource = snap.source
        chipBarEditorLeftContext = snap.editorLeftContext
        chipBarPredictions = snap.predictions
        chipBarModel = snap.model
        chipBarState = snap.state
        chipBarUndo = null
        chipBarCarryFrom = null
        chipBarLowerRow = null
        _inputString.update { snap.input }
        applyChipComposingText(snap.state)
        scope.launch {
            val word = saved?.let { (reading, w) ->
                withContext(Dispatchers.IO) { addChipUserWord(reading, w) }
                w.takeIf { reading == snap.chipReading }
            }
            if (inputString.value != snap.input) return@launch
            // 候補を引き直す（辞書引きのキャッシュは版で外れる）。同じ読みで登録したらその語をチップに選ぶ
            runChipBarOp(recordUndo = false) { m, s ->
                // pickCandidate は設定で選択を進めることがあるので、登録したチップの選択のまま
                val picked = if (word != null) m.pickCandidate(s, word)?.copy(selected = s.selected) else null
                picked ?: s
            }
        }
    }

    /** ユーザー辞書に 1 語足す（設定の単語登録と同じ既定: 名詞・4000）。既にあれば足さない。IO スレッド。 */
    private suspend fun addChipUserWord(reading: String, word: String) {
        try {
            if (userDictionaryRepository.searchByReadingExactMatchSuspend(reading).any { it.word == word }) {
                showToastMessage(getString(R.string.chip_add_word_already_registered))
                return
            }
            val posList = resources.getStringArray(com.kazumaproject.core.R.array.parts_of_speech).toList()
            val posIndex = posList.indexOf("名詞").takeIf { it != -1 } ?: 0
            userDictionaryRepository.insert(UserWord(word = word, reading = reading, posIndex = posIndex, posScore = 4000))
            showToastMessage("「$word${getString(R.string.is_registered_string)}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "chip add word failed")
        }
    }

    private val chipStripListener = object : ChipStripView.Listener {
        // AI の印のチップ（選んでいないとき）のタップ = S9 の表記を受け入れて選ぶ（2026-12-15）。それ以外は選択 / 選択解除。
        override fun onChipTap(index: Int) {
            // 表記変更の打ち直しをキー修正教師にしない。
            getActiveKeyboardSurface()?.customLayout?.notifyInterveningOperation()
            // チップ手数（診断、数字のみ）: 印チップのタップで S9 表記を受け入れる形か。
            chipBarState?.let { st ->
                val chip = st.chips.getOrNull(index)
                if (chip != null && st.selected != index && st.expanded < 0 &&
                    AiMarks.chipSurface(st, chip)?.let { it != chip.output } == true
                ) {
                    Phase1Diagnostics.noteChipEffortMarkTap(index)
                }
            }
            runChipBarOp(
                correctionAction = Phase1Diagnostics.CorrectionAction.CHIP_SELECT,
            ) { m, s ->
                if (s.selected != index && s.expanded < 0) m.aiAccept(s, index) ?: m.tap(s, index) else m.tap(s, index)
            }
        }
        // チップの間のタップ = くっつけて再変換・選択（docs/CHIP_BAR.md「2026-11-04 くっつけるの復活」）
        override fun onJoin(index: Int) {
            getActiveKeyboardSurface()?.customLayout?.notifyInterveningOperation()
            runChipBarOp(correctionAction = Phase1Diagnostics.CorrectionAction.BOUNDARY) { m, s -> m.join(s, index) }
        }
        override fun onConfirm() {
            getActiveKeyboardSurface()?.customLayout?.notifyInterveningOperation()
            confirmChipBar()
        }
        // 区切り編集モード（長押しで入る。docs/CHIP_BAR.md「2026-11-02 区切り編集モード」）: タップごとに区切りをまとめて反映する。
        // 続けてタップしたときは最後の区切りだけを再変換する（並んだ古い操作は今の目標と同じなので何もしない）。
        override fun onSegmentation(reading: String, boundaries: Set<Int>, select: Int?) {
            getActiveKeyboardSurface()?.customLayout?.notifyInterveningOperation()
            chipBarSegmentTarget = Triple(reading, boundaries, select)
            runChipBarOp(correctionAction = Phase1Diagnostics.CorrectionAction.BOUNDARY) { m, s ->
                val (r, b, sel) = chipBarSegmentTarget ?: return@runChipBarOp null
                if (s.reading != r) return@runChipBarOp null
                m.applySegmentation(s, b, sel)
            }
        }
    }

    /**
     * チップ列の確定ボタン: いま入力欄に見えている変換（チップ列の表示 = [ChipBarModel.composing]）をそのまま確定する。
     * 触っていなくても（候補を選ばなくても）チップの表記で確定し、学習・負のフィードバックは確定キーと同じ
     * [commitChipBar] の経路を通す。この読みのチップ状態が無い（チップ方式が外れた等）ときは確定キーと同じ。
     * 先に出したチップ操作（候補の差し替え・再変換）が終わってから確定する（同じ Mutex に並ぶ）。
     */
    private fun confirmChipBar() {
        scope.launch {
            chipBarOpMutex.withLock { }
            val input = inputString.value
            val binding = mainLayoutBinding ?: return@launch
            if (input.isEmpty()) return@launch
            if (commitChipBar(input, requireTouched = false)) {
                setCursorLeftAfterCommitPair(input)
                return@launch
            }
            handleNonEmptyInputEnterKey(suggestionAdapter?.suggestions ?: emptyList(), binding, input)
        }
    }

    /** 引き継ぎに再変換が要るとき（残りの先頭が 1 位経路の語の頭でない）。[fresh] のままなら差し替える。 */
    /** S9 の判定（古典の文の誤りだけを見て直す）。既定オン。 */
    private val PREF_S9_JUDGE = "necookey_s9_judge"

    private var chipCarryJob: Job? = null

    private fun carryChipEditsInBackground(
        input: String,
        previous: ChipBarState,
        fresh: ChipBarState,
        model: ChipBarModel,
    ) {
        // 2026-12-29 実機「候補を選んだまま打ち続けると重くなる・固まる」: 打鍵ごとにこの再変換を積み上げ、
        // 各々が Default の糸で runBlocking（変換セッションの Mutex 待ち）していた。Default の糸を食い尽くすと
        // 本体の変換も進まなくなる。前の分は取り消し、待つ処理は IO の糸で回す。
        chipCarryJob?.cancel()
        chipCarryJob = scope.launch {
            chipBarOpMutex.withLock {
                if (chipBarState !== fresh || chipBarModel !== model || inputString.value != input) return@withLock
                val carried = withContext(Dispatchers.IO) {
                    try {
                        model.carryOver(previous, fresh)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "chip carry-over failed")
                        null
                    }
                } ?: return@withLock
                if (chipBarState !== fresh || chipBarModel !== model || inputString.value != input) return@withLock
                chipBarCarryFrom = null
                applyChipBarState(input, carried, model.lowerRow(carried))
            }
        }
    }

    /**
     * スペースキー（チップ方式のとき）: 旧文節変換に入らず、先頭のチップを選ぶ／次のチップへ進む（[ChipBarModel.spaceNext]）。
     * チップ方式でない・末尾あり・変換中なら false（従来の処理）。この読みのチップがまだ無ければ少し待ち、
     * 間に合わなければ従来のスペース変換にする。
     */
    private fun handleChipBarSpace(insertString: String, mainView: MainLayoutBinding): Boolean {
        if (insertString.isEmpty() || !isChipBarMode() || currentInputModeForSession != InputMode.ModeJapanese) {
            return false
        }
        mainView.necookeyChipStrip.cancelHold() // 長押しの区切りポップアップ中なら閉じる（何も変えない）
        runChipBarOp(
            waitForStateMs = CHIP_SPACE_WAIT_MS,
            correctionAction = Phase1Diagnostics.CorrectionAction.CHIP_SELECT,
            onTimeout = {
            val suggestions = suggestionAdapter?.suggestions ?: emptyList()
            if (inputString.value == insertString && suggestions.isNotEmpty()) {
                handleJapaneseModeSpaceKeyWithBunsetsu(mainView, suggestions, insertString)
            }
            },
        ) { m, s -> m.spaceNext(s) }
        return true
    }

    /**
     * チップ操作を 1 つずつ（再変換は裏で）。終わったときに読みかチップ状態が変わっていたら捨てる。
     * [waitForStateMs] > 0 なら、今の読みのチップ状態ができるまでその時間だけ待つ（間に合わなければ [onTimeout]）。
     */
    private fun runChipBarOp(
        waitForStateMs: Long = 0L,
        onTimeout: () -> Unit = {},
        recordUndo: Boolean = true,
        correctionAction: Phase1Diagnostics.CorrectionAction? = null,
        op: (ChipBarModel, ChipBarState) -> ChipBarState?,
    ) {
        val input = inputString.value
        if (input.isEmpty()) return
        // 修正コスト実測: タップ時点を数える（再変換完了時刻ではない）。
        if (correctionAction != null) {
            Phase1Diagnostics.noteCorrectionAction(
                input, correctionAction, System.currentTimeMillis(),
            )
        }
        scope.launch {
            if (waitForStateMs > 0L) {
                val ready = withTimeoutOrNull(waitForStateMs) {
                    while (chipBarState?.reading != input || chipBarModel == null) delay(CHIP_STATE_POLL_MS)
                    true
                }
                if (ready == null) {
                    if (inputString.value == input) onTimeout()
                    return@launch
                }
            }
            chipBarOpMutex.withLock {
                val model = chipBarModel ?: return@withLock
                val state = chipBarState?.takeIf { it.reading == input && inputString.value == input }
                    ?: return@withLock
                val result = withContext(Dispatchers.IO) {
                    try {
                        val next = op(model, state) ?: return@withContext null
                        next to model.lowerRow(next)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Timber.w(e, "chip bar operation failed")
                        null
                    }
                } ?: return@withLock
                if (chipBarState !== state || chipBarModel !== model || inputString.value != input) return@withLock
                val next = result.first
                // 区切りが変わったら「戻す」（戻した操作自体は記録しない）
                if (!recordUndo) {
                    chipBarUndo = null
                } else if (next.boundaries != state.boundaries) {
                    chipBarUndo = next to state
                }
                applyChipBarState(input, next, result.second)
            }
        }
    }

    private fun chipBarUndoAvailable(state: ChipBarState): Boolean = chipBarUndo?.first === state

    // ---- AI（S9）の印（2026-12-15、converter/candidatebar/AiMarks.kt・nk-dia/h1215/S9MARK_APP.md） ----

    private var s9MarkJob: Job? = null

    /** 実行中の S9 判定の読みと、実行中に来た次の読み（最新だけ残す）。 */
    private var s9MarkJobInput: String? = null
    private var s9PendingInput: String? = null
    private var s9PendingPrimary: Candidate? = null

    private fun cancelS9Marks() {
        s9MarkJob?.cancel()
        s9MarkJob = null
        s9MarkJobInput = null
        s9PendingInput = null
        s9PendingPrimary = null
    }

    /**
     * 停止時pool拡大の再変換（影、2026-12-27、既定オフ）。
     * 打鍵中は pool50、止まったら [SumireLmGate.pausePoolSize] まで広げて
     * 再変換し、1位が替わるかを記録するだけ。表示・確定・チップは変えない
     * （ちらつき評価と実機遅延確認の後で表示への反映を判断する）。
     * チップに触った後・学習/ユーザー辞書が先頭のときは回さない。
     */
    private suspend fun pausePoolShadow(input: String, left: String, classicalTop: String) {
        if (!SumireLmGate.pauseShadowEnabled) return
        if (SumireLmGate.pausePoolSize <= SumireLmGate.poolSize) return
        if (isChipBarTouched(input)) return
        val session = kanaKanjiConversionSession ?: return
        val request = lastKanaKanjiQueryRequest?.copy(input = input) ?: return
        val reranker = sumireLmRerankerOrNull() ?: return
        val pauseT0 = System.nanoTime()
        val decision = withContext(Dispatchers.Default) {
            val pool = try {
                session.queryRerankPool(request, SumireLmGate.pausePoolSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "pause-pool: rerank pool failed")
                null
            } ?: return@withContext null
            SumireLmGate.rerank(
                reranker = reranker,
                input = input,
                leftContext = left.takeLast(necookeyCandidateBarConfig.maxLeftContextChars),
                candidates = pool.candidates,
                segmentsOf = { c ->
                    c.conversionSegments.ifEmpty { pool.candidateSegmentsByString[c.string].orEmpty() }
                },
                isContextWord = contextWordPredicate(),
                poolLimit = SumireLmGate.pausePoolSize,
            )
        }
        if (inputString.value != input) return
        // decision=null は学習・ユーザー辞書が先頭で守った文。遅延だけは数える
        // （守る文が診断の分母から消えると known/protected が読めない）。
        Phase1Diagnostics.recordPause(
            (System.nanoTime() - pauseT0) / 1_000_000,
            topChanged = decision != null && decision.top.string != classicalTop,
        )
        if (decision == null) return
        SumireLmGate.pauseShadowSink?.invoke(input, classicalTop, decision.top.string)
        Timber.d(
            "pause-pool shadow: input=[%s] pool50=[%s] pool%d=[%s]",
            input, classicalTop, SumireLmGate.pausePoolSize, decision.top.string,
        )
    }

    /**
     * 表記同調の影評価（2026-12-27、既定オフ）。
     * 構造化画面の相手/入力欄テキストにある表記ゆれへ、古典区間列を
     * 意味束ね規則（[NotationLayer.alignToPartner]）で寄せた結果を記録するだけ。
     * 表示・確定は変えない。相手/自分が推定できない画面では材料が無く無変更。
     */
    private fun notationShadow(input: String, words: List<ChipWord>) {
        if (!NotationLayer.shadowEnabled || !screenContextAllowed()) return
        val snapshots = ScreenContextStore.structuredScreen(
            screenContextPackage(), System.currentTimeMillis(),
        )
        val partnerTexts = snapshots
            .filter { (it.side == ScreenSide.PARTNER && it.sideConfidence >= 0.65) || it.role == ScreenRole.EDITOR }
            .map { it.text }
        if (partnerTexts.isEmpty()) return
        val classical = words.joinToString("") { it.output }
        val aligned = NotationLayer.alignToPartner(
            reading = input,
            words = words,
            records = SumireLmGate.segmentRecordsFor(input),
            partnerTexts = partnerTexts,
            explicitPairs = UserHistoryStage.explicitNotationPairs(),
        )
        if (aligned != classical) {
            NotationLayer.shadowSink?.invoke(input, classical, aligned)
            Timber.d("notation shadow: input=[%s] classical=[%s] aligned=[%s]", input, classical, aligned)
        }
    }

    private var adaptiveKeyShapeLoaded = false
    private var adaptiveKeyShapeProfileStamp = 0L

    /**
     * キー判定の適応（既定オフ）の設定反映とプロファイル読み込み。
     * SHADOW は判定を変えず集計だけ、STEALTH は見た目を変えず判定だけ適応。
     * 学習結果はセッション境界で反映し、パラメータだけをファイルへ保存する。
     */
    private fun refreshAdaptiveKeyShape() {
        runCatching {
            val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            val stealth = prefs.getBoolean("necookey_adaptive_key_shape_stealth", false)
            val shadow = prefs.getBoolean("necookey_adaptive_key_shape_shadow", false)
            val aks = com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape
            aks.mode = when {
                stealth -> com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Mode.STEALTH
                shadow -> com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Mode.SHADOW
                else -> com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Mode.OFF
            }
            aks.onlineLearning =
                prefs.getBoolean("necookey_adaptive_key_shape_learning", false)
            aks.visualMorph =
                prefs.getBoolean("necookey_adaptive_key_shape_visual", false)
            val profileFile = File(filesDir, "adaptive_key_shape_profile.txt")
            if (!adaptiveKeyShapeLoaded) {
                adaptiveKeyShapeLoaded = true
                if (profileFile.isFile) {
                    aks.deserialize(profileFile.readText())
                    adaptiveKeyShapeProfileStamp = profileFile.lastModified()
                }
            } else if (!profileFile.isFile && adaptiveKeyShapeProfileStamp != 0L) {
                // 設定画面でリセットされた（ファイル消失）。古い学習を書き戻さない。
                aks.reset()
                adaptiveKeyShapeProfileStamp = 0L
            } else if (profileFile.isFile &&
                profileFile.lastModified() != adaptiveKeyShapeProfileStamp
            ) {
                // セットアップ／リセットなど外部で書き換わったプロファイルを取り込む。
                aks.deserialize(profileFile.readText())
                adaptiveKeyShapeProfileStamp = profileFile.lastModified()
            }
            if (aks.mode != com.kazumaproject.custom_keyboard.view.AdaptiveKeyShape.Mode.OFF ||
                aks.onlineLearning || aks.visualMorph
            ) {
                aks.applyPending()
                profileFile.writeText(aks.serialize() + "\n")
                adaptiveKeyShapeProfileStamp = profileFile.lastModified()
                val dir = getExternalFilesDir(null) ?: filesDir
                File(dir, "adaptive_key_shape.txt").writeText(aks.summary() + "\n")
            }
        }
    }

    /** 表記好み学習の設定（既定オフ）を UserHistory へ反映する。 */
    private fun refreshNotationPreference() {
        UserHistoryStage.notationPreferenceEnabled = runCatching {
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
                .getBoolean("necookey_notation_preference", false)
        }.getOrDefault(false)
    }

    /**
     * 第1期実機確認ログの保存（数字のみ）。外部ファイル領域
     * Android/data/io.github.aaaaaisss.necookey/files/phase1_diagnostics.txt
     * に最新スナップショットを上書きし、ファイルマネージャーや設定画面の
     * 「実機確認ログを見る・コピー」から取り出して貼れる形にする。
     * 画面文・読み・表記は保存しない。外部領域が取れない端末では内部 files/。
     */
    private fun writePhase1DiagnosticsFile() {
        if (!Phase1Diagnostics.enabled) return
        runCatching {
            val dir = getExternalFilesDir(null) ?: filesDir
            Phase1Diagnostics.writeTo(File(dir, Phase1Diagnostics.FILE_NAME))
            // 打鍵証拠と変換ミスログ型の集計も同じ場所へ（数字・型のみ、原文なし）。
            File(dir, "keystroke_evidence.txt").writeText(
                com.kazumaproject.custom_keyboard.view.KeystrokeEvidenceRecorder.summary() + "\n"
            )
            val entries = CorrectionLog.read(File(filesDir, CorrectionLog.FILE_NAME))
            CorrectionTypeStats.writeTo(File(dir, CorrectionTypeStats.FILE_NAME), entries)
            // 学習ループの集計（件数だけ）: 表記好みの明示対と設定状態。
            File(dir, "learning_loop_stats.txt").writeText(
                "learning loop stats (counts only)\n" +
                    "notation_preference_enabled=${UserHistoryStage.notationPreferenceEnabled}\n" +
                    "explicit_notation_pairs=${UserHistoryStage.explicitNotationPairs().size}\n"
            )
        }
    }

    /**
     * 第1期実機確認（既定オフ）の有効化を読み直す。オンのときだけ影計算と集計を
     * 有効化する。表示・確定・印は変えない。画面文・読み・表記は集計に残さない。
     */
    private fun refreshPhase1DiagnosticsEnabled(): Boolean {
        val phase1 = runCatching {
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
                .getBoolean(Phase1Diagnostics.PREF_KEY, false)
        }.getOrDefault(false)
        Phase1Diagnostics.enabled = phase1
        com.kazumaproject.custom_keyboard.view.KeystrokeEvidenceRecorder.enabled = phase1
        if (phase1) {
            S9Discriminator.shadowEnabled = true
            // 影計測（リランカー棚卸し）: 段ごとの1位を診断へ。表示・順位は変えない。
            SumireLmGate.stageSinkWithInput = { reading, stages, latticePool, finalPool, sumirelmPool ->
                Phase1Diagnostics.noteShadowStages(
                    reading, stages, latticePool, finalPool, sumirelmPool,
                )
            }
            SumireLmGate.pauseShadowEnabled = true
            if (SumireLmGate.pausePoolSize <= SumireLmGate.poolSize) SumireLmGate.pausePoolSize = 200
            NotationLayer.shadowEnabled = true
        } else {
            // 2026-12-29: 一度オンにすると影計算（停止時 pool200 の再変換など）がオフにしても止まらなかった。
            S9Discriminator.shadowEnabled = false
            SumireLmGate.stageSinkWithInput = null
            SumireLmGate.pauseShadowEnabled = false
            NotationLayer.shadowEnabled = false
        }
        return phase1
    }

    /**
     * Hark案B影評価（既定オフ）: 読みが変わるたびに時刻と位置だけ記録する
     * （[Phase1Diagnostics.noteReadingForPauseBoundary]）。既存の打鍵証拠記録は
     * 時刻・読み位置を持たないため境界と照合できず、ここで取る。
     * パスワード欄・非日本語入力・辞書ポップアップ内では記録自体を止める。
     * 既定オフの間は文頭（1文字目）でだけ設定を読み直し、打鍵ごとに読まない。
     * これが無いと、プロセス起動後の最初の文は有効化前に打ち終わってしまう。
     */
    private fun notePauseBoundaryReading(reading: String) {
        if (!Phase1Diagnostics.enabled) {
            if (reading.length != 1 || !refreshPhase1DiagnosticsEnabled()) return
        }
        if (currentInputModeForSession != InputMode.ModeJapanese ||
            currentInputType in passwordTypes || dictionaryInputConnection != null
        ) {
            Phase1Diagnostics.clearPauseBoundaryRun()
            return
        }
        Phase1Diagnostics.noteReadingForPauseBoundary(reading, SystemClock.uptimeMillis())
    }

    /** 候補の変換区間が読み全体を覆うときだけ内側境界を返す。覆わなければ null（境界不明）。 */
    private fun pauseBoundaryBoundariesOf(candidate: Candidate, readingLength: Int): Set<Int>? {
        val segments = candidate.conversionSegments.sortedBy { it.inputStart }
        val covers = segments.isNotEmpty() && segments.first().inputStart == 0 &&
            segments.last().inputEnd == readingLength &&
            segments.zipWithNext().all { (a, b) -> a.inputEnd == b.inputStart }
        if (!covers) return null
        return segments.map { it.inputEnd }.filter { it in 1 until readingLength }.toSet()
    }

    /**
     * Main. 打つ手が [S9_MARK_PAUSE_MS] 止まったら裏で S9 の 1 位を出し、古典の 1 位と違う範囲に印を付ける（表記・確定は変えない）。
     * 次の打鍵（読みが変わる）で取り消す。かな [AiMarks.MIN_READING_KANA] 字未満・かな以外の混じる読み・パスワード欄・設定オフ・
     * 学習やユーザー辞書が 1 位の文は走らせない。同じ読み・文脈は 1 回だけ S9 を走らせる（キャッシュ）。
     */
    private fun scheduleS9Marks(input: String, primary: Candidate?) {
        // Hark案D: 打ち始めたら全文チェックの提示は役目を終える（却下として数える）。
        if (input.isNotEmpty()) {
            fullTextCheckJob?.cancel()
            clearFullTextShown(countRejected = true)
        }
        // 実行中の S9 判定は、読みが伸びただけなら捨てない。native 推論は途中で止められず、
        // キャンセルしても計算は走り切って結果だけ捨てる形になっていた。最新読みを
        // pending に残し、実行中ジョブの完了後にそちらを回す（間の読みは間引く）。
        // 実行中ジョブの自動直しは pin として救済する（適用側）。読みが分岐した
        // （削除・編集）ときだけ従来どおりキャンセルする。
        val runningInput = s9MarkJobInput
        if (s9MarkJob?.isActive == true && runningInput != null) {
            if (input == runningInput) return
            if (input.startsWith(runningInput)) {
                s9PendingInput = input
                s9PendingPrimary = primary
                return
            }
        }
        cancelS9Marks()
        if (!isChipBarMode() || currentInputType in passwordTypes) return
        val s9On = S9Engine.marksEnabled(applicationContext)
        refreshPhase1DiagnosticsEnabled()
        refreshAdaptiveKeyShape()
        // 停止時pool拡大・表記同調の影評価も同じ「止まった」タイミングで回す（既定オフ）。
        if (!s9On && !SumireLmGate.pauseShadowEnabled && !NotationLayer.shadowEnabled) return
        if (S9Engine.kanaCount(input) < AiMarks.MIN_READING_KANA) {
            Phase1Diagnostics.noteJudgeOutcome("gate_short_kana"); return
        }
        if (!S9Engine.acceptsReading(input)) {
            Phase1Diagnostics.noteJudgeOutcome(
                if (input.length > 60) "gate_too_long" else "gate_not_kana",
            ); return
        }
        // 学習・ユーザー辞書が1位の文は印を付けない。ただし影評価中は走らせて
        // 保護の発火を診断で見えるようにする（表示の印は保護範囲で除外する）。
        // ここで早期returnしていたため protected が構造的に0だった（2026-12-28）。
        // 2026-12-29: 文のどこかに学習・ユーザー辞書の語があるだけで文全体の印を止めていた（例: ユーザー辞書の語が
        // 1 位の文では、ほかの区間の同音誤りにも印が付かない）。守るのはその語の区間だけ（s9ProtectedSpans）でよい。
        val state = chipBarState?.takeIf { it.reading == input } ?: return
        val path = state.whole.primary ?: return
        val left = chipBarEditorLeftContext
        // 画面が古ければ待ち時間の前に読み直しを頼む。停止時の表記同調・S9 相手文が
        // キーボード開きっぱなしで届いた新着より古い画面を見ないため（2026-12-29）。
        if (screenContextAllowed()) {
            ScreenContextStore.requestRefreshIfStale(screenContextPackage(), System.currentTimeMillis())
        }
        s9MarkJobInput = input
        val job = scope.launch {
            delay(S9_MARK_PAUSE_MS)
            if (inputString.value != input) return@launch
            // 停止時pool200再変換（影、既定オフ）: 表示は変えず記録だけ。
            // 区間候補記録が広いプールのものに更新され、判別器の影判定が使う。
            pausePoolShadow(input, left, path.output)
            notationShadow(input, path.words)
            if (Phase1Diagnostics.enabled && screenContextAllowed()) {
                // 品質は取得時に保存した実数（落としたUI数込み）を使う。
                // スナップショットから作り直すと ui_noise が常に 0 になっていた（2026-12-28）。
                ScreenContextStore.structuredQuality(
                    screenContextPackage(), System.currentTimeMillis(),
                )?.let { Phase1Diagnostics.recordScreen(it) }
            }
            // 診断ファイルの書き出しは止まるたびに走るので IO スレッドで（UI スレッドの書き込みが重さの元だった）。
            if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
            if (!s9On) return@launch
            // 区間記録はS9実行前に固定する。S9の間に別の変換（部分読み・予測）が
            // 挟まっても、判別器が見る記録が差し替わらないようにする。
            val segmentRecords = SumireLmGate.segmentRecordsFor(input)
            // 相手文配線（2026-12-29、既定オフ）: 話者分離・UI除去済みの相手本文だけを
            // 入力欄左文脈の前に置いて末尾側へ寄せる（S9ContextFeeding）。相手文の後ろに
            // UI・自分の文は置かない。画面文脈を使えない欄（パスワード等は上で除外済み、
            // 学習しない欄・プライベートモード）では相手文を渡さない。
            // ゲート分割（既定オフ）オン時は印 margin 下限を文脈の強さで分ける。
            val s9Prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            val partnerContextOn = runCatching {
                s9Prefs.getBoolean(S9ContextFeeding.PREF_PARTNER_CONTEXT, true)
            }.getOrDefault(false)
            val contextGateOn = runCatching {
                s9Prefs.getBoolean(S9ContextFeeding.PREF_CONTEXT_GATE, false)
            }.getOrDefault(false)
            val autoAdoptOn = runCatching {
                s9Prefs.getBoolean(S9ContextFeeding.PREF_AUTO_ADOPT, false)
            }.getOrDefault(false)
            val feeding = S9ContextFeeding.build(
                editorLeft = left,
                snapshots = if (partnerContextOn && screenContextAllowed()) {
                    ScreenContextStore.structuredScreen(
                        screenContextPackage(), System.currentTimeMillis(),
                    )
                } else {
                    emptyList()
                },
                partnerEnabled = partnerContextOn,
                contextGateEnabled = contextGateOn,
            )
            if (partnerContextOn || contextGateOn) {
                // 数字だけ（相手文・読み・表記は出さない）。
                Timber.d(
                    "s9 feeding: strength=%s partnerMessages=%d partnerChars=%d minMargin=%.0f",
                    feeding.strength, feeding.partnerMessages, feeding.partnerChars, feeding.minMargin,
                )
            }
            val s9T0 = System.nanoTime()
            val top = S9Engine.mark(applicationContext, feeding.leftContext, input) ?: return@launch
            Phase1Diagnostics.recordS9Ms((System.nanoTime() - s9T0) / 1_000_000, input.length)
            // 監査計測（2027-01-02）: 分母はS9完走1件。数字のみ。
            Phase1Diagnostics.noteJudgeOutcome(
                if (top.spanMargins == null) "span_margins_missing" else "span_margins_present",
            )
            if (top.margin < feeding.minMargin &&
                top.spanMargins?.any { it >= feeding.minMargin } == true
            ) {
                Phase1Diagnostics.noteJudgeOutcome("whole_gate_blocks_span")
            }
            run {
                val minMargin = segmentRecords.mapNotNull { it.marginVsRival }.minOrNull()
                val band = when {
                    minMargin == null -> "rival_margin_none"
                    minMargin < 0 -> "rival_margin_neg"
                    minMargin < 500 -> "rival_margin_lt500"
                    minMargin < 2000 -> "rival_margin_500_2000"
                    else -> "rival_margin_ge2000"
                }
                Phase1Diagnostics.noteJudgeOutcome(band)
                if (AiMarks.allDifferingSpans(input, path.words, top).isNotEmpty()) {
                    Phase1Diagnostics.noteJudgeOutcome(band + "_differ")
                }
            }
            val protection = s9ProtectedSpans(input, path.words, primary)
            // 画面の語を優先（2026-12-29 ユーザー）: 古典の語が画面文脈の語（漢字を含む）そのものなら、S9 の判定では変えない。
            val screenLex = runCatching { screenContextLexicon() }.getOrNull()
            val protectedSpans: Set<Pair<Int, Int>> = if (screenLex == null) protection.spans.keys else {
                protection.spans.keys + path.words.filter { w ->
                    w.output.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN } &&
                        screenLex.wordBonus(w.output, includePartnerKana = false) > 0
                }.map { it.start to it.end }
            }
            if (Phase1Diagnostics.enabled) {
                val sourceCounts = HashMap<String, Int>()
                for (srcs in protection.spans.values) {
                    for (src in srcs) sourceCounts[src] = (sourceCounts[src] ?: 0) + 1
                }
                Phase1Diagnostics.recordProtectionCheck(protection.spans.size, sourceCounts)
            }
            // 表示の印は保護区間を除外。判別器は除外前・印ゲート前の食い違い全部で評価する
            // （除外後だけ評価していたため protected が構造的に0だった）。
            val gateMarks = AiMarks.compute(input, path.words, top, minMargin = feeding.minMargin) { w ->
                (w.start to w.end) in protectedSpans
            }
            // 下段の並び（2026-12-29）: 印ゲート未満でも判別器 p≥0.3・非保護の S9 表記を
            // チップ候補の2番目（今の表記の次）へ繰り上げる（AiMarks.suggestionsFrom）。
            // S9 は印用に既に走っているので追加の推論は無く、判別器は区間数ぶんの
            // ロジスティック回帰だけ。1位・確定・印・タップ受け入れは変えない。
            // 保護範囲は実データ（学習辞書・ユーザー辞書・UserHistory確定表記）由来の
            // protectedSpans、区間候補記録も直近 rerank の実データを渡し、オフライン学習と
            // 素性分布を合わせる（従来の影判定と同じ材料）。
            val decisions = S9Discriminator.evaluate(
                reading = input,
                classicalWords = path.words,
                spans = AiMarks.allDifferingSpans(input, path.words, top),
                ai = top,
                protectedSpans = protectedSpans,
                segmentRecords = segmentRecords,
                protectedSpanSources = protection.spans,
                confirmedSurfaces = protection.confirmedSurfaces,
                hasContext = feeding.hasContext,
                screenText = if (screenContextAllowed()) {
                    ScreenContextStore.screenTextTail(screenContextPackage(), System.currentTimeMillis())
                } else {
                    ""
                },
            )
            // S9 の判定（2026-12-29）: 古典の文を S9 のラティスでたどり、語ごとの margin で
            // 「許容できない誤り」を見る。大きい範囲は印、とても大きい範囲は自動で S9 の表記に置き換える。
            // 保護区間（学習・ユーザー辞書・確定履歴）は判定しない。AI の候補文には引っ張らせない（古典が 1 位のまま）。
            val judgeOn = runCatching { s9Prefs.getBoolean(PREF_S9_JUDGE, true) }.getOrDefault(true)
            if (judgeOn) {
                // ユーザー辞書の語を S9 のラティスにも置く（無いと、その語を含む文はたどれず判定されない）
                val rev = userDictionaryRepository.conversionRevision
                if (S9Engine.userWordsRevision != rev) {
                    val words = withContext(Dispatchers.IO) {
                        runCatching { userDictionaryRepository.allWordsSuspend() }.getOrNull()
                    }
                    if (words != null) S9Engine.setUserWords(words.map { it.reading to it.word }, rev)
                }
            }
            // 食い違いが無ければ判定（2回目の native 呼び出し）は不要。
            val rawDifferingSpans = AiMarks.allDifferingSpans(input, path.words, top)
            // 監査計測1〜4: 範囲長・文全体化・保護除外・チップまたぎ（分母=食い違い範囲1件）
            for (d in rawDifferingSpans) {
                val len = d.end - d.start
                Phase1Diagnostics.noteJudgeOutcome(
                    when {
                        len <= 4 -> "differ_len_le4"
                        len <= 8 -> "differ_len_5_8"
                        len <= 16 -> "differ_len_9_16"
                        else -> "differ_len_17p"
                    },
                )
                if (d.start == 0 && d.end == input.length) {
                    Phase1Diagnostics.noteJudgeOutcome("differ_whole_sentence")
                }
                if (path.words.any { w ->
                        w.start < d.end && w.end > d.start && (w.start to w.end) in protectedSpans
                    }
                ) {
                    Phase1Diagnostics.noteJudgeOutcome("differ_protected_excluded")
                }
                val hitChips = state.chips.count { it.end > d.start && it.start < d.end }
                if (hitChips > 1) Phase1Diagnostics.noteJudgeOutcome("differ_straddles_chips")
            }
            // 保護の粒度（監査P1）: 保護語を含む範囲は、保護語の境目で割って残りを判定対象にする。
            // S9語が境目をまたぐ部分は表記を切り出せないので捨てる（安全側）。
            val differingSpans = rawDifferingSpans.flatMap { d ->
                val cuts = sortedSetOf(d.start, d.end)
                for (w in path.words) {
                    if ((w.start to w.end) in protectedSpans && w.start < d.end && w.end > d.start) {
                        cuts += w.start.coerceIn(d.start, d.end)
                        cuts += w.end.coerceIn(d.start, d.end)
                    }
                }
                if (cuts.size <= 2) {
                    listOf(d)
                } else {
                    val parts = cuts.zipWithNext().mapNotNull { (a, b) ->
                        if (a >= b) return@mapNotNull null
                        if (path.words.any { w ->
                                (w.start to w.end) in protectedSpans && w.start < b && w.end > a
                            }
                        ) {
                            return@mapNotNull null
                        }
                        val inside = top.words.filter { it.start >= a && it.end <= b }
                        if (inside.isEmpty() || inside.first().start != a || inside.last().end != b) {
                            return@mapNotNull null
                        }
                        val surface = inside.joinToString("") { it.output }
                        val ours = path.words.filter { it.start >= a && it.end <= b }
                            .joinToString("") { it.output }
                        if (surface.isEmpty() || surface == ours) null else AiMark(a, b, surface)
                    }
                    if (parts.isNotEmpty()) {
                        Phase1Diagnostics.noteJudgeOutcome("differ_protected_split_rescued", parts.size)
                    }
                    parts
                }
            }
            val judged = if (judgeOn && differingSpans.isNotEmpty()) {
                Phase1Diagnostics.noteJudgeOutcome("judge_calls")
                S9Engine.judge(applicationContext, feeding.leftContext, input, path.output).also { result ->
                    if (result == null) {
                        Phase1Diagnostics.noteJudgeOutcome("judge_null")
                        val sources = protection.spans.values.flatten().toSet()
                        if ("learned_dictionary" in sources || "history" in sources ||
                            "confirmed" in sources
                        ) {
                            Phase1Diagnostics.noteJudgeOutcome("judge_null_learned_history")
                        }
                    }
                }
            } else {
                null
            }
            // 判定・印・自動直し・取り下げの決め方は [S9MarkController]（純粋関数、モデル差し替えの境界）。
            val judgedSpans = S9MarkController.judgedSpans(differingSpans, judged, path.words, protectedSpans, feeding.leftContext)
            fun rejected(d: AiMark): Boolean = S9MarkController.isRejected(input, d, s9Rejected)
            // 直し先の一択判定（2026-12-30）は [S9MarkController.targetSure]。
            val judgeAutoSpans = S9MarkController.judgeAutoSpans(judgedSpans, top, ::rejected)
            if (Phase1Diagnostics.enabled) {
                Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_RUN)
                for ((d, jm) in judgedSpans) {
                    if (jm < AiMarks.JUDGE_AUTO_MARGIN) continue
                    Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_OVER_LINE)
                    when {
                        !S9MarkController.targetSure(d, top) -> Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_TARGET_UNSURE)
                        rejected(d) -> Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_REJECTED)
                    }
                }
            }
            // 既に直して引き継いでいる範囲（[s9Pins]）には印を重ねない
            val livePins = S9MarkController.livePins(s9Pins, input)
            val marks = S9MarkController.marks(gateMarks, judgedSpans, livePins, ::rejected)
            // S9 がはっきり古典の表記に戻した直し（範囲の S9 の表記 = 古典の表記）は外す
            val negatedPins = S9MarkController.negatedPins(livePins, path.words, top)
            if (judgedSpans.isNotEmpty()) {
                Timber.d("s9 judge: spans=%d marks=%d auto=%d", judgedSpans.size, marks.size, judgeAutoSpans.size)
            }
            // 2026-12-30: 判別器の確率が低くても、S9 の 1 位の表記はチップ候補の 2 番目へ（同音の正解はたいてい S9 の上位）。
            // 保護区間・印・既に引き継いでいる直しの範囲は除く。1 位・確定は変えない。
            val suggestions = S9MarkController.suggestions(decisions, marks, input, path.words, top, livePins, protectedSpans, ::rejected)
            // S9判別器の影統合（2026-12-27、既定オフ）: 記録の母集団は従来どおり
            // 印ゲートを通った食い違い（保護除外前）だけに絞る（診断の分母を変えない）。
            if (S9Discriminator.shadowEnabled) {
                val gated = AiMarks.compute(input, path.words, top, minMargin = feeding.minMargin)
                    .map { it.start to it.end }.toSet()
                val shadowDecisions = decisions.filter { (it.start to it.end) in gated }
                if (shadowDecisions.isNotEmpty()) S9Discriminator.shadowSink?.invoke(shadowDecisions)
                Phase1Diagnostics.recordDecisions(shadowDecisions)
                // 実機受け入れ教師（影、既定オフ）: 表示された印だけを pending にし、
                // チップ操作・確定と結び付けて p帯別の受け入れ率を数える。表示は変えない。
                Phase1Diagnostics.beginTeacher(
                    input, shadowDecisions, marks.map { it.start to it.end }.toSet(),
                )
                if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
            }
            if (marks.isEmpty() && suggestions.isEmpty() && judgeAutoSpans.isEmpty() && negatedPins.isEmpty()) return@launch
            chipBarOpMutex.withLock {
                val cur = chipBarState ?: return@withLock
                if (cur.reading != input || inputString.value != input || cur.whole.primary?.output != path.output) {
                    // 読みが伸びただけなら、自動直しの範囲を pin として残す。次の公開で
                    // applyS9Pins が新しいチップ列に当て、pending の S9 判定が最新読みで
                    // 確認し直す。計算結果を丸ごと捨てるより、確信の強い直しだけ引き継ぐ。
                    if (inputString.value.startsWith(input) && judgeAutoSpans.isNotEmpty()) {
                        for ((d, jm) in judgedSpans) {
                            if ((d.start to d.end) !in judgeAutoSpans) continue
                            // 古い読みの末尾に触れる範囲も引き継ぐ（2027-01-02）。末尾を捨てていたため、打ち続けると
                            // 最後の判定が確定に間に合わず線を越えた直しが落ちていた（実機 21 件）。伸びた読みで語が
                            // 変わったら、当てる側（aiReplaceSpan）が語の切れ目の不一致で当てず、次の判定が
                            // 古典の表記に戻せば negatedPins が取り下げる。
                            Phase1Diagnostics.noteJudgeOutcome(
                                if (d.end >= input.length) Phase1Diagnostics.JUDGE_STALE_TAIL_PINNED else Phase1Diagnostics.JUDGE_STALE_PINNED,
                            )
                            s9Pins = S9MarkController.withPin(s9Pins, d, input)
                            if (Phase1Diagnostics.enabled) {
                                Phase1Diagnostics.noteTeacherAutoApplied(
                                    input, d.start, d.end, "pin", jm,
                                    path.words.filter { w -> w.start < d.end && w.end > d.start }.joinToString("") { it.output },
                                    d.surface,
                                )
                            }
                        }
                    }
                    if (inputString.value.startsWith(input)) {
                        // 印も救済する（監査J12）。末尾に触れる印は文脈が変わるので捨てて数える。
                        val rescuable = marks.filter { it.end < input.length }
                        if (rescuable.isNotEmpty()) s9CarriedMarks = input to rescuable
                        Phase1Diagnostics.noteJudgeOutcome(
                            "stale_marks_dropped", marks.size - rescuable.size,
                        )
                        Phase1Diagnostics.noteJudgeOutcome("stale_suggestions_dropped", suggestions.size)
                    } else {
                        Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_STALE_DROPPED, judgeAutoSpans.size)
                        Phase1Diagnostics.noteJudgeOutcome("stale_marks_dropped", marks.size)
                    }
                    return@withLock
                }
                // 新しい判定結果が出たら救済印は捨てる（残すと S9 が考え直した印が消えずに残る）。
                s9CarriedMarks = null
                var next = cur.copy(aiMarks = marks, aiSuggestions = suggestions)
                var adopted = 0
                if (negatedPins.isNotEmpty()) {
                    s9Pins = s9Pins - negatedPins.toSet()
                    negatedPins.forEach { Phase1Diagnostics.noteTeacherAutoWithdrawn(it.start, it.end) }
                    next = next.copy(chips = next.chips.map { c ->
                        val hit = negatedPins.any { it.start >= c.start && it.end <= c.end }
                        if (hit && c.origin == Chip.Origin.BUNSETSU && c.before != null) c.copy(output = c.before, before = null) else c
                    })
                    adopted++
                }
                // 文脈ありの自動採用（既定オフ）: 印のチップのうち条件を満たすものを
                // 印タップと同じ形（aiAccept）で S9 の表記にする。選択はしない。
                val model0 = chipBarModel
                // 判定の自動置き換えは下の aiReplaceSpan だけで行う（aiAccept はチップ内の印を全部受け入れるため、
                // 弱い印まで巻き込む）。ここは旧「文脈があるときはAIの変換を使う」だけ。
                if (autoAdoptOn && model0 != null && marks.isNotEmpty()) {
                    for (index in next.chips.indices) {
                        val chip = next.chips[index]
                        // 利用者が選んだ・区切りを変えたチップは自動では変えない
                        if (chip.origin == Chip.Origin.PICKED || chip.origin == Chip.Origin.RESIZED) continue
                        val mark = marks.firstOrNull { it.start >= chip.start && it.end <= chip.end } ?: continue
                        val prob = decisions.firstOrNull { it.start == mark.start && it.end == mark.end }?.prob
                        if (!S9ContextFeeding.shouldAutoAdopt(feeding.strength, top.margin, prob)) continue
                        val accepted = runCatching { model0.aiAccept(next, index) }.getOrNull() ?: continue
                        // 自動採用は機械の選択なので「ユーザーが直したチップ」（PICKED）にしない。
                        // PICKED のままだと打ち足しで引き継がれ、途中の読みの表記が残り続ける（2026-12-29 実機）。
                        val restored = accepted.chips.mapIndexed { i, c ->
                            if (i == index) c.copy(origin = chip.origin) else c
                        }
                        next = accepted.copy(chips = restored, selected = cur.selected, expanded = cur.expanded)
                        adopted++
                        // 実機受け入れ教師: 自動適用の時点で受け入れ済み扱い（戻されたら REVERTED と数える）。
                        if (Phase1Diagnostics.enabled) {
                            for (mk in marks) {
                                if (mk.start < chip.start || mk.end > chip.end) continue
                                Phase1Diagnostics.noteTeacherAutoApplied(
                                    input, mk.start, mk.end, "accept",
                                    judgedSpans.firstOrNull { it.first.start == mk.start && it.first.end == mk.end }?.second ?: Double.NaN,
                                    path.words.filter { w -> w.start < mk.end && w.end > mk.start }.joinToString("") { it.output },
                                    mk.surface,
                                )
                            }
                        }
                    }
                }
                // 判定で「とても悪い」範囲のうち、チップをまたぐもの・上で置き換わらなかったものを置き換える（複数文節も可）
                if (model0 != null && judgeAutoSpans.isNotEmpty()) {
                    for ((d, jm) in judgedSpans) {
                        if ((d.start to d.end) !in judgeAutoSpans) continue
                        val replaced = runCatching { model0.aiReplaceSpan(next, d) }.getOrNull()
                        if (replaced == null) {
                            Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_REPLACE_NULL)
                            val hitChips = next.chips.filter { it.end > d.start && it.start < d.end }
                            Phase1Diagnostics.noteJudgeOutcome(
                                when {
                                    hitChips.joinToString("") { it.output } == d.surface ->
                                        "replace_null_already"
                                    hitChips.any {
                                        it.origin == Chip.Origin.PICKED ||
                                            it.origin == Chip.Origin.RESIZED
                                    } -> "replace_null_user_chip"
                                    else -> "replace_null_boundary"
                                },
                            )
                            continue
                        }
                        Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_APPLIED)
                        next = replaced.copy(selected = cur.selected.takeIf { it < replaced.chips.size } ?: -1, expanded = cur.expanded)
                        adopted++
                        if (Phase1Diagnostics.enabled) {
                            Phase1Diagnostics.noteTeacherAutoApplied(
                                input, d.start, d.end, "replace", jm,
                                path.words.filter { w -> w.start < d.end && w.end > d.start }.joinToString("") { it.output },
                                d.surface,
                            )
                        }
                        // 打鍵が進んでも同じ直しを引き継ぐ
                        s9Pins = S9MarkController.withPin(s9Pins, d, input)
                    }
                }
                chipBarState = next
                mainLayoutBinding?.necookeyChipStrip?.let { strip ->
                    if (strip.visibility == View.VISIBLE) strip.setData(ChipBarPresenter.strip(next))
                }
                if (adopted > 0 && model0 != null) {
                    Timber.d("s9 auto adopt: chips=%d", adopted)
                    val row = withContext(Dispatchers.IO) { runCatching { model0.lowerRow(next) }.getOrNull() }
                    if (row != null && chipBarState === next) applyChipBarState(input, next, row)
                    return@withLock
                }
                // 選択中のチップがあれば下段（印は候補の1番目、繰り上げは2番目が S9 の表記）も更新
                val model = chipBarModel
                if (model != null && next.selected >= 0) {
                    val row = withContext(Dispatchers.IO) { runCatching { model.lowerRow(next) }.getOrNull() }
                    if (row != null && chipBarState === next) applyChipBarState(input, next, row)
                }
            }
        }
        s9MarkJob = job
        job.invokeOnCompletion { cause ->
            // 実行中に読みが伸びていたら、最新読みで改めて回す。完了ハンドラは任意のスレッドで
            // 呼ばれうるので、状態の読み書きは scope（Main）に戻してから行う。
            if (cause != null) return@invokeOnCompletion
            scope.launch {
            if (s9MarkJob === job) {
                s9MarkJob = null
                s9MarkJobInput = null
                val pending = s9PendingInput
                val pendingPrimary = s9PendingPrimary
                s9PendingInput = null
                s9PendingPrimary = null
                if (pending != null && pending == inputString.value) {
                    scheduleS9Marks(pending, pendingPrimary)
                }
            }
            }
        }
    }

    // ---- Hark案D「送信前の全文チェック」（既定オフ、提示のみ）----
    // 分けて確定した文を、確定後に手が止まったタイミングで全文変換し直し、
    // 食い違う区間を下段（後続候補の行）に「？今の表記→提示表記」で出す。
    // 勝手に直さない。タップしたときだけ該当区間を置換する。
    // 変換中（composing がある間）は出さない: 確定済み区間の置換が
    // composing と競合するため。最後の塊を確定して止まったときに見る。
    // 未確定のまま送信された文は見られない（送信は横取りできない）。

    private fun fullTextCheckEnabled(): Boolean = runCatching {
        PreferenceManager.getDefaultSharedPreferences(applicationContext)
            .getBoolean(FullTextCheck.PREF_KEY, false)
    }.getOrDefault(false)

    /** 確定1塊を積む（既定オフの間は何も保持しない）。提示中なら却下として数える。 */
    private fun noteFullTextCommit(reading: String, surface: String) {
        if (!fullTextCheckEnabled()) {
            fullTextTracker.clear()
            clearFullTextShown(countRejected = false)
            return
        }
        clearFullTextShown(countRejected = true)
        fullTextTracker.noteCommit(reading, surface)
        scheduleFullTextCheck()
    }

    private fun clearFullTextShown(countRejected: Boolean) {
        if (fullTextShown.isEmpty()) return
        if (countRejected) Phase1Diagnostics.recordFullTextRejected(fullTextShown.size)
        fullTextShown = emptyList()
        fullTextShownSurface = ""
    }

    private fun scheduleFullTextCheck() {
        fullTextCheckJob?.cancel()
        if (!fullTextCheckEnabled()) return
        fullTextCheckJob = scope.launch {
            delay(FullTextCheck.PAUSE_MS)
            runFullTextCheck()
        }
    }

    private suspend fun runFullTextCheck() {
        if (!fullTextCheckEnabled()) return
        // 安全な場面だけ: 未入力（確定済み）・日本語・2段バー・パスワード/学習しない欄でない。
        if (inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()) return
        if (currentInputModeForSession != InputMode.ModeJapanese) return
        if (!isChipBarMode() || currentInputType in passwordTypes) return
        if (dictionaryInputConnection != null || editorTextSelected) return
        if (!screenContextAllowed()) return
        val connection = currentInputConnection ?: return
        val surface = fullTextTracker.surface
        if (surface.isEmpty() || fullTextTracker.chunkCount < 2) return
        if (fullTextTracker.reading.length !in FullTextCheck.MIN_READING..FullTextCheck.MAX_READING) return
        // 入力欄の末尾と照合。追跡できない確定が混ざっていたら合う末尾だけ残す。
        val before = withContext(Dispatchers.IO) {
            runCatching { connection.getTextBeforeCursor(surface.length, 0)?.toString() }
                .getOrNull()
        } ?: return
        if (currentInputConnection !== connection || inputString.value.isNotEmpty()) return
        fullTextTracker.reconcile(before)
        val chunks = fullTextTracker.snapshot()
        if (chunks.size < 2) return
        val reading = fullTextTracker.reading
        if (reading.length !in FullTextCheck.MIN_READING..FullTextCheck.MAX_READING) return
        val trackedSurface = fullTextTracker.surface
        val session = kanaKanjiConversionSession ?: return
        val request = lastKanaKanjiQueryRequest?.copy(input = reading) ?: return
        val pool = try {
            session.queryRerankPool(request, FullTextCheck.POOL_SIZE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "full text check conversion failed")
            return
        }
        if (currentInputConnection !== connection || inputString.value.isNotEmpty() ||
            stringInTail.get().isNotEmpty() || fullTextTracker.surface != trackedSurface
        ) return
        val paths = ArrayList<FullTextCheck.PoolPath>()
        for (candidate in pool.candidates) {
            if (candidate.length.toInt() != reading.length || candidate.string.isEmpty()) continue
            val segs = candidate.conversionSegments
                .ifEmpty { pool.candidateSegmentsByString[candidate.string].orEmpty() }
            val ok = segs.isNotEmpty() && segs.first().inputStart == 0 &&
                segs.last().inputEnd == reading.length &&
                segs.zipWithNext().all { (a, b) -> a.inputEnd == b.inputStart && a.inputStart < a.inputEnd } &&
                segs.joinToString("") { it.output } == candidate.string
            if (!ok) continue
            paths += FullTextCheck.PoolPath(
                segs.map { ChipWord(it.inputStart, it.inputEnd, it.output) },
                candidate.score,
            )
            // 1位が学習・ユーザー辞書由来なら、利用者の表記が既に勝っているので出さない。
            if (paths.size == 1 && (candidate.type == CANDIDATE_TYPE_LEARNED_DICTIONARY ||
                    candidate.type == CANDIDATE_TYPE_USER_DICTIONARY)
            ) return
        }
        if (paths.isEmpty()) return
        val protectedRanges = fullTextProtectedRanges(reading, chunks)
        val suggestions = FullTextCheck.compute(chunks, paths, protectedRanges)
        // 同じ提示を出し直すだけなら数え直さない。
        if (suggestions == fullTextShown && trackedSurface == fullTextShownSurface) return
        Phase1Diagnostics.recordFullTextRun(suggestions.size)
        if (suggestions.isEmpty()) return
        clearFullTextShown(countRejected = true)
        fullTextShown = suggestions
        fullTextShownSurface = trackedSurface
        val items = suggestions.mapIndexed { index, s ->
            Candidate(
                string = "${s.currentSurface}→${s.proposedSurface}",
                type = CANDIDATE_TYPE_FULL_TEXT_CHECK,
                length = (s.end - s.start).coerceAtMost(255).toUByte(),
                score = 0,
                yomi = reading.substring(s.start, s.end),
                sourceId = index.toLong(),
                // 誤って通常確定の経路に入っても表示文字列を書かない。
                commitText = "",
            )
        }
        zeroQuerySuccessorCandidates = items +
            zeroQuerySuccessorCandidates.filter { it.type != CANDIDATE_TYPE_FULL_TEXT_CHECK }
        syncNecookeyPredictionRow(candidatesShown = false)
        if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
    }

    /**
     * 学習・ユーザー辞書で決まった塊の読み範囲（提示しない）。
     * 確定履歴（UserHistory）は今確定した文自体を含むため使わない。
     */
    private suspend fun fullTextProtectedRanges(
        reading: String,
        chunks: List<FullTextCheck.Chunk>,
    ): Set<Pair<Int, Int>> {
        var pos = 0
        val segments = chunks.map { chunk ->
            CandidateConversionSegment(pos, pos + chunk.reading.length, chunk.surface)
                .also { pos += chunk.reading.length }
        }
        val out = HashSet<Pair<Int, Int>>()
        runCatching { learnedSpans(reading, segments) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptySet())
            .forEach { out += it }
        pos = 0
        for (chunk in chunks) {
            val range = pos to pos + chunk.reading.length
            pos += chunk.reading.length
            val userWords = try {
                userDictionaryRepository.exactMatchesForConversion(chunk.reading)
                    .mapTo(HashSet()) { it.word }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptySet()
            }
            if (chunk.surface in userWords) out += range
        }
        return out
    }

    /**
     * 全文チェックの提示を受け入れたときの学習の付け替え（2026-12-29、Hark）。
     * 確定時に学んだ「間違った表記」（区間に掛かる塊の 読み→表記）を学習辞書と確定履歴から消し、
     * 区間の 読み→直した表記 を学習する。利用者のタップ（明示の直し）なので学習してよい。
     * 学習オフ・プライベートモードでは何も書かない（消しもしない）。applySuggestion の前に呼ぶ。
     */
    private fun relearnFullTextSuggestion(suggestion: FullTextCheck.Suggestion) {
        if (!isLearningWriteEnabled()) return
        val wrong = ArrayList<Pair<String, String>>()
        var pos = 0
        for (chunk in fullTextTracker.snapshot()) {
            val end = pos + chunk.reading.length
            if (end > suggestion.start && pos < suggestion.end) wrong += chunk.reading to chunk.surface
            pos = end
        }
        val reading = fullTextTracker.reading
        if (suggestion.end > reading.length) return
        val spanReading = reading.substring(suggestion.start, suggestion.end)
        val currentSpan = suggestion.currentSurface
        if (currentSpan != suggestion.proposedSurface) wrong += spanReading to currentSpan
        ioScope.launch {
            try {
                for ((r, out) in wrong.distinct()) {
                    if (out == suggestion.proposedSurface && r == spanReading) continue
                    learnRepository.deleteByInputAndOutput(input = r, output = out)
                    UserHistoryStage.forget(r, out)
                }
                learnRepository.upsertLearnedData(
                    LearnEntity(
                        input = spanReading,
                        out = suggestion.proposedSurface,
                        lastUsedAt = System.currentTimeMillis(),
                    )
                )
                saveUserHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "Full text check relearn failed")
            }
        }
    }

    /** 下段の提示タップ: 照合が合うときだけ該当区間を置換する。 */
    private fun applyFullTextSuggestion(candidate: Candidate) {
        val index = candidate.sourceId?.toInt() ?: return
        val suggestion = fullTextShown.getOrNull(index) ?: return
        if (inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()) return
        if (editorTextSelected || dictionaryInputConnection != null) return
        val connection = currentInputConnection ?: return
        val surface = fullTextShownSurface
        if (surface.isEmpty() || fullTextTracker.surface != surface) {
            clearFullTextShown(countRejected = true)
            return
        }
        // 置換直前に末尾を照合する（カーソルが確定文の直後にあること）。
        val extracted = runCatching {
            connection.getExtractedText(ExtractedTextRequest(), 0)
        }.getOrNull()
        if (extracted != null && extracted.selectionStart != extracted.selectionEnd) return
        val before = runCatching {
            connection.getTextBeforeCursor(surface.length, 0)?.toString()
        }.getOrNull()
        if (before != surface) {
            clearFullTextShown(countRejected = true)
            return
        }
        val deleteCount = surface.length - suggestion.surfaceStart
        val replacement = suggestion.proposedSurface + surface.substring(suggestion.surfaceEnd)
        beginBatchEdit()
        try {
            if (!deleteSurroundingText(deleteCount, 0)) return
            commitText(replacement, 1)
        } finally {
            endBatchEdit()
        }
        Phase1Diagnostics.recordFullTextAccepted()
        relearnFullTextSuggestion(suggestion)
        fullTextTracker.applySuggestion(suggestion)
        clearFullTextShown(countRejected = false)
        zeroQuerySuccessorCandidates =
            zeroQuerySuccessorCandidates.filter { it.type != CANDIDATE_TYPE_FULL_TEXT_CHECK }
        refreshCandidateStripContent(candidatesShown = false)
        refreshZeroQuerySuccessors()
        // 残りの区間も見直す（マージンは置換後の文で計算し直す）。
        scheduleFullTextCheck()
        if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
    }

    /** 保護範囲（範囲→根拠）と確定表記（読み→表記）。診断で根拠別に数える。 */
    private class S9Protection(
        val spans: Map<Pair<Int, Int>, Set<String>>,
        val confirmedSurfaces: Set<Pair<String, String>>,
    )

    /**
     * 古典の 1 位の語のうち、学習・ユーザー辞書・確定履歴で決まった語の範囲（印を付けない）。
     * 学習は文節単位で入ることがあるので、単語だけでなく続いた最大4語の並びでも照合する
     * （ユーザー辞書・確定履歴も同じ。単語単位だけだと区切りがずれた文で発火しなかった）。
     * 1位自体が学習・ユーザー辞書由来なら全語を守る。
     */
    private suspend fun s9ProtectedSpans(
        input: String,
        words: List<ChipWord>,
        primary: Candidate?,
    ): S9Protection {
        val segments = words.map { CandidateConversionSegment(it.start, it.end, it.output) }
        val out = HashMap<Pair<Int, Int>, MutableSet<String>>()
        fun add(span: Pair<Int, Int>, source: String) {
            out.getOrPut(span) { LinkedHashSet() } += source
        }
        // 2026-12-30「返還」: 1 位をそのまま確定して（素通りで）覚えた学習・履歴は 2 回以上使った語だけ守る。
        // 候補タップなどで明示的に選んだ語は 1 回でも守る（[UserHistoryStage.explicitlyChosen]）。
        runCatching {
            learnedSpans(input, segments, minUsage = S9_PROTECT_MIN_USES, protectAnyway = UserHistoryStage::explicitlyChosen)
        }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(emptySet())
            .forEach { add(it, "learned_dictionary") }
        // 続いた語の並びの読みを先に集めてユーザー辞書を引く（同じ読みは1回）。
        val readings = LinkedHashSet<String>()
        for (i in words.indices) {
            var end = words[i].end
            readings += input.substring(words[i].start, end)
            for (j in i + 1 until minOf(words.size, i + LearnedSpanMatcher.MAX_WORDS)) {
                if (words[j].start != end) break
                end = words[j].end
                readings += input.substring(words[i].start, end)
            }
        }
        readings += input
        val userCache = HashMap<String, Set<String>>()
        for (r in readings) {
            userCache[r] = try {
                userDictionaryRepository.exactMatchesForConversion(r).mapTo(HashSet()) { it.word }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptySet()
            }
        }
        LearnedSpanMatcher.find(input, segments) { reading, output ->
            output in userCache[reading].orEmpty()
        }.forEach { add(it, "user_dictionary") }
        LearnedSpanMatcher.find(input, segments) { reading, output ->
            UserHistoryStage.timesUsed(reading, output) >= S9_PROTECT_MIN_USES ||
                UserHistoryStage.explicitlyChosen(reading, output)
        }.forEach { add(it, "history") }
        val wholeOutput = words.joinToString("") { it.output }
        when (primary?.type) {
            CANDIDATE_TYPE_USER_DICTIONARY ->
                words.forEach { add(it.start to it.end, "user_dictionary") }
        }
        if (wholeOutput in userCache[input].orEmpty()) {
            words.forEach { add(it.start to it.end, "user_dictionary") }
        }
        if (UserHistoryStage.timesUsed(input, wholeOutput) >= S9_PROTECT_MIN_USES ||
            UserHistoryStage.explicitlyChosen(input, wholeOutput)
        ) {
            words.forEach { add(it.start to it.end, "history") }
        }
        // 確定表記は単語＋並び＋全文で渡す（判別器側の照合用）。
        val confirmed = LinkedHashSet<Pair<String, String>>()
        for (i in words.indices) {
            var end = words[i].end
            val sb = StringBuilder(words[i].output)
            val r0 = input.substring(words[i].start, end)
            if (UserHistoryStage.knows(r0, sb.toString())) confirmed += r0 to sb.toString()
            for (j in i + 1 until minOf(words.size, i + LearnedSpanMatcher.MAX_WORDS)) {
                if (words[j].start != end) break
                end = words[j].end
                sb.append(words[j].output)
                val r = input.substring(words[i].start, end)
                if (UserHistoryStage.knows(r, sb.toString())) confirmed += r to sb.toString()
            }
        }
        if (UserHistoryStage.knows(input, wholeOutput)) confirmed += input to wholeOutput
        return S9Protection(out.mapValues { it.value.toSet() }, confirmed)
    }

    /** Main. */
    private fun applyChipBarState(input: String, state: ChipBarState, row: LowerRow) {
        // 実機受け入れ教師（影）: 適用されたチップ表記の変化だけを暫定ラベルにする
        // （印タップ受け入れ・下段選択・戻し）。挙動は変えない。
        if (Phase1Diagnostics.enabled) {
            val old = chipBarState
            if (old != null && old !== state && old.reading == state.reading) {
                for (chip in state.chips) {
                    val prev = old.chips.firstOrNull { it.start == chip.start && it.end == chip.end }
                        ?: continue
                    if (prev.output == chip.output) continue
                    val ai = AiMarks.chipSurface(old, prev)
                    val classical = prev.before ?: if (ai != null) prev.output else null
                    if (ai != null || classical != null) {
                        Phase1Diagnostics.noteTeacherPick(
                            chip.start, chip.end, chip.output, ai, classical,
                        )
                    }
                }
            }
        }
        chipBarState = state
        chipBarLowerRow = row
        necookeyPredictionRowInput = input
        necookeyPredictionRowCandidates =
            ChipBarPresenter.lowerRow(
                state, row, chipBarPredictions, undo = chipBarUndoAvailable(state), addWord = chipAddWordAvailable(),
            )
        applyChipComposingText(state)
        syncNecookeyPredictionRow(candidatesShown = true)
    }

    /** 下段のチップ候補・全体候補のタップ（確定しない）。それ以外は false（通常の候補として確定）。 */
    private fun handleChipBarLowerRowClick(candidate: Candidate, position: Int = -1): Boolean {
        when (candidate.type) {
            // 全文チェックの提示は変換中には出さない。万一残っていたら吸収だけする。
            CANDIDATE_TYPE_FULL_TEXT_CHECK -> Unit
            CANDIDATE_TYPE_CHIP_CANDIDATE -> {
                // チップ手数（診断、数字のみ）: 選んだ候補の位置と S9 表記かどうか。
                if (position >= 0) {
                    val st = chipBarState
                    val chip = st?.chips?.getOrNull(st.selected)
                    Phase1Diagnostics.noteChipEffortPick(
                        position,
                        isS9 = st != null && chip != null &&
                            (AiMarks.chipSurface(st, chip) == candidate.string ||
                                AiMarks.suggestionSurface(st, chip) == candidate.string),
                    )
                }
                // 実機受け入れ教師（影）: 印チップで古典表記を明示選択した回数（無視と区別）。
                if (Phase1Diagnostics.enabled) {
                    val s = chipBarState
                    val chip = s?.chips?.getOrNull(s.selected)
                    if (s != null && chip != null && candidate.string == chip.output &&
                        AiMarks.chipSurface(s, chip) != null
                    ) {
                        Phase1Diagnostics.noteTeacherExplicitClassical(chip.start, chip.end)
                    }
                }
                runChipBarOp(correctionAction = Phase1Diagnostics.CorrectionAction.CANDIDATE_PICK) { m, s -> m.pickCandidate(s, candidate.string) }
            }
            CANDIDATE_TYPE_CHIP_FULL_ALTERNATIVE -> {
                if (position >= 0) Phase1Diagnostics.noteChipEffortPick(position, isS9 = false)
                runChipBarOp(correctionAction = Phase1Diagnostics.CorrectionAction.FULL_ALTERNATIVE) { m, s -> m.pickFullAlternative(s, candidate.string) }
            }
            // 区切りの変更を戻す（docs/CHIP_BAR.md「2026-11-07 端のハンドル・戻す」）
            // ＋辞書に登録（2026-12-14）
            CANDIDATE_TYPE_CHIP_ADD_WORD -> {
                Phase1Diagnostics.noteCorrectionAction(
                    inputString.value,
                    Phase1Diagnostics.CorrectionAction.ADD_WORD,
                    System.currentTimeMillis(),
                )
                showChipAddWordPopup(candidate.yomi.orEmpty())
            }
            CANDIDATE_TYPE_CHIP_UNDO -> runChipBarOp(
                recordUndo = false,
                correctionAction = Phase1Diagnostics.CorrectionAction.UNDO,
            ) { _, s ->
                chipBarUndo?.takeIf { it.first === s }?.second
            }
            else -> return false
        }
        return true
    }

    /** 入力欄の composing をチップの表記にする（チップごとに下線、選択チップは変換中の色、ほかは変換後の色）。 */
    private fun applyChipComposingText(state: ChipBarState) {
        lastComposingWriteUptime = SystemClock.uptimeMillis()
        val model = chipBarModel ?: return
        val view = model.composing(state)
        val text = view.text
        if (text.isEmpty() || stringInTail.get().isNotEmpty()) return
        val spanFlag = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING
        val custom = customComposingTextPreference == true
        val baseColor = if (custom) {
            inputCompositionAfterBackgroundColor ?: getColor(com.kazumaproject.core.R.color.blue)
        } else {
            getColor(com.kazumaproject.core.R.color.blue)
        }
        val selectedColor = if (custom) {
            inputConversionBackgroundColor ?: getColor(com.kazumaproject.core.R.color.orange)
        } else {
            getColor(com.kazumaproject.core.R.color.orange)
        }
        val spannable = SpannableString(text).apply {
            val selStart = if (view.hasSelection) view.selectedStart.coerceIn(0, text.length) else text.length
            val selEnd = if (view.hasSelection) view.selectedEnd.coerceIn(selStart, text.length) else text.length
            if (selStart > 0) setSpan(BackgroundColorSpan(baseColor), 0, selStart, spanFlag)
            if (selEnd > selStart) {
                setSpan(BackgroundColorSpan(selectedColor), selStart, selEnd, spanFlag)
                if (custom) inputConversionTextColor?.let { setSpan(ForegroundColorSpan(it), selStart, selEnd, spanFlag) }
            }
            if (selEnd < text.length) setSpan(BackgroundColorSpan(baseColor), selEnd, text.length, spanFlag)
            if (custom) inputCompositionTextColor?.let { color ->
                if (selStart > 0) setSpan(ForegroundColorSpan(color), 0, selStart, spanFlag)
                if (selEnd < text.length) setSpan(ForegroundColorSpan(color), selEnd, text.length, spanFlag)
            }
            var start = 0
            for (chip in state.chips) {
                val end = (start + chip.output.length).coerceAtMost(text.length)
                if (end > start) setSpan(UnderlineSpan(), start, end, spanFlag)
                start = end
            }
        }
        beginBatchEdit()
        try {
            lastCandidate = text
            setComposingText(spannable, 1)
        } finally {
            endBatchEdit()
        }
    }

    /** 修正コスト実測の終了。edited は最終表記が1位と違うか（数字のみ記録）。 */
    private fun finishCorrectionDiagnostics(reading: String, edited: Boolean, route: String) {
        Phase1Diagnostics.finishCorrection(
            reading, edited, route, System.currentTimeMillis(),
        )
    }

    /**
     * チップの表記（[ChipBarModel.commit] = [ChipBarModel.composing] の文字列）を確定し、チップ = 文節として学習する
     * （変えたチップは明示選択。負のフィードバック・後続語・確定直後の後退での取り消しは通常の確定と同じ経路）。
     * 確定キーは [requireTouched] = true（触っていなければ false を返して従来の確定）。確定ボタン・入力中のスペース長押しは
     * false（触っていなくても見えている表記で確定）。この読みのチップ状態が無ければ false。
     */
    private fun commitChipBar(insertString: String, requireTouched: Boolean): Boolean {
        val state = chipBarState ?: return false
        val model = chipBarModel ?: return false
        if (!isChipBarMode() || state.reading != insertString) return false
        if (requireTouched && !ChipBarPresenter.isTouched(state)) return false
        val text = model.commit(state)
        if (text.isEmpty()) return false
        // 判定が走っている最中の確定（その判定の直しは間に合わない）を数える。
        if (s9MarkJob?.isActive == true || s9PendingInput != null) {
            Phase1Diagnostics.noteJudgeOutcome(Phase1Diagnostics.JUDGE_COMMIT_INFLIGHT)
        }
        // 実機受け入れ教師（影）: 最終ラベルを確定して集計ファイルへ（数字のみ）。
        Phase1Diagnostics.resolveTeacherOnCommit(
            state.chips.map { Triple(it.start, it.end, it.output) },
            reading = insertString,
        )
        // Hark案B影評価: 長い間と確定チップ境界の一致を数える（既定オフ）。
        Phase1Diagnostics.finishPauseBoundary(
            insertString.length,
            state.chips.map { it.end }.filter { it in 1 until insertString.length }.toSet(),
            route = "chip_commit",
        )
        finishCorrectionDiagnostics(
            insertString,
            edited = ChipBarPresenter.isEdited(state) ||
                text != state.whole.primary?.output,
            route = "commit",
        )
        if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
        recordCorrection(state, text)
        recordChipBarLearning(state)
        if (stringInTail.get().isEmpty()) {
            rememberCommittedTextForReconversion(reading = insertString, committedText = text)
        }
        _inputString.update { "" }
        beginBatchEdit()
        try {
            commitText(text, 1)
        } finally {
            endBatchEdit()
        }
        clearChipBarState()
        clearSuggestionStateAfterCommit()
        resetFlagsEnterKeyNotHenkan()
        return true
    }

    /**
     * 確定操作なしで入力が終わったとき（アプリの送信ボタン・入力欄を離れる・次の欄へ移る・
     * 確定キーでチップに触っていない・入力欄の外をタップ等）、入力欄に見えている変換を
     * そのまま受け入れたものとして学習・受け入れ教師へ流す。
     *
     * 仕様上、確定しなくても入力欄には変換済みの文字が入っているので、送信はたいてい
     * 未確定のまま行われる。ここを通さないと、その文は学習にも教師にも一切残らない。
     * 学習の中身は候補欄チェック（✓）で確定したときと同じ（[recordChipBarLearning]。
     * 触っていない 1 位は学習辞書には書かず、確定履歴・後続語・既存学習の更新だけ。
     * チップを直していればその分も書く）。入力欄の文字は変えない（既に送られた／
     * 確定済みの文字を書き直さない）。内部の入力状態は消費するので、二重には数えない。
     *
     * 見えている変換が特定できないとき（かなのまま・カタカナ変換中・辞書ポップアップ内・
     * 日本語以外）は何もしない。学習しない欄・シークレットでは学習側が止まる
     * （[isLearningWriteEnabled]）。
     */
    private fun learnVisibleComposingAsAccepted(route: String): Boolean {
        val input = inputString.value
        if (input.isEmpty() || dictionaryInputConnection != null) return false
        if (currentInputModeForSession != InputMode.ModeJapanese || hasConvertedKatakana) return false
        val tail = stringInTail.get()
        val bunsetsu = bunsetsuConversionSession
        val chipState = chipBarState?.takeIf { it.reading == input && isChipBarMode() }
        var learned = false
        when {
            bunsetsu != null && bunsetsu.rawInput == input -> {
                var pos = 0
                val segments = bunsetsu.segments.map { segment ->
                    Triple(pos, pos + segment.reading.length, segment.displayText)
                        .also { pos += segment.reading.length }
                }
                Phase1Diagnostics.resolveTeacherOnCommit(segments, reading = input, implicitRoute = route)
                // Hark案B影評価: 未確定送信でも見えている境界で照合する（既定オフ）。
                if (tail.isEmpty() && bunsetsu.tailText.isEmpty()) {
                    Phase1Diagnostics.finishPauseBoundary(
                        input.length,
                        segments.map { it.second }.filter { it in 1 until input.length }.toSet(),
                        route = "$route/bunsetsu",
                    )
                } else {
                    Phase1Diagnostics.discardPauseBoundary("partial_implicit", seedBaseline = true)
                }
                recordBunsetsuLearning(
                    originalReading = bunsetsu.rawInput,
                    segments = bunsetsu.segments,
                    complete = tail.isEmpty() && bunsetsu.tailText.isEmpty(),
                )
                // 2026-12-29 実機「学習には入るのに変換ミスの記録に残らない」: 文節の区切り直し・選び直しで送ったときは
                // この枝を通り、記録を書いていなかった。チップの状態（最初に出した表記）があればそれと比べて残す。
                if (tail.isEmpty() && bunsetsu.tailText.isEmpty()) {
                    val shownState = chipBarState?.takeIf { it.reading == input }
                    val sent = bunsetsu.segments.joinToString("") { it.displayText }
                    if (shownState != null && sent.isNotEmpty()) recordCorrection(shownState, sent, bunsetsu.segments.let { segs ->
                        var e = 0
                        segs.map { e += it.reading.length; e }
                    })
                }
                learned = true
            }
            chipState != null -> {
                val text = chipBarModel?.commit(chipState).orEmpty()
                if (text.isEmpty()) return false
                Phase1Diagnostics.resolveTeacherOnCommit(
                    chipState.chips.map { Triple(it.start, it.end, it.output) },
                    reading = input,
                    implicitRoute = route,
                )
                if (tail.isEmpty()) {
                    Phase1Diagnostics.finishPauseBoundary(
                        input.length,
                        chipState.chips.map { it.end }
                            .filter { it in 1 until input.length }.toSet(),
                        route = "$route/chip",
                    )
                } else {
                    Phase1Diagnostics.discardPauseBoundary("partial_implicit", seedBaseline = true)
                }
                finishCorrectionDiagnostics(
                    input,
                    edited = ChipBarPresenter.isEdited(chipState) ||
                        text != chipState.whole.primary?.output,
                    route = route,
                )
                recordCorrection(chipState, text)
                recordChipBarLearning(chipState)
                if (tail.isEmpty()) {
                    rememberCommittedTextForReconversion(reading = input, committedText = text)
                }
                learned = true
            }
            isHenkan.get() -> {
                // 変換中で選択中の候補が見えている。学習は通常の確定と同じ経路。
                val candidate = suggestionAdapter?.suggestions?.getOrNull(
                    (suggestionClickNum - 1).coerceAtLeast(0)
                )
                if (candidate != null && candidate.length.toInt() == input.length) {
                    Phase1Diagnostics.resolveTeacherOnCommit(
                        teacherSegmentsOf(candidate, input), reading = input, implicitRoute = route,
                    )
                    if (tail.isEmpty()) {
                        Phase1Diagnostics.finishPauseBoundary(
                            input.length,
                            pauseBoundaryBoundariesOf(candidate, input.length),
                            route = "$route/henkan",
                        )
                    } else {
                        Phase1Diagnostics.discardPauseBoundary(
                            "partial_implicit", seedBaseline = true,
                        )
                    }
                } else {
                    // 境界が特定できない。全体1区間と誤認せず no_boundaries に数える。
                    Phase1Diagnostics.finishPauseBoundary(
                        input.length, null, route = "$route/henkan",
                    )
                }
                withTopRowLearningInput(input) {
                    recordCurrentHenkanCandidateLearning(currentInputModeForSession)
                }
                learned = true
            }
            else -> {
                // チップ方式でないライブ変換: 入力欄に見えている 1 位だけを受け入れる
                // （かなのままのときは候補欄の 1 位を勝手に受け入れたことにしない）。
                val candidate = suggestionAdapter?.suggestions?.firstOrNull {
                    it.length.toInt() == input.length && getCandidateCommitString(it) == lastCandidate
                }
                if (candidate == null || lastCandidate.isNullOrEmpty() ||
                    candidate.type.toInt() in intArrayOf(9, 11, 12, 13, 14, 15, 28, 30) ||
                    candidate.type == CANDIDATE_TYPE_TIME
                ) {
                    return false
                }
                Phase1Diagnostics.resolveTeacherOnCommit(
                    teacherSegmentsOf(candidate, input), reading = input, implicitRoute = route,
                )
                if (tail.isEmpty()) {
                    Phase1Diagnostics.finishPauseBoundary(
                        input.length,
                        pauseBoundaryBoundariesOf(candidate, input.length),
                        route = "$route/live",
                    )
                } else {
                    Phase1Diagnostics.discardPauseBoundary("partial_implicit", seedBaseline = true)
                }
                withTopRowLearningInput(input) {
                    recordCandidateLearning(
                        currentInputMode = currentInputModeForSession,
                        typedOriginalReading = input + tail,
                        typedSegmentReading = input,
                        output = getCandidateCommitString(candidate),
                        candidate = candidate,
                        candidateIndex = 0,
                        complete = tail.isEmpty(),
                        explicitlySelected = false,
                    )
                }
                learned = true
            }
        }
        if (!learned) return false
        if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
        clearComposingGate()
        clearChipBarState()
        clearBunsetsuConversionSession()
        _inputString.update { "" }
        stringInTail.set("")
        return true
    }

    /** 候補の変換区間を教師照合用の (読みの開始, 終了, 表記) にする。区間が読みを覆わなければ全体 1 区間。 */
    private fun teacherSegmentsOf(candidate: Candidate, reading: String): List<Triple<Int, Int, String>> {
        val segments = candidate.conversionSegments
            .map { Triple(it.inputStart, it.inputEnd, it.output) }
            .sortedBy { it.first }
        val covers = segments.isNotEmpty() && segments.first().first == 0 &&
            segments.last().second == reading.length &&
            segments.zipWithNext().all { (a, b) -> a.second == b.first }
        return if (covers) segments else listOf(Triple(0, reading.length, getCandidateCommitString(candidate)))
    }

    /**
     * チップの元の語分割に学習を反映する: 学習した句（チップで直した文全体など）が 1 語で選ばれたとき、覚えている文節に
     * 割り直して区切りを再現する（[LearnedChipSplit]、docs/LEARNING.md「チップ候補欄の学習」）。
     */
    private suspend fun chipSegmentationWithLearning(
        reading: String,
        conversion: List<Candidate>,
        base: ChipSegmentation,
    ): ChipSegmentation {
        val repository = learnedRepositoryForSuggestion() ?: return base
        return try {
            val pieces = withContext(Dispatchers.IO) {
                LearnedChipSplit.piecesFrom(reading, System.currentTimeMillis()) { repository.findCommonPrefixes(it) }
            }
            LearnedChipSplit.patch(reading, conversion, base, pieces)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "chip learned split failed")
            base
        }
    }

    /**
     * 学習で出た表記を利用者が別の表記に選び直したら、その学習の項目を消す（2026-12-29 実機: 学習した「わらわら」を
     * 「笑笑」に 3 回直しても、強化だけで弱める仕組みが無く 4 回目まで「わらわら」が出た）。消すのは選び直した
     * チップの範囲で最初に出した表記が学習辞書にあるときだけ。
     */
    private fun demoteRejectedLearnedWords(state: ChipBarState) {
        val primaryWords = state.whole.primary?.words ?: return
        val rejected = state.chips.filter { it.origin == Chip.Origin.PICKED }.mapNotNull { chip ->
            val inside = primaryWords.filter { it.start >= chip.start && it.end <= chip.end }
            if (inside.isEmpty() || inside.first().start != chip.start || inside.last().end != chip.end) return@mapNotNull null
            val shown = inside.joinToString("") { it.output }
            if (shown == chip.output) null else state.reading.substring(chip.start, chip.end) to shown
        }
        if (rejected.isEmpty()) return
        ioScope.launch {
            for ((reading, shown) in rejected) {
                runCatching { learnRepository.deleteByInputAndOutput(reading, shown) }
                    .onSuccess { n -> if (n > 0) Timber.d("learn: dropped rejected learned word (%d)", n) }
            }
        }
    }

    private fun recordChipBarLearning(state: ChipBarState) {
        if (currentInputModeForSession != InputMode.ModeJapanese || !isLearningWriteEnabled()) {
            conversionLearningSession.cancel()
            return
        }
        recordUserHistoryForChips(state)
        demoteRejectedLearnedWords(state)
        captureLearningSessionLeftContext(state.reading)
        conversionLearningSession.beginIfNeeded(state.reading)
        ChipBarPresenter.learningSessionFragments(state, CHIP_LEARNING_CANDIDATE_SCORE)
            .forEach(conversionLearningSession::record)
        historyLearnedByChips = true
        try {
            persistCompletedLearningSession()
        } finally {
            historyLearnedByChips = false
        }
        recordLearnedBoundaries(state)
    }

    /**
     * 変換ミスの記録（[CorrectionLog]、端末だけ）: 確定する表記が最初に出したチップ（1 位経路）と違えば 1 行残す。
     * 設定でオフ・パスワード欄・学習しない欄・シークレットでは残さない。アプリ名は残さない。
     */
    private fun recordCorrection(state: ChipBarState, text: String, bounds: List<Int>? = null) {
        val model = chipBarModel ?: return
        if (!PreferenceManager.getDefaultSharedPreferences(this).getBoolean(CorrectionLog.PREF_KEY, true)) return
        // 記録は端末だけに残すので、学習しない欄（IME_FLAG_NO_PERSONALIZED_LEARNING）でも残す。パスワード欄・シークレットは残さない。
        if (currentInputType in passwordTypes || isPrivateMode) return
        val initial = try {
            model.chipsOf(state.whole, state.whole.primary)
        } catch (e: Exception) {
            return
        }
        val kind = CorrectionLog.kindOf(
            initialBounds = initial.map { it.end },
            initialText = initial.joinToString("") { it.output },
            bounds = bounds ?: state.chips.map { it.end },
            text = text,
        ) ?: return
        val entry = CorrectionLog.Entry(
            time = System.currentTimeMillis(),
            reading = state.reading,
            shown = initial.joinToString("") { it.output },
            chosen = text,
            kind = kind,
            ctx = ScreenContextStore.contextAppliedFor(state.reading),
            ctxLayers = ScreenContextStore.contextLayersFor(screenContextPackage(), initial.joinToString("") { it.output }, text, System.currentTimeMillis()),
            src = stageSourceFor(state.reading, initial.joinToString("") { it.output }),
            scr = if (screenContextAllowed()) ScreenContextStore.screenTextTail(screenContextPackage(), System.currentTimeMillis()) else "",
            cap = if (screenContextAllowed()) ScreenContextStore.captureStatus(screenContextPackage(), System.currentTimeMillis()) else "",
        )
        ioScope.launch {
            try {
                CorrectionLog.append(File(filesDir, CorrectionLog.FILE_NAME), entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "correction log write failed")
            }
        }
    }

    /**
     * 下の候補一覧（予測・通常の候補）から選んだときも変換ミスとして残す（2026-11-07 端末: 繋がっトンカ を下の 繋がっとんか で
     * 直したのに記録に残らなかった。記録はチップの確定だけだった）。チップ状態がこの読みのときだけ、最初のチップの表記と違えば 一覧。
     */
    private fun recordListCorrection(candidate: Candidate, insertString: String) {
        val state = chipBarState ?: return
        if (insertString.isEmpty() || state.reading != insertString || candidate.string.isEmpty()) return
        if (ChipBarPresenter.isChipCandidate(candidate) || isNecookeyActionCandidate(candidate)) return
        val model = chipBarModel ?: return
        if (!screenContextAllowed()) return
        if (!PreferenceManager.getDefaultSharedPreferences(this).getBoolean(CorrectionLog.PREF_KEY, true)) return
        val shown = try {
            model.chipsOf(state.whole, state.whole.primary).joinToString("") { it.output }
        } catch (e: Exception) {
            return
        }
        if (shown.isEmpty() || shown == candidate.string) return
        val entry = CorrectionLog.Entry(
            time = System.currentTimeMillis(),
            reading = insertString,
            shown = shown,
            chosen = candidate.string,
            kind = CorrectionLog.KIND_LIST,
            ctx = ScreenContextStore.contextAppliedFor(insertString),
            ctxLayers = ScreenContextStore.contextLayersFor(screenContextPackage(), shown, candidate.string, System.currentTimeMillis()),
            src = stageSourceFor(insertString, shown),
            scr = if (screenContextAllowed()) ScreenContextStore.screenTextTail(screenContextPackage(), System.currentTimeMillis()) else "",
            cap = if (screenContextAllowed()) ScreenContextStore.captureStatus(screenContextPackage(), System.currentTimeMillis()) else "",
        )
        ioScope.launch {
            try {
                CorrectionLog.append(File(filesDir, CorrectionLog.FILE_NAME), entry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "correction log write failed")
            }
        }
    }

    /** チップで動かした区切りを「左 2 文字＋右 2 文字」の境目として覚える（[LearnedBoundaries]、IDEAS_NEXT_ACCURACY 5）。 */
    private fun recordLearnedBoundaries(state: ChipBarState) {
        val model = chipBarModel ?: return
        if (state.expanded >= 0) return
        val initial = try {
            model.chipsOf(state.whole, state.whole.primary).map { it.end }
        } catch (e: Exception) {
            Timber.w(e, "chip initial boundaries failed")
            return
        }
        val changed = LearnedBoundaries.shared.record(
            reading = state.reading,
            initialBoundaries = initial,
            committedBoundaries = state.chips.map { it.end },
            now = System.currentTimeMillis(),
        )
        if (changed) saveLearnedBoundaries()
    }

    /** 表示した 1 位の区間（確定履歴の後段が「最初に出したもの」として使う。チップ以外の確定経路用）。 */
    @Volatile private var historyShown: Pair<String, List<UserHistory.Seg>>? = null
    private var historyLearnedByChips = false

    private fun withHistorySegments(
        map: Map<String, List<CandidateConversionSegment>>,
        pick: Candidate?,
    ): Map<String, List<CandidateConversionSegment>> =
        if (pick == null || pick.conversionSegments.isEmpty() || map.containsKey(pick.string)) map
        else map + (pick.string to pick.conversionSegments)

    /** 並べ替えの 1 位に確定履歴の後段をかける（替えたら、その候補の区切りをチップ用の表にも足す）。 */
    /**
     * 確定履歴（表記好み学習を含む）が画面の語を消すか（2026-12-29 実機: 画面に「笑笑」があるのに、学習した「わらわら」に
     * 3 回書き換えられた）。今の 1 位 [top] に画面文脈の語（漢字を含む 2 字以上の連続）があり、履歴の案 [pick] にその語が
     * 無ければ真（＝履歴の書き換えをやめて画面の語を残す）。
     */
    private fun historyDropsScreenWord(top: String, pick: String): Boolean {
        if (top == pick) return false
        val lex = runCatching { screenContextLexicon() }.getOrNull() ?: return false
        val runs = Regex("[\\p{IsHan}々]{1,}[\\p{IsHan}々ぁ-ゖァ-ヺー]*").findAll(top).map { it.value }
        return runs.any { w ->
            w !in pick && (lex.wordBonus(w, includePartnerKana = false) > 0 ||
                w.length >= 2 && lex.wordBonus(w.takeWhile { c -> Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN || c == '々' }, includePartnerKana = false) > 0)
        }
    }

    private fun historyAfterRerank(insertString: String, rerankTop: Candidate, conversion: List<Candidate>): Candidate {
        if (isLearnDictionaryMode != true) return rerankTop
        refreshNotationPreference()
        val source = chipBarSource?.takeIf { it.input == insertString }
        val segs = source?.segmentsByString.orEmpty()
        val pick = UserHistoryStage.rewrite(insertString, listOf(rerankTop) + conversion.filter { it.string != rerankTop.string }) { c ->
            segs[c.string].orEmpty()
        }?.takeUnless { historyDropsScreenWord(rerankTop.string, it.string) } ?: return rerankTop
        if (source != null && !segs.containsKey(pick.string) && pick.conversionSegments.isNotEmpty()) {
            chipBarSource = ChipBarSource(
                input = source.input,
                conversion = source.conversion,
                segmentsByString = withHistorySegments(source.segmentsByString, pick),
                splitPatternByCandidateString = source.splitPatternByCandidateString,
                editorLeftContext = source.editorLeftContext,
            )
        }
        return pick
    }

    /** つなぎ目 2（チップの確定）: 最初に出したチップと確定したチップ。 */
    private fun recordUserHistoryForChips(state: ChipBarState) {
        val model = chipBarModel ?: return
        val initial = try {
            model.chipsOf(state.whole, state.whole.primary)
        } catch (e: Exception) {
            return
        }
        if (USER_HISTORY_CLEAR_CHECK_PER_COMMIT) UserHistoryStage.consumeClearRequest(filesDir)
        // 後続語の影計測（表示しない）: 学習する前に、次に打ったチップが遷移候補にあったか数える。
        if (Phase1Diagnostics.enabled) {
            UserHistoryStage.successorShadow(
                state.reading,
                state.chips.map { UserHistory.Seg(it.start, it.end, it.output) },
            )?.let { shadow ->
                Phase1Diagnostics.recordSuccessorShadow(
                    shadow.total, shadow.hit,
                    shadow.particleTotal, shadow.particleHit,
                    shadow.contentTotal, shadow.contentHit,
                )
            }
        }
        val learned = UserHistoryStage.learn(
            state.reading,
            initial.map { UserHistory.Seg(it.start, it.end, it.output) },
            state.chips.map { UserHistory.Seg(it.start, it.end, it.output) },
            // 利用者が候補タップ・印タップで選んだチップ（自動直しは元の origin に戻すので入らない）。
            explicit = state.chips.filter { it.origin == Chip.Origin.PICKED }
                .map { UserHistory.Seg(it.start, it.end, it.output) },
        )
        if (learned) saveUserHistory()
    }

    /** つなぎ目 2（一覧・文節の確定）: 確定した文節と、その読みで最後に出した 1 位の区間。分からなければ既定の確定として扱う。 */
    private fun recordUserHistoryForFragments(reading: String, fragments: List<Pair<String, String>>) {
        if (reading.isEmpty() || fragments.isEmpty()) return
        var pos = 0
        val committed = fragments.map { (r, o) -> UserHistory.Seg(pos, pos + r.length, o).also { pos += r.length } }
        if (pos != reading.length) return
        val shown = historyShown?.takeIf { it.first == reading }?.second ?: committed
        if (USER_HISTORY_CLEAR_CHECK_PER_COMMIT) UserHistoryStage.consumeClearRequest(filesDir)
        if (Phase1Diagnostics.enabled) {
            UserHistoryStage.successorShadow(reading, committed)?.let { shadow ->
                Phase1Diagnostics.recordSuccessorShadow(
                    shadow.total, shadow.hit,
                    shadow.particleTotal, shadow.particleHit,
                    shadow.contentTotal, shadow.contentHit,
                )
            }
        }
        if (UserHistoryStage.learn(reading, shown, committed)) saveUserHistory()
    }

    private fun loadUserHistory() {
        ioScope.launch {
            try {
                if (!UserHistoryStage.consumeClearRequest(filesDir)) {
                    UserHistoryStage.loadFrom(File(filesDir, UserHistoryStage.FILE_NAME))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "loading user history failed")
            }
        }
    }

    /** 確定履歴に未保存の変更がある（h1213 N2）。 */
    private val userHistoryDirty = java.util.concurrent.atomic.AtomicBoolean(false)
    /** 確定履歴のファイルを書くのは 1 本だけ（同じ .tmp に 2 本が同時に書くと壊れる）。 */
    private val userHistorySaveLock = Any()
    /** 遅れて書く仕事が 1 本予約済み。書く直前に下ろすので、下ろした後の変更は次の仕事が書く。 */
    private val userHistorySaveScheduled = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 確定履歴を保存する。[USER_HISTORY_SAVE_DEBOUNCE_ENABLED] なら印を付けて [USER_HISTORY_SAVE_DEBOUNCE_MS] 後に 1 回だけ書く
     * （確定が続いても数秒に 1 回、書き込みは常に 1 本）。キーボードを閉じたとき・onDestroy では [flushUserHistory] ですぐ書く。
     */
    private fun saveUserHistory() {
        if (!USER_HISTORY_SAVE_DEBOUNCE_ENABLED) {
            ioScope.launch {
                try {
                    UserHistoryStage.saveTo(File(filesDir, UserHistoryStage.FILE_NAME))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.w(e, "saving user history failed")
                }
            }
            return
        }
        userHistoryDirty.set(true)
        if (!userHistorySaveScheduled.compareAndSet(false, true)) return
        val dir = filesDir
        ioScope.launch {
            try {
                delay(USER_HISTORY_SAVE_DEBOUNCE_MS)
            } finally {
                userHistorySaveScheduled.set(false)
            }
            writeUserHistoryIfDirty(dir)
        }
    }

    /** 未保存の変更があれば今すぐ書く（ioScope が止まっていても書けるよう別スレッド）。 */
    private fun flushUserHistory() {
        if (!USER_HISTORY_SAVE_DEBOUNCE_ENABLED || !userHistoryDirty.get()) return
        val dir = filesDir
        Thread({ writeUserHistoryIfDirty(dir) }, "user-history-flush").start()
    }

    private fun writeUserHistoryIfDirty(dir: File) {
        synchronized(userHistorySaveLock) {
            if (!userHistoryDirty.getAndSet(false)) return
            try {
                // 設定画面の「学習をすべて削除」の印（確定ごとには見ない、h1213 N7）。古い履歴で書き戻さない。
                if (!USER_HISTORY_CLEAR_CHECK_PER_COMMIT) UserHistoryStage.consumeClearRequest(dir)
                UserHistoryStage.saveTo(File(dir, UserHistoryStage.FILE_NAME))
            } catch (e: Exception) {
                Timber.w(e, "saving user history failed")
            }
        }
    }

    private fun loadLearnedBoundaries() {
        ioScope.launch {
            try {
                val file = File(filesDir, LEARNED_BOUNDARIES_FILE)
                if (file.exists()) LearnedBoundaries.shared.loadFrom(file.readText())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "loading learned boundaries failed")
            }
        }
    }

    private fun saveLearnedBoundaries() {
        val text = LearnedBoundaries.shared.serialize()
        ioScope.launch {
            try {
                val file = File(filesDir, LEARNED_BOUNDARIES_FILE)
                val temporary = File(filesDir, "$LEARNED_BOUNDARIES_FILE.tmp")
                temporary.writeText(text)
                if (!temporary.renameTo(file)) {
                    file.writeText(text)
                    temporary.delete()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "saving learned boundaries failed")
            }
        }
    }

    /** Main. 上段のチップ列（候補 RecyclerView の上に重ねる。出している間は下の候補を透明にする）。 */
    /**
     * 入力中に入力欄をタップしたとき（[onUpdateSelection]）。
     * - 入力中の文字の外: 見えている変換をそのまま確定して、タップした所にカーソル。
     * - 入力中の文字の中: 読みのその位置にカーソル（左右キーで動かすのと同じ、カーソルより後ろは [stringInTail]）。
     *   かなが見えていれば字の位置どおり。変換が見えていればチップ（文節）の境目に寄せる（チップの中がかなならその字）。
     *   対応が取れないときはカーソルを末尾に戻す（従来どおり）。
     */
    private fun handleComposingTap(tapPos: Int, compStart: Int, compEnd: Int) {
        if (selectMode.value || isBunsetsuCursorMoveSessionActive()) {
            setSelection(compEnd, compEnd)
            return
        }
        if (tapPos < compStart || tapPos > compEnd) {
            scope.launch {
                chipBarOpMutex.withLock { }
                val input = inputString.value
                if (input.isEmpty() && stringInTail.get().isEmpty()) return@launch
                // 確定で入力中の文字は同じ長さのまま確定するので、タップした位置はずれない
                if (!commitChipBar(input, requireTouched = true)) {
                    stringInTail.set("")
                    finishInputEnterKey()
                }
                setSelection(tapPos, tapPos)
            }
            return
        }
        if (isHenkan.get()) {
            setSelection(compEnd, compEnd)
            return
        }
        val input = inputString.value
        val tail = stringInTail.get()
        val reading = input + tail
        val shown = runCatching {
            getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()
                ?.let { t -> if (compEnd <= t.length) t.substring(compStart, compEnd) else null }
        }.getOrNull()
        val k = tapPos - compStart
        val state = chipBarState
        val readingPos: Int? = when {
            shown == null || reading.isEmpty() -> null
            shown == reading -> k
            tail.isEmpty() && state != null && state.reading == input && shown == state.text -> {
                var out = 0
                var pos: Int? = null
                for (chip in state.chips) {
                    val len = chip.output.length
                    if (k <= out + len) {
                        val chipReading = input.substring(chip.start, chip.end)
                        pos = when {
                            chip.output == chipReading -> chip.start + (k - out)
                            k - out <= len / 2 -> chip.start
                            else -> chip.end
                        }
                        break
                    }
                    out += len
                }
                pos
            }
            else -> null
        }
        if (readingPos == null || readingPos == input.length) {
            setSelection(compEnd, compEnd)
            return
        }
        val r = readingPos.coerceIn(0, reading.length)
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        suggestionClickNum = 0
        stringInTail.set(reading.substring(r))
        if (r == 0) {
            _inputString.update { "" }
            setSuggestionAdapterSuggestionsOnMain(emptyList())
            setComposingText(reading, 1)
        } else {
            _inputString.update { reading.substring(0, r) }
        }
    }

    /** 広げるボタンの元の縦の制約（上段の右端）。かなボタンを出す間だけ下段の右端へ下ろし、消すときに戻す。 */
    private var necookeyVisibilityOriginalBottomToBottom: Int? = null

    /**
     * 上段の右端に「かな」（入力中の読みをかなのまま確定 = ライブ変換の逃げ道）を出し、広げるボタンを下段の右端へ下ろす。
     * 上段の確定ボタン（✓）はチップ列の右端なので、かなの左に来る。2 段バーが出ていないときは元の配置。
     */
    private fun syncNecookeyKanaButton(binding: MainLayoutBinding, show: Boolean) {
        val kana = binding.necookeyKanaButton ?: return
        val vis = binding.suggestionVisibility
        val list = binding.suggestionRecyclerView
        val wantVisible = if (show) View.VISIBLE else View.GONE
        val visParams = vis.layoutParams as? ConstraintLayout.LayoutParams ?: return
        val listParams = list.layoutParams as? ConstraintLayout.LayoutParams ?: return
        if (show) {
            if (kana.visibility != wantVisible) {
                kana.visibility = wantVisible
            }
            if (visParams.topToTop != R.id.necookey_prediction_row) {
                if (necookeyVisibilityOriginalBottomToBottom == null) {
                    necookeyVisibilityOriginalBottomToBottom = visParams.bottomToBottom
                }
                visParams.topToTop = R.id.necookey_prediction_row
                visParams.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
                visParams.topMargin = applicationContext.dpToPx(1)
                vis.layoutParams = visParams
            }
            if (listParams.endToStart != R.id.necookey_kana_button) {
                listParams.endToStart = R.id.necookey_kana_button
                list.layoutParams = listParams
            }
        } else {
            if (kana.visibility != wantVisible) kana.visibility = wantVisible
            if (visParams.topToTop == R.id.necookey_prediction_row) {
                visParams.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                visParams.bottomToBottom = necookeyVisibilityOriginalBottomToBottom
                    ?: ConstraintLayout.LayoutParams.UNSET
                necookeyVisibilityOriginalBottomToBottom = null
                visParams.topMargin = applicationContext.dpToPx(8)
                vis.layoutParams = visParams
            }
            if (listParams.endToStart != R.id.suggestion_visibility) {
                listParams.endToStart = R.id.suggestion_visibility
                list.layoutParams = listParams
            }
        }
    }

    /**
     * 「かな」: 入力中の読み（カーソルより後ろの読みも含む）を、変換せずかなのまま確定する。
     * チップ操作（候補の差し替え・再変換）が走っていれば終わってから（確定ボタンと同じ Mutex に並ぶ）。学習はしない。
     */
    private fun commitKanaAsIs() {
        scope.launch {
            chipBarOpMutex.withLock { }
            val input = inputString.value
            val tail = stringInTail.get()
            val text = input + tail
            if (text.isEmpty()) return@launch
            Phase1Diagnostics.resolveTeacherOther(reading = input)
            // かな確定は境界を受け入れたことにならない。間隔は基準作りにだけ使う。
            Phase1Diagnostics.discardPauseBoundary("kana", seedBaseline = true)
            finishCorrectionDiagnostics(input, edited = true, route = "kana")
            if (Phase1Diagnostics.enabled) ioScope.launch { writePhase1DiagnosticsFile() }
            _inputString.update { "" }
            stringInTail.set("")
            beginBatchEdit()
            try {
                commitText(text, 1)
            } finally {
                endBatchEdit()
            }
            clearChipBarState()
            clearSuggestionStateAfterCommit()
            resetFlagsEnterKeyNotHenkan()
            setCursorLeftAfterCommitPair(input)
        }
    }

    private fun syncNecookeyChipStrip(binding: MainLayoutBinding, rowShown: Boolean) {
        val strip = binding.necookeyChipStrip
        val state = chipBarState
        // ちらつき対策: 変換中は前のチップ列を出したままにし、タップだけ止める。
        val show = rowShown && isChipBarMode() && state != null && inputString.value.isNotEmpty()
        // 古いチップ列のタップは runChipBarOp 側の読み一致で止まる。isEnabled は切り替えない。
        if (!show) {
            if (strip.visibility != View.GONE) strip.visibility = View.GONE
            if (binding.suggestionRecyclerView.alpha != 1f) binding.suggestionRecyclerView.alpha = 1f
            return
        }
        if (strip.listener == null) strip.listener = chipStripListener
        val colors = resolveCandidatePanelColors()
        // 同じ状態・同じ色なら再描画しない（更新のたびの setData がチカチカになる）。
        val renderKey = listOf<Any?>(state, colors.candidate, colors.text, colors.selection, colors.selectionText)
        if (lastChipStripRenderKey != renderKey) {
            lastChipStripRenderKey = renderKey
            strip.setColors(Color.TRANSPARENT, colors.candidate, colors.text, colors.selection, colors.selectionText)
            strip.setData(ChipBarPresenter.strip(state))
        }
        if (binding.suggestionRecyclerView.alpha != 0f) binding.suggestionRecyclerView.alpha = 0f
        if (strip.visibility != View.VISIBLE) strip.visibility = View.VISIBLE
    }

    private val chipRowItemSpacing = object : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(
            outRect: android.graphics.Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State,
        ) {
            val px = applicationContext.dpToPx(3)
            outRect.left = px
            outRect.right = px
        }
    }

    /** チップ方式の下段はピル形（候補の背景を丸く塗り、区切り線を消して少し離す）。従来の2段表示では元に戻す。 */
    private fun syncChipPredictionRowStyle(
        row: RecyclerView,
        adapter: SuggestionAdapter,
        colors: com.kazumaproject.markdownhelperkeyboard.ime_service.composing_guide.CandidatePanelColors,
    ) {
        if (isChipBarMode()) {
            val fill = colors.candidate.takeIf { Color.alpha(it) >= 16 }
                ?: ColorUtils.setAlphaComponent(colors.text, 0x22)
            adapter.setCandidateItemColors(fill, colors.pressed, 18f)
            adapter.setCandidateDividerColor(Color.TRANSPARENT)
            if (!chipStripDecorated) {
                row.addItemDecoration(chipRowItemSpacing)
                chipStripDecorated = true
            }
        } else {
            adapter.setCandidateItemColors(null, null)
            adapter.setCandidateDividerColor(null)
            if (chipStripDecorated) {
                row.removeItemDecoration(chipRowItemSpacing)
                chipStripDecorated = false
            }
        }
    }

    private suspend fun setCandidatesEnglishKana(
        insertString: String,
        token: CandidateRequestToken,
    ) {
        beginRerankRequest()
        val candidates = getSuggestionListEnglishKana(insertString)
        val filtered = if (stringInTail.get().isNotEmpty()) {
            candidates.filter { it.length.toInt() == insertString.length }
        } else {
            candidates
        }
        val displayedCandidates = filtered
        if (!shouldApplyCandidateResult(insertString, token)) {
            return
        }
        if (!suppressSuggestions) {
            updateSuggestionAdaptersOnMain(
                candidates = displayedCandidates,
                insertString = insertString,
                token = token,
            )
        }

        if (shouldStartLiveConversion(insertString) && !hasConvertedKatakana) {
            if (!shouldApplyCandidateResult(insertString, token)) {
                return
            }
            if (!applyFirstSuggestionOnMainIfCurrent(
                    insertString = insertString,
                    candidate = filtered.firstOrNull()
                )
            ) {
                return
            }
        }
    }

    private suspend fun getSuggestionListOriginal(
        insertString: String,
        mainView: MainLayoutBinding,
        token: CandidateRequestToken,
    ): List<Candidate> {
        val resultFromUserDictionary = if (isUserDictionaryEnable == true) {
            withContext(Dispatchers.IO) {
                val prefixMatchNumber = (userDictionaryPrefixMatchNumber ?: 2) - 1
                if (insertString.length <= prefixMatchNumber) return@withContext emptyList<Candidate>()
                userDictionaryRepository.searchByReadingPrefixSuspend(
                    prefix = insertString, limit = userDictionaryPredictionCandidateLimit
                ).map {
                    Candidate(
                        string = it.word,
                        type = CANDIDATE_TYPE_USER_DICTIONARY,
                        length = (it.reading.length).toUByte(),
                        score = it.posScore
                    )
                }.sortedWith(userDictionaryExactFirst(insertString))
            }
        } else {
            emptyList()
        }


        val suggestionLearnRepository = learnedRepositoryForSuggestion()
        val resultFromLearnDictionary =
            if (enablePredictionSearchLearnDictionaryPreference == true &&
                suggestionLearnRepository != null
            ) {
                withContext(Dispatchers.IO) {
                    val prefixMatchNumber = (learnPredictionPreference ?: 2) - 1
                    if (insertString.length <= prefixMatchNumber) return@withContext emptyList<Candidate>()
                    suggestionLearnRepository.predictiveSearchByInput(
                        prefix = insertString, limit = learnDictionaryPredictionCandidateLimit
                    ).map {
                        Candidate(
                            string = it.out,
                            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
                            length = (it.input.length).toUByte(),
                            score = it.score,
                            yomi = it.input,
                        )
                    }
                }
            } else {
                emptyList()
            }

        val ngWords: List<NgWord> =
            if (isNgWordEnable == true) ngWordsList.value else emptyList()

        val coreResult = withContext(kanaKanjiConversionDispatcher) {
            queryKanaKanjiCore(
                input = insertString,
                mode = CandidateQueryMode.NO_TAB_DEFAULT,
                learnRepository = suggestionLearnRepository,
            )
        }
        val engineResult = coreResult.bunsetsuResult
        val engineCandidates = coreResult.candidates

        val result = if (conversionCandidatesRomajiEnablePreference == true) {
            val romajiConversionResultList: List<Candidate> = withContext(Dispatchers.Default) {
                getRomajiCandidates(insertString = insertString)
            }
            resultFromLearnDictionary + resultFromUserDictionary + engineCandidates + romajiConversionResultList
        } else {
            resultFromLearnDictionary + resultFromUserDictionary + engineCandidates
        }

        val filteredCandidates = result.filter { candidate ->
            !NgWordMatcher.matchesAny(insertString, candidate.string, ngWords)
        }.withoutHentaiganaCandidatesIfNeeded().distinctBy { it.string }

        val orderedCandidates = applyMergedCandidateOrder(
            input = insertString,
            candidates = filteredCandidates,
            candidateSegmentsByString = coreResult.candidateSegmentsByString,
        )

        if (candidateRequestTracker.isCurrent(token)) {
            updateBunsetsuStateAfterCandidateMerge(
                input = insertString,
                mergedCandidates = orderedCandidates,
                engineResult = engineResult,
                candidateSegments = coreResult.candidateSegmentsByString,
            )
        }

        return orderedCandidates
    }

    /**
     * [skipEnginePrediction] が true のときはエンジンの予測クエリ（全文ラティス）を
     * 回さず、ユーザー辞書・学習・履歴・ローマ字の安い予測だけ返す（長文高速化、
     * 2段バーが20字超で使う）。既定 false では従来どおりで他モードは不変。
     */
    private suspend fun getSuggestionList(
        insertString: String,
        mainView: MainLayoutBinding,
        token: CandidateRequestToken? = null,
        skipEnginePrediction: Boolean = false,
    ): List<Candidate> = measureDebugStage("IMEService.getSuggestionList") { coroutineScope {
        // These lookups do not depend on one another. Starting them together moves Room and
        // template latency under the converter's CPU time instead of paying it serially first.
        val userDictionaryDeferred = async(Dispatchers.IO) {
            if (isUserDictionaryEnable == true) {
                measureDebugStage("IMEService.getSuggestionList.userDictionary") {
                    val prefixMatchNumber = (userDictionaryPrefixMatchNumber ?: 2) - 1
                    if (insertString.length <= prefixMatchNumber) {
                        emptyList()
                    } else {
                        val revision = userDictionaryRepository.conversionRevision
                        val limit = userDictionaryPredictionCandidateLimit
                        userDictionaryRepository.searchByReadingPrefixSuspend(
                            prefix = insertString,
                            limit = limit,
                        ).map {
                            Candidate(
                                string = it.word,
                                type = CANDIDATE_TYPE_USER_DICTIONARY,
                                length = it.reading.length.toUByte(),
                                score = it.posScore,
                            )
                        }.sortedWith(userDictionaryExactFirst(insertString)).also { list ->
                            if (token != null) lastUserDictionaryPrefixLookup = UserDictionaryPrefixLookup(token, insertString, revision, limit, list)
                        }
                    }
                }
            } else {
                emptyList()
            }
        }

        val suggestionLearnRepository = learnedRepositoryForSuggestion()
        val learnDictionaryDeferred = async(Dispatchers.IO) {
            // UserHistoryStage が有効なら下で結果を捨てるので、学習辞書の予測（Room）は引かない（lean-1211）。
            if (!UserHistoryStage.enabled &&
                enablePredictionSearchLearnDictionaryPreference == true &&
                suggestionLearnRepository != null
            ) {
                measureDebugStage("IMEService.getSuggestionList.learnDictionary") {
                    val prefixMatchNumber = (learnPredictionPreference ?: 2) - 1
                    if (insertString.length <= prefixMatchNumber) {
                        emptyList()
                    } else {
                        suggestionLearnRepository.predictiveSearchByInput(
                            prefix = insertString,
                            limit = learnDictionaryPredictionCandidateLimit,
                        ).map {
                            Candidate(
                                string = it.out,
                                type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
                                length = (it.input.length).toUByte(),
                                score = it.score,
                                yomi = it.input,
                            )
                        }
                    }
                }
            } else {
                emptyList()
            }
        }

        val ngWords: List<NgWord> = measureDebugStage("IMEService.getSuggestionList.ngWordSnapshot") {
            if (isNgWordEnable == true) ngWordsList.value else emptyList()
        }

        val coreResultDeferred = if (skipEnginePrediction) {
            async { KanaKanjiQueryResult(candidates = emptyList()) }
        } else {
            async(kanaKanjiConversionDispatcher) {
                measureDebugStage("IMEService.getSuggestionList.kanaKanjiEngine") {
                    queryKanaKanjiCore(
                        input = insertString,
                        mode = CandidateQueryMode.PREDICTION,
                        learnRepository = suggestionLearnRepository,
                    )
                }
            }
        }
        val coreResult = coreResultDeferred.await()
        val resultFromUserDictionary = userDictionaryDeferred.await()
        // 確定履歴の予測（つなぎ目 5）: 層が有効なら学習辞書の予測の代わりに、履歴予測を複数件（頻度・新しさ順）出す。
        val resultFromLearnDictionary = learnDictionaryDeferred.await().let { legacy ->
            if (UserHistoryStage.enabled) {
                if (isLearnDictionaryMode == true) UserHistoryStage.predictionCandidates(insertString) else emptyList()
            } else {
                legacy
            }
        }
        val engineResult = coreResult.bunsetsuResult
        val engineCandidates = coreResult.candidates
        engineResult?.let {
            Timber.d("handleJapaneseModeSpaceKeyWithBunsetsu: ${it.primarySplitPositions} ${isHenkan.get()} $ngWords $insertString ${it.splitPatterns}")
        }
        val result = if (conversionCandidatesRomajiEnablePreference == true) {
            val romajiConversionResultList: List<Candidate> =
                measureDebugStage("IMEService.getSuggestionList.romajiCandidates") {
                    withContext(Dispatchers.Default) {
                        getRomajiCandidates(insertString = insertString)
                    }
                }
            resultFromLearnDictionary + resultFromUserDictionary + engineCandidates + romajiConversionResultList
        } else {
            resultFromLearnDictionary + resultFromUserDictionary + engineCandidates
        }
        val filteredCandidates = measureDebugStage("IMEService.getSuggestionList.ngWordFilterDistinct") {
            result.filter { candidate ->
                !NgWordMatcher.matchesAny(insertString, candidate.string, ngWords)
            }.withoutHentaiganaCandidatesIfNeeded().distinctBy { it.string }
        }

        val orderedCandidates = applyMergedCandidateOrder(
            input = insertString,
            candidates = filteredCandidates,
            candidateSegmentsByString = coreResult.candidateSegmentsByString,
        )

        // エンジン省略時は文節状態に触らない（直後の変換が上書きする。空結果で
        // 消すと変換が終わるまでの間、文節状態が空になってしまう）。
        if (!skipEnginePrediction && (token == null || candidateRequestTracker.isCurrent(token))) {
            updateBunsetsuStateAfterCandidateMerge(
                input = insertString,
                mergedCandidates = orderedCandidates,
                engineResult = engineResult,
                candidateSegments = coreResult.candidateSegmentsByString,
            )
        }

        orderedCandidates
    } }

    /** 画面文脈を使ってよい入力欄か（パスワード・シークレット（学習しない）欄は使わない、記録もしない）。 */
    private fun screenContextAllowed(): Boolean {
        val info = currentInputEditorInfo ?: return false
        if (currentInputType in passwordTypes || isPrivateMode) return false
        return (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
    }

    private fun screenContextPackage(): String = currentInputEditorInfo?.packageName.orEmpty()

    /**
     * 変換（ラティス）で使う画面文脈の語の集合（[ContextLexicon]、2026-11-15）。使えない欄・文脈なしなら null。
     * 語の集合は文脈が変わったときだけ作り直す（[ScreenContextStore.lexicon]）。リランカーへの加点（ScreenContextBonus）は
     * ラティスの加点と二重になるので使わない。
     */
    private fun screenContextLexicon(): ContextLexicon? =
        if (screenContextAllowed()) ScreenContextStore.lexicon(screenContextPackage(), System.currentTimeMillis()) else null

    /**
     * カーソル前（変換中の [composingLength] 字を除く）と後を最大 200 字ずつ読み、使える欄なら記録する。カーソル前を返す。
     * [clean] = 変換中の文字列が無いときに読んだ（[ScreenContextStore.recordEditor]: 変換中の読み取りで上書きしない）。
     */
    private suspend fun captureScreenContext(inputConnection: InputConnection?, composingLength: Int, clean: Boolean = false): String =
        captureScreenContextWithRaw(inputConnection, composingLength, clean).first

    /** [captureScreenContext] と同じ。読んだカーソル前の文字列（変換中を除く前）も返す。 */
    private suspend fun captureScreenContextWithRaw(
        inputConnection: InputConnection?,
        composingLength: Int,
        clean: Boolean = false,
    ): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val ic = inputConnection ?: return@withContext "" to ""
            val n = ScreenContextStore.EDITOR_CHARS
            val raw = ic.getTextBeforeCursor(n + composingLength, 0)?.toString().orEmpty()
            val before = raw.dropLast(composingLength)
            if (screenContextAllowed()) {
                val after = ic.getTextAfterCursor(n, 0)?.toString().orEmpty()
                ScreenContextStore.recordEditor(screenContextPackage(), before, after, System.currentTimeMillis(), clean = clean)
            }
            before to raw
        }

    private var cleanEditorCaptureJob: Job? = null

    /**
     * 変換中でないときに入力欄の前後を読む（onStartInputView・onUpdateSelection、最後の 1 回だけ）。読む前にもう一度
     * 変換中でないことを確かめる（読みかけで打ち始めたら読まない。そのときは変換の前の [ensureEditorContextBeforeLattice]）。
     */
    private fun scheduleCleanEditorCapture() {
        if (!screenContextAllowed()) return
        cleanEditorCaptureJob?.cancel()
        cleanEditorCaptureJob = scope.launch {
            if (inputString.value.isNotEmpty() || stringInTail.get().isNotEmpty()) return@launch
            val ic = currentInputConnection ?: return@launch
            try {
                captureScreenContext(ic, 0, clean = inputString.value.isEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "screen-context: editor capture failed")
            }
        }
    }

    /**
     * 変換（ラティス）の前に、入力欄の前後の記録があることを確かめる。変換中でないときの正確な記録（[scheduleCleanEditorCapture]）が
     * あれば何もしない。無ければ（読み取りが間に合わなかった・IC が無かった）ここで読む（変換中の文字列を差し引く読み方）。
     * 速く打ったときにどのキーの処理も [shouldApplyCandidateResult] で途中で戻り、最後の変換まで文脈が無いままになるのを防ぐ。
     */
    private suspend fun ensureEditorContextBeforeLattice(insertString: String) {
        if (!screenContextAllowed()) return
        if (ScreenContextStore.hasCleanEditor(screenContextPackage(), System.currentTimeMillis())) return
        try {
            val (ic, composing) = withContext(Dispatchers.Main.immediate) {
                currentInputConnection to if (isLiveConversionEnable == true) {
                    lastCandidate?.length ?: insertString.length
                } else {
                    insertString.length
                }
            }
            captureScreenContext(ic, composing)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "screen-context: editor capture before lattice failed")
        }
    }

    /** リランカーに渡す「文脈の語か」（[SumireLmGate.keepContextWordTop]）。文脈なしなら null。 */
    private fun contextWordPredicate(): ((String) -> Boolean)? {
        val lex = screenContextLexicon() ?: return null
        return { t -> lex.wordBonus(t) > 0 }
    }

    private suspend fun getLeftContext(
        inputConnection: InputConnection?,
        inputLength: Int,
    ): String = withContext(Dispatchers.IO) {
        val ic = inputConnection ?: return@withContext ""
        val lengthToGetTextBeforeCursor = (8 + inputLength).coerceAtMost(64)
        // カーソル前のテキストを取得
        val charSequence = ic.getTextBeforeCursor(lengthToGetTextBeforeCursor, 0)
        val text = charSequence?.toString() ?: ""

        Timber.d("getLeftContext: inputLength [$inputLength] text: [$text]")
        // 改行記号 '\n' があれば、それより後ろの部分だけを返す。
        // 改行がない場合は、テキスト全体が返されます。
        text.substringAfterLast('\n')
    }

    /** 1 打鍵内のユーザー辞書の前方一致の結果（予測 → 変換で同じ問い合わせを 2 回引かない、lean-1211）。 */
    private class UserDictionaryPrefixLookup(
        val token: CandidateRequestToken,
        val input: String,
        val revision: Long,
        val limit: Int,
        val result: List<Candidate>,
    )
    @Volatile private var lastUserDictionaryPrefixLookup: UserDictionaryPrefixLookup? = null

    private suspend fun getSuggestionListWithoutPrediction(
        insertString: String,
        token: CandidateRequestToken,
        nBestOverride: Int? = null,
        coreResultSink: ((KanaKanjiQueryResult) -> Unit)? = null,
    ): List<Candidate> = coroutineScope {
        // 補助候補（ユーザー辞書・学習辞書・ローマ字）の取得を変換エンジンと並行させる。
        // 以前はユーザー辞書 → 学習辞書を直列に引いてからエンジンを起動していたため、
        // 毎打鍵、エンジン開始前に Room の待ち時間が上乗せされていた
        // （getSuggestionList 側は既に並行化されている）。候補の内容・順序は不変。
        // 同じ打鍵の予測（getSuggestionList）で同じ読み・同じ件数・ユーザー辞書の版が同じなら、その結果をそのまま使う（lean-1211）。
        val sharedUserDictionary = lastUserDictionaryPrefixLookup?.takeIf {
            it.token === token && it.input == insertString &&
                it.revision == userDictionaryRepository.conversionRevision &&
                it.limit == userDictionaryPredictionCandidateLimit
        }
        val userDictionaryDeferred = async(Dispatchers.IO) {
            if (isUserDictionaryEnable == true) {
                if (sharedUserDictionary != null) sharedUserDictionary.result
                else {
                    val prefixMatchNumber = (userDictionaryPrefixMatchNumber ?: 2) - 1
                    if (insertString.length <= prefixMatchNumber) {
                        emptyList()
                    } else {
                        userDictionaryRepository.searchByReadingPrefixSuspend(
                            prefix = insertString, limit = userDictionaryPredictionCandidateLimit
                        ).map {
                            Candidate(
                                string = it.word,
                                type = CANDIDATE_TYPE_USER_DICTIONARY,
                                length = (it.reading.length).toUByte(),
                                score = it.posScore
                            )
                        }.sortedWith(userDictionaryExactFirst(insertString))
                    }
                }
            } else {
                emptyList()
            }
        }

        val suggestionLearnRepository = learnedRepositoryForSuggestion()
        val learnDictionaryDeferred = async(Dispatchers.IO) {
            if (enablePredictionSearchLearnDictionaryPreference == true &&
                suggestionLearnRepository != null
            ) {
                val prefixMatchNumber = (learnPredictionPreference ?: 2) - 1
                if (insertString.length <= prefixMatchNumber) {
                    emptyList()
                } else {
                    suggestionLearnRepository.predictiveSearchByInput(
                        prefix = insertString, limit = learnDictionaryPredictionCandidateLimit
                    ).map {
                        Candidate(
                            string = it.out,
                            type = CANDIDATE_TYPE_LEARNED_DICTIONARY,
                            length = (it.input.length).toUByte(),
                            score = it.score,
                            yomi = it.input,
                        )
                    }
                }
            } else {
                emptyList()
            }
        }

        val romajiDeferred = async(Dispatchers.Default) {
            if (conversionCandidatesRomajiEnablePreference == true) {
                getRomajiCandidates(insertString = insertString)
            } else {
                emptyList()
            }
        }

        val ngWords: List<NgWord> =
            if (isNgWordEnable == true) ngWordsList.value else emptyList()
        val coreResultDeferred = async(kanaKanjiConversionDispatcher) {
            queryKanaKanjiCore(
                input = insertString,
                mode = CandidateQueryMode.CONVERSION,
                learnRepository = suggestionLearnRepository,
                nOverride = nBestOverride,
            )
        }
        val coreResult = coreResultDeferred.await()
        coreResultSink?.invoke(coreResult)
        val resultFromUserDictionary = userDictionaryDeferred.await()
        val resultFromLearnDictionary = learnDictionaryDeferred.await()
        val engineResult = coreResult.bunsetsuResult
        val engineCandidates = coreResult.candidates

        val result = resultFromLearnDictionary + resultFromUserDictionary +
            engineCandidates + romajiDeferred.await()

        val filteredCandidates = result.filter { candidate ->
            !NgWordMatcher.matchesAny(insertString, candidate.string, ngWords)
        }.withoutHentaiganaCandidatesIfNeeded().distinctBy { it.string }

        val orderedCandidates = applyMergedCandidateOrder(
            input = insertString,
            candidates = filteredCandidates,
            candidateSegmentsByString = coreResult.candidateSegmentsByString,
        )

        if (candidateRequestTracker.isCurrent(token)) {
            updateBunsetsuStateAfterCandidateMerge(
                input = insertString,
                mergedCandidates = orderedCandidates,
                engineResult = engineResult,
                candidateSegments = coreResult.candidateSegmentsByString,
            )
        }

        orderedCandidates
    }

    private fun shouldCollectCandidateRubySegments(): Boolean =
        isLiveConversionEnable == true && showLiveConversionCandidateYomi &&
            appPreference.live_conversion_candidate_yomi_mode == AppPreference.CANDIDATE_YOMI_MODE_RUBY

    private suspend fun applyMergedCandidateOrder(
        input: String,
        candidates: List<Candidate>,
        candidateSegmentsByString: Map<String, List<CandidateConversionSegment>> = emptyMap(),
    ): List<Candidate> {
        val promotedCandidates = measureDebugStage("IMEService.exactInputPromotion") {
            ExactInputCandidatePromotionPolicy.promote(
                input = input,
                candidates = candidates,
            )
        }
        return promotedCandidates
    }

    private suspend fun getSuggestionListEnglishKana(
        insertString: String,
    ): List<Candidate> {
        val engineCandidates = withContext(kanaKanjiConversionDispatcher) {
            queryKanaKanjiCore(
                input = insertString,
                mode = CandidateQueryMode.EISUKANA,
                learnRepository = null,
            ).candidates
        }
        return engineCandidates.withoutHentaiganaCandidatesIfNeeded().distinctBy { it.string }
    }

    private suspend fun queryKanaKanjiCore(
        input: String,
        mode: CandidateQueryMode,
        learnRepository: LearnRepository?,
        nOverride: Int? = null,
    ): KanaKanjiQueryResult {
        val engine = awaitKanaKanjiEngineOrNull()
            ?: return KanaKanjiQueryResult(candidates = emptyList())
        awaitSystemUserDictionaryLoad()
        awaitDictionaryErrataLoad()
        val session = kanaKanjiConversionSession ?: KanaKanjiConversionSession(engine).also {
            kanaKanjiConversionSession = it
        }
        val result = session.query(
            KanaKanjiQueryRequest(
                input = input,
                mode = mode,
                bunsetsuSeparation = true,
                n = nOverride ?: nBest ?: 4,
                mozcUtPersonName = mozcUTPersonName,
                mozcUtPlaces = mozcUTPlaces,
                mozcUtWiki = mozcUTWiki,
                mozcUtNeologd = mozcUTNeologd,
                mozcUtWeb = mozcUTWeb,
                userDictionaryRepository = userDictionaryRepository,
                learnRepository = learnRepository,
                beamWidth = conversionBeamWidth,
                predictionConfig = predictionConfig,
                collectCandidateSegments = true, // bunsetsu cursor-move session is always on (S3)
            ).also { lastKanaKanjiQueryRequest = it }
        )
        // Attach the path before merging other sources, which can have the same display
        // text but a different reading. Each async result retains its own correspondence.
        return if (shouldCollectCandidateRubySegments()) {
            result.copy(candidates = result.candidates.map { candidate ->
                val segments = result.candidateSegmentsByString[candidate.string].orEmpty()
                if (segments.isEmpty()) candidate else candidate.copy(conversionSegments = segments)
            })
        } else result
    }

    private fun List<Candidate>.withoutHentaiganaCandidatesIfNeeded(): List<Candidate> {
        if (!suppressHentaiganaCandidates) return this
        return filterNot { it.string.containsHentaigana() }
    }

    private fun getRomajiCandidates(insertString: String): List<Candidate> {
        val romaji = romajiConverter?.hiraganaToRomaji(insertString) ?: return emptyList()
        return buildRomajiCandidates(
            readingLength = insertString.length,
            romaji = romaji
        )
    }

    /**
     * カーソル前の文字に応じて、単語または記号1つを削除します。
     * - カーソル直前の文字が指定記号の場合：その記号を1つだけ削除します。
     * - カーソル直前の文字がそれ以外の場合：その単語を末尾まで削除します。
     */
    private fun deleteWordOrSymbolsBeforeCursor(insertString: String) {
        editorMutationRevision.advance()
        val inputConnection = currentInputConnection ?: return
        if (isHenkan.get()) return
        if (stringInTail.get().isNotEmpty()) return

        if (insertString.isNotEmpty()) {
            _inputString.update { "" }
            setComposingText("", 0)
            finishComposingText()
        } else {
            scope.launch {
                val textBeforeCursor = editorConnectionReadMutex.withLock {
                    withContext(Dispatchers.IO) {
                        inputConnection.getTextBeforeCursor(100, 0)?.toString().orEmpty()
                    }
                }
                if (currentInputConnection !== inputConnection || isHenkan.get()) return@launch
                if (textBeforeCursor.isEmpty()) return@launch

                val charsToDelete = deleteKeyFlickTargetChars + ALWAYS_DELETE_KEY_FLICK_BOUNDARIES
                val deleteCount = if (textBeforeCursor.last() in charsToDelete) {
                    1
                } else {
                    textBeforeCursor.reversed().takeWhile {
                        !it.isWhitespace() && it !in charsToDelete
                    }.length
                }

                if (deleteCount > 0) {
                    val deletedText = textBeforeCursor.takeLast(deleteCount)
                    inputConnection.deleteSurroundingText(deleteCount, 0)
                    if (deletedText.isNotEmpty()) {
                        pushEditHistoryEntry(EditHistoryEntry.DeleteCommittedText(deletedText))
                    }
                }
            }
        }
    }

    /**
     * カーソル後の文字に応じて、単語または記号1つを削除します。
     * - カーソル直後の文字が指定記号の場合：その記号を1つだけ削除します。
     * - カーソル直後の文字がそれ以外の場合：その単語を末尾まで削除します。
     * - PreEdit / stringInTail がある場合は committed text を消さず、stringInTail を削除します。
     */
    private fun deleteWordOrSymbolsAfterCursor(insertString: String) {
        editorMutationRevision.advance()
        val inputConnection = currentInputConnection ?: return
        if (isHenkan.get()) return
        if (insertString.isNotEmpty()) {
            return
        }

        scope.launch {
            val textAfterCursor = editorConnectionReadMutex.withLock {
                withContext(Dispatchers.IO) {
                    inputConnection.getTextAfterCursor(100, 0)?.toString().orEmpty()
                }
            }
            if (currentInputConnection !== inputConnection || isHenkan.get()) return@launch
            if (textAfterCursor.isEmpty()) return@launch

            val charsToDelete = deleteKeyFlickTargetChars + ALWAYS_DELETE_KEY_FLICK_BOUNDARIES
            val deleteCount = if (textAfterCursor.first() in charsToDelete) {
                1
            } else {
                textAfterCursor.takeWhile {
                    !it.isWhitespace() && it !in charsToDelete
                }.length
            }

            if (deleteCount > 0) {
                val deletedText = textAfterCursor.take(deleteCount)
                inputConnection.deleteSurroundingText(0, deleteCount)
                if (deletedText.isNotEmpty()) {
                    pushEditHistoryEntry(
                        EditHistoryEntry.DeleteCommittedText(
                            deletedText = deletedText,
                            direction = DeleteDirection.AfterCursor
                        )
                    )
                }
            }
        }
    }

    private fun deleteLongPress() {
        editorMutationRevision.advance()
        if (isKeyboardLayoutEditModeActive()) return
        if (deleteLongPressJob?.isActive == true) return
        val behavior = deleteLongPressConversionBehavior
        activeDeleteLongPressConversionBehavior = behavior
        deleteLongPressFinalRefreshRequested = false
        if (behavior.suspendsCandidateResultsDuringRepeat) {
            if (!deleteLongPressConversionGate.beginRepeat()) {
                activeDeleteLongPressConversionBehavior = null
                return
            }
            candidateRequestTracker.invalidate()
        }
        activeDeleteHistoryBatch = DeleteHistoryBatch(
            initialInput = inputString.value,
            initialTail = stringInTail.get(),
            deletesCommittedText = inputString.value.isEmpty()
        )
        deleteLongPressJob = scope.launch {
            try {
                while (isActive && deleteKeyLongKeyPressed.get()) {
                    val current = inputString.value
                    val tailIsEmpty = stringInTail.get().isEmpty()

                    if (current.isEmpty()) {
                        if (tailIsEmpty) {
                            if (isEditHistoryEnabled()) {
                                val beforeChar =
                                    captureDeletedTextFromConnection(currentInputConnection)
                                if (beforeChar.isNotEmpty()) {
                                    activeDeleteHistoryBatch?.deletedText?.insert(0, beforeChar)
                                }
                            }
                            deleteLastGraphemeOrSelection()
                        } else {
                            break
                        }
                    } else {
                        val newString = current.dropLast(1)
                        _inputString.update { newString }
                        if (newString.isEmpty() && tailIsEmpty) {
                            clearStyledComposingTextAfterFinalDelete(current)
                        }
                    }

                    delay(LONG_DELAY_TIME)
                }
            } finally {
                // The key-up path cancels this job. Final candidate cleanup must therefore also
                // live in finally so cancellation cannot skip it.
                enableContinuousTapInput()
                requestFinalDeleteLongPressRefresh()
            }
        }
        deleteLongPressJob?.invokeOnCompletion {
            if (selectMode.value || !isEditHistoryEnabled()) {
                activeDeleteHistoryBatch = null
                return@invokeOnCompletion
            }
            val batch = activeDeleteHistoryBatch
            activeDeleteHistoryBatch = null
            batch?.let {
                if (it.deletesCommittedText) {
                    val deletedText = it.deletedText.toString()
                    if (deletedText.isNotEmpty()) {
                        pushEditHistoryEntry(EditHistoryEntry.DeleteCommittedText(deletedText))
                    }
                }
            }
        }
    }

    private fun requestFinalDeleteLongPressRefresh() {
        if (deleteLongPressFinalRefreshRequested) return

        val behavior = activeDeleteLongPressConversionBehavior ?: return
        val finalInput = inputString.value
        val refreshFlag = when (behavior) {
            DeleteLongPressConversionBehavior.Deferred ->
                deleteLongPressConversionGate.finishRepeat(finalInput)

            DeleteLongPressConversionBehavior.Continuous ->
                if (finalInput.isEmpty()) {
                    CandidateShowFlag.Idle
                } else {
                    CandidateShowFlag.Updating
                }
        } ?: return

        deleteLongPressFinalRefreshRequested = true
        candidateRequestTracker.invalidate()
        Timber.d(
            "deleteLongPress: final candidate refresh input=[%s] flag=%s",
            finalInput,
            refreshFlag,
        )
        requestCandidateRefresh(refreshFlag, finalInput)
    }

    /**
     * Removes the final composing character without collapsing composing spans to length zero.
     *
     * Some editor implementations warn when a styled composing range is replaced directly with an
     * empty string. Finishing and deleting inside one batch removes those spans first and does not
     * expose the temporary committed state to the display.
     */
    private fun clearStyledComposingTextAfterFinalDelete(previousInput: String) {
        beginBatchEdit()
        try {
            finishComposingText()
            val codePointCount = previousInput.codePointCount(0, previousInput.length)
            if (codePointCount > 0) {
                deleteSurroundingTextInCodePoints(codePointCount, 0)
            }
        } finally {
            endBatchEdit()
        }
    }

    private fun stopDeleteLongPress() {
        deleteKeyLongKeyPressed.set(false)
        onDeleteLongPressUp.set(true)
        deleteLongPressJob?.cancel()
        deleteLongPressJob = null
        requestFinalDeleteLongPressRefresh()
        activeDeleteLongPressConversionBehavior = null
    }

    private fun enableContinuousTapInput() {
        isContinuousTapInputEnabled.set(true)
        lastFlickConvertedNextHiragana.set(true)
    }

    private fun setEnterKeyPress() {
        EditorEnterPolicy.dispatch(
            action = EditorEnterPolicy.resolve(currentInputEditorInfo),
            sendKey = {
                if (currentInputConnection != null) {
                    sendDownUpKeyEvents(it)
                    editorMutationRevision.advance()
                }
            },
            performAction = { performEditorAction(it) },
            commitNewline = { commitText("\n", 1) },
        )
    }

    private fun usesEditorEnterPresentation(): Boolean =
        inputString.value.isEmpty() && stringInTail.get().isEmpty() && !isHenkan.get()

    private fun defaultTypeNullUsesEditorEnter(): Boolean =
        EditorEnterPolicy.usesEditorActionForDefaultTypeNull(
            inputType = currentInputEditorInfo?.inputType,
            setting = TypeNullInputBehaviorSetting.fromPreferenceValue(appPreference.type_null_input_behavior_preference),
            hasExplicitDirectOverride = shortcutInputBehaviorOverride != null,
        )

    private fun editorEnterAction(): EditorEnterAction =
        if (currentInputBehavior == ResolvedInputBehavior.DIRECT_COMMIT && !defaultTypeNullUsesEditorEnter()) EditorEnterAction.Enter
        else EditorEnterPolicy.resolve(currentInputEditorInfo)

    private fun editorEnterKeyStateIndex(): Int =
        if (usesEditorEnterPresentation()) EditorEnterPolicy.keyStateIndex(editorEnterAction())
        else currentInputType.getEnterKeyIndexSumire()

    private fun editorEnterLabel(japanese: Boolean): String {
        if (!usesEditorEnterPresentation()) {
            return if (japanese) currentInputType.getQWERTYReturnTextInJp()
            else currentInputType.getQWERTYReturnTextInEn()
        }
        return EditorEnterPolicy.label(editorEnterAction(), japanese)
    }

    // Presentation only: input classification still controls privacy, layout and conversion.
    // Preserve composition labels until the existing confirmation pipeline has finished.
    private fun editorEnterPresentationType(): InputTypeForIME {
        if (!usesEditorEnterPresentation()) {
            return currentInputType
        }
        return when (val action = editorEnterAction()) {
            EditorEnterAction.Enter, EditorEnterAction.Newline -> InputTypeForIME.TextMultiLine
            is EditorEnterAction.Action -> when (action.id) {
                EditorInfo.IME_ACTION_SEARCH -> InputTypeForIME.TextSearchView
                EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS -> InputTypeForIME.TextNextLine
                EditorInfo.IME_ACTION_DONE -> InputTypeForIME.TextDone
                EditorInfo.IME_ACTION_SEND -> InputTypeForIME.TextSend
                else -> InputTypeForIME.TextUri
            }
        }
    }

    private fun handleDeleteKeyTap(insertString: String, suggestions: List<Candidate>) {
        if (dispatchDirectBackspaceIfNeeded()) {
            stopDeleteLongPress()
            return
        }
        when {
            insertString.isNotEmpty() -> {
                if (isHenkan.get()) {
                    if (isBunsetsuCursorMoveSessionActive()) {
                        restoreRawInputFromBunsetsuSession()
                        hasConvertedKatakana = isLiveConversionEnable == true
                        resetFlagsDeleteKey()
                    } else if (deleteKeyHighLight == true) {
                        handleDeleteKeyInHenkan(suggestions, insertString)
                    } else {
                        cancelHenkanByLongPressDeleteKey()
                        hasConvertedKatakana = isLiveConversionEnable == true
                    }
                } else {
                    deleteStringCommon(insertString)
                    resetFlagsDeleteKey()
                }
            }

            else -> {
                if (stringInTail.get().isNotEmpty()) return
                // 確定直後の後退は、その確定の学習を取り消す（Mozc の revert と同じ）。
                if (!selectMode.value) revertLearningOnImmediateBackspace()
                if (!selectMode.value) {
                    val beforeChar = captureDeletedTextFromConnection(currentInputConnection)
                    if (beforeChar.isNotEmpty()) {
                        if (isEditHistoryEnabled()) {
                            Timber.d("delete: $beforeChar")
                            pushEditHistoryEntry(EditHistoryEntry.DeleteCommittedText(beforeChar))
                        }
                    }
                }
                deleteLastGraphemeOrSelection()
            }
        }
    }

    private fun handleSpaceKeyClick(
        isFlick: Boolean,
        insertString: String,
        suggestions: List<Candidate>,
        mainView: MainLayoutBinding,
        fromPhysicalKeyboard: Boolean = false
    ) {
        if (!fromPhysicalKeyboard && !isDefaultRomajiHenkanMap && insertString.isNotEmpty() &&
            qwertyMode.value == TenKeyQWERTYMode.Custom && isCustomLayoutRomajiMode &&
            currentInputModeForSession == InputMode.ModeJapanese) {
            handleSpaceKeyClickInCustomRomaji(insertString, mainView, suggestions)
            return
        }
        if (dispatchDirectSpaceIfNeeded()) {
            resetFlagsKeySpace()
            return
        }
        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
            resetFlagsKeySpace()
            return
        }
        if (insertString.isNotBlank() && handleChipBarSpace(insertString, mainView)) {
            resetFlagsKeySpace()
            return
        }

        if (insertString.isNotBlank()) {
            when (currentInputModeForSession) {
                InputMode.ModeJapanese -> if (suggestions.isNotEmpty()) {
                    handleJapaneseModeSpaceKeyWithBunsetsu(mainView, suggestions, insertString)
                }

                else -> setSpaceKeyActionEnglishAndNumberNotEmpty(insertString)
            }
        } else {
            if (stringInTail.get().isNotEmpty()) return
            setSpaceKeyActionEnglishAndNumberEmpty(isFlick)
        }
        resetFlagsKeySpace()
    }

    /** Space key for a custom keyboard in romaji mode that uses a custom romaji map. */
    private fun handleSpaceKeyClickInCustomRomaji(
        insertString: String, mainView: MainLayoutBinding, suggestions: List<Candidate>,
    ) {
        val englishSpace = " "
        if (dispatchDirectTextIfNeeded(englishSpace)) {
            resetFlagsKeySpace()
            return
        }
        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
            resetFlagsKeySpace()
            return
        }
        if (insertString.isNotBlank() && !isHenkan.get() && chipBarState?.reading == insertString &&
            handleChipBarSpace(insertString, mainView)
        ) {
            resetFlagsKeySpace()
            return
        }

        if (insertString.isNotBlank()) {
            mainView.apply {
                when (currentInputModeForSession) {
                    InputMode.ModeJapanese -> {
                        val insertStringEndWithN = if (isDefaultRomajiHenkanMap) {
                            romajiConverter?.flushZenkaku(insertString)?.first
                        } else {
                            customRomajiScreenConverter?.flush(insertString)
                        }
                        if (insertStringEndWithN == null) {
                            _inputString.update { insertString }
                            if (suggestions.isNotEmpty()) {
                                handleJapaneseModeSpaceKeyWithBunsetsu(
                                    this, suggestions, insertString
                                )
                            }
                        } else if (!isDefaultRomajiHenkanMap && isHenkan.get()) {
                            // Subsequent Space presses cycle the active candidate selection.
                            // Only the first press should wait for candidates for the reading.
                            if (suggestions.isNotEmpty()) {
                                handleJapaneseModeSpaceKeyWithBunsetsu(mainView, suggestions, insertString)
                            }
                        } else if (!isDefaultRomajiHenkanMap) {
                            val converter = customRomajiScreenConverter
                            val connection = currentInputConnection
                            if (insertStringEndWithN != insertString) customScreenCandidateResult.value = null
                            _inputString.value = insertStringEndWithN
                            setComposingText(insertStringEndWithN + stringInTail.get(), 1)
                            scope.launch {
                                val result = withTimeoutOrNull(2_000) {
                                    combine(customScreenCandidateResult, inputString) { result, current ->
                                        result to current
                                    }.first { (result, current) ->
                                        current != insertStringEndWithN || result?.first == insertStringEndWithN
                                    }
                                }
                                if (currentInputConnection !== connection ||
                                    customRomajiScreenConverter !== converter ||
                                    inputString.value != insertStringEndWithN || isHenkan.get()) return@launch
                                val candidates = result?.first?.second.orEmpty()
                                if (candidates.isNotEmpty()) {
                                    handleJapaneseModeSpaceKeyWithBunsetsu(mainView, candidates, insertStringEndWithN)
                                }
                            }
                        } else {
                            _inputString.update { insertStringEndWithN }
                            scope.launch {
                                delay(64)
                                val newSuggestionList =
                                    suggestionAdapter?.suggestions ?: emptyList()
                                if (newSuggestionList.isNotEmpty()) {
                                    handleJapaneseModeSpaceKeyWithBunsetsu(
                                        mainView, newSuggestionList, insertString
                                    )
                                }
                            }
                        }
                    }

                    else -> setSpaceKeyActionEnglishAndNumberNotEmpty(insertString, englishSpace)
                }
            }
        } else {
            if (stringInTail.get().isNotEmpty()) return
            val romajiMode = currentQwertyRomajiModeForSession
            Timber.d("handleSpaceKeyClickInCustomRomaji: $romajiMode")
            if (romajiMode && qwertyEnableZenkakuSpacePreference == true) {
                handleSpaceKeyClick(false, insertString, suggestions, mainView)
            } else {
                setSpaceKeyActionEnglishAndNumberNotEmpty(insertString, englishSpace)
            }
        }
        resetFlagsKeySpace()
    }


    private fun handleForceHalfWidthSpaceOrConvert(
        mainView: MainLayoutBinding,
    ) {
        handleForceSpaceOrConvert(space = " ", mainView = mainView)
    }

    private fun handleForceFullWidthSpaceOrConvert(
        mainView: MainLayoutBinding,
    ) {
        handleForceSpaceOrConvert(space = "　", mainView = mainView)
    }

    private fun handleForceSpaceOrConvert(
        space: String,
        mainView: MainLayoutBinding,
    ) {
        if (dispatchDirectSpaceIfNeeded()) {
            resetFlagsKeySpace()
            return
        }
        val insertString = inputString.value
        val suggestions = suggestionAdapter?.suggestions ?: emptyList()

        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
            resetFlagsKeySpace()
            return
        }

        if (insertString.isNotEmpty()) {
            when (currentInputModeForSession) {
                InputMode.ModeJapanese -> {
                    if (suggestions.isNotEmpty()) {
                        handleJapaneseModeSpaceKeyWithBunsetsu(mainView, suggestions, insertString)
                    }
                }

                else -> setSpaceKeyActionEnglishAndNumberNotEmpty(insertString)
            }
        } else {
            if (stringInTail.get().isNotEmpty()) return
            commitText(space, 1)
            _inputString.update { "" }
            if (isHenkan.get()) {
                setSuggestionAdapterSuggestionsOnMain(emptyList())
                isHenkan.set(false)
                henkanPressedWithBunsetsuDetect = false
                suggestionClickNum = 0
                suggestionAdapter?.updateHighlightPosition(-1)
            }
        }
        resetFlagsKeySpace()
    }


    private fun handleJapaneseModeSpaceKey(
        mainView: MainLayoutBinding, suggestions: List<Candidate>, insertString: String
    ) {
        if (cycleFocusedBunsetsuCandidate(delta = 1)) {
            return
        }

        isHenkan.set(true)
        suggestionClickNum += 1
        suggestionClickNum = suggestionClickNum.coerceAtMost(suggestions.size + 1)
        mainView.suggestionRecyclerView.apply {
            smoothScrollToPosition(
                (suggestionClickNum - 1 + 2).coerceAtLeast(0).coerceAtMost(suggestions.size - 1)
            )
            suggestionAdapter?.updateHighlightPosition((suggestionClickNum - 1).coerceAtLeast(0))
        }
        setConvertLetterInJapaneseFromButton(suggestions, true, mainView, insertString)
    }

    private fun handleJapaneseModeSpaceKeyWithBunsetsu(
        mainView: MainLayoutBinding, suggestions: List<Candidate>, insertString: String
    ) {
        scope.launch {
            // scope には例外ハンドラが無いので、ここで投げると IME ごと落ちる（打鍵中の候補更新は try/catch で守られているが、
            // スペースの旧文節変換は守られていなかった。work/space_crash_investigation.md の候補 1）。失敗したらかなのまま残す。
            try {
                val activated = activateBunsetsuConversionSession(
                    input = insertString,
                    mainView = mainView
                )
                if (!activated) {
                    handleJapaneseModeSpaceKey(mainView, suggestions, insertString)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "space bunsetsu conversion failed: %s", insertString)
                clearBunsetsuConversionSession()
                isHenkan.set(false)
                if (inputString.value == insertString) {
                    applyRawComposingFallback(insertString)
                }
            }
        }
    }

    private fun handleNonEmptyInputEnterKey(
        suggestions: List<Candidate>, mainView: MainLayoutBinding, insertString: String,
        fromPhysicalKeyboard: Boolean = false
    ) {
        if (!fromPhysicalKeyboard) flushCustomScreenComposition()
        if (dispatchDirectEnterIfNeeded()) return
        if (commitBunsetsuConversionSession(explicitlySelected = true)) {
            return
        }
        if (commitChipBar(insertString, requireTouched = true)) {
            setCursorLeftAfterCommitPair(insertString)
            return
        }
        when (val inputMode = currentInputModeForSession) {
            InputMode.ModeJapanese -> {
                if (isHenkan.get()) {
                    handleHenkanModeEnterKey(suggestions, inputMode, insertString)
                } else {
                    finishInputEnterKey()
                    setCursorLeftAfterCommitPair(insertString)
                }
            }

            else -> {
                finishInputEnterKey()
                setCursorLeftAfterCommitPair(insertString)
            }
        }
    }

    private fun setCursorLeftAfterCommitPair(insertString: String) {
        if (appPreference.cursor_move_after_commit_target_pairs_preference.contains(insertString)) {
            moveCursorLeftBySelection()
        }
    }

    private fun moveCursorLeftBySelection() {
        val inputConnection = currentInputConnection ?: return
        scope.launch {
            val start = editorConnectionReadMutex.withLock {
                withContext(Dispatchers.IO) {
                    val req = ExtractedTextRequest().apply {
                        token = 0
                        flags = 0
                    }
                    runCatching {
                        inputConnection.getExtractedText(req, 0)?.selectionStart
                    }.getOrNull()
                }
            }
            if (currentInputConnection !== inputConnection) return@launch

            beginBatchEdit()
            try {
                if (start != null) {
                    if (start > 0) {
                        setSelection(start - 1, start - 1)
                    }
                } else {
                    sendDpadLeftIfPossible()
                }
            } catch (e: Exception) {
                Timber.e(e)
            } finally {
                endBatchEdit()
            }
        }
    }

    private fun handleLeftCursorMoveAction() {
        Timber.d("handleLeftCursorMoveAction: called")
        sendDpadLeftIfPossible()
    }

    private fun handleRightCursorMoveAction() {
        sendDpadRightIfPossible()
    }

    private fun handleDeleteKeyInHenkan(suggestions: List<Candidate>, insertString: String) {
        suggestionClickNum -= 1
        mainLayoutBinding?.let { mainView ->
            mainView.suggestionRecyclerView.apply {
                smoothScrollToPosition(
                    if (suggestionClickNum == 1) 1 else (suggestionClickNum - 1).coerceAtLeast(
                        0
                    )
                )
                suggestionAdapter?.updateHighlightPosition(
                    if (suggestionClickNum == 1) 1 else (suggestionClickNum - 1).coerceAtLeast(
                        0
                    )
                )
            }
            setConvertLetterInJapaneseFromButton(suggestions, false, mainView, insertString)
        }
    }

    private fun handleHenkanModeEnterKey(
        suggestions: List<Candidate>, currentInputMode: InputMode, insertString: String
    ) {
        if (suggestionClickNum !in suggestions.indices) {
            suggestionClickNum = 0
        }
        setEnterKeyAction(suggestions, currentInputMode, insertString)
    }

    private fun handleEmptyInputEnterKey(mainView: MainLayoutBinding) {
        if (dispatchDirectEnterIfNeeded(editorFacing = true)) {
            refreshCandidateStripContent(
                candidatesShown = false,
                resetCandidateTabSelection = candidateTabVisibility == true
            )
            setDrawableToEnterKeyCorrespondingToImeOptions(mainView)
            return
        }
        if (stringInTail.get().isNotEmpty()) {
            finishComposingText()
            setComposingText("", 0)
            stringInTail.set("")
        } else {
            setEnterKeyPress()
            isHenkan.set(false)
            henkanPressedWithBunsetsuDetect = false
            suggestionClickNum = 0
            suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
            isFirstClickHasStringTail = false
        }
        refreshCandidateStripContent(
            candidatesShown = false,
            resetCandidateTabSelection = candidateTabVisibility == true
        )
        setDrawableToEnterKeyCorrespondingToImeOptions(mainView)
    }

    private fun forceNewLine(mainView: MainLayoutBinding) {
        if (dispatchDirectEnterIfNeeded()) {
            refreshCandidateStripContent(
                candidatesShown = false,
                resetCandidateTabSelection = candidateTabVisibility == true
            )
            setDrawableToEnterKeyCorrespondingToImeOptions(mainView)
            return
        }
        if (stringInTail.get().isNotEmpty()) {
            finishComposingText()
            setComposingText("", 0)
            stringInTail.set("")
        } else {
            commitText("\n", 1)
            isHenkan.set(false)
            henkanPressedWithBunsetsuDetect = false
            suggestionClickNum = 0
            suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
            isFirstClickHasStringTail = false
        }
        refreshCandidateStripContent(
            candidatesShown = false,
            resetCandidateTabSelection = candidateTabVisibility == true
        )
        setDrawableToEnterKeyCorrespondingToImeOptions(mainView)
    }

    private fun editorEnterDrawable(): Drawable? {
        if (usesEditorEnterPresentation() && editorEnterAction() == EditorEnterAction.Action(EditorInfo.IME_ACTION_PREVIOUS)) {
            return AppCompatResources.getDrawable(this, com.kazumaproject.core.R.drawable.baseline_arrow_left_24)
        }
        return when (editorEnterPresentationType()) {
            InputTypeForIME.TextWebSearchView, InputTypeForIME.TextWebSearchViewFireFox, InputTypeForIME.TextSearchView -> {
                cachedSearchDrawable
            }

            InputTypeForIME.TextMultiLine, InputTypeForIME.TextImeMultiLine, InputTypeForIME.TextShortMessage, InputTypeForIME.TextLongMessage -> {
                cachedReturnDrawable
            }

            InputTypeForIME.TextEmailAddress, InputTypeForIME.TextEmailSubject, InputTypeForIME.TextNextLine -> {
                cachedTabDrawable
            }

            InputTypeForIME.TextDone -> {
                cachedCheckDrawable
            }

            InputTypeForIME.TextSend -> {
                cachedArrowRightDrawable
            }

            else -> {
                cachedArrowRightDrawable
            }
        }
    }

    private fun setDrawableToEnterKeyCorrespondingToImeOptions(mainView: MainLayoutBinding) {
        val currentDrawable = editorEnterDrawable()
    }

    private fun finishInputEnterKey() {
        // 並べ替え待ちの確定: 最終 1 位（来ていれば）かラティスの 1 位を書いてから確定（古い・空の文字列は確定しない）
        if (composingGate.isWaiting(inputString.value)) flushComposingGateBeforeCommit()
        // 確定キーでチップに触っていなくても、見えている変換で確定する以上
        // 学習・教師は候補欄チェック（✓）と同じに効かせる。
        learnVisibleComposingAsAccepted("enter")
        _inputString.update { "" }
        finishComposingText()
        clearSuggestionStateAfterCommit()
        resetFlagsEnterKeyNotHenkan()
    }

    /**
     * Deletes the current selection, one committed character after the cursor, or one
     * grapheme from the right side of the composing text.
     *
     * The editor owns committed-text deletion semantics, so committed text is deleted through
     * KEYCODE_FORWARD_DEL.  The right side of our composing text is held separately in
     * [stringInTail], and must therefore be edited before delegating to the editor.
     */
    private fun handleDeleteAfterCursor() {
        if (currentInputConnection == null) return
        if (forwardDeleteCoordinator.hasSelection) {
            forwardDeleteCoordinator.enqueue()
            return
        }
        val beforeInput = inputString.value
        val beforeTail = stringInTail.get()
        if (beforeTail.isNotEmpty()) {
            forwardDeleteCoordinator.cancel()
            deleteAfterCursorInComposition(beforeInput, beforeTail)
            return
        }
        if (beforeInput.isNotEmpty()) return
        forwardDeleteCoordinator.enqueue()
    }

    private fun deleteAfterCursorInComposition(
        beforeInput: String,
        beforeTail: String,
    ) {
        val nextOffset = nextUnicodeGraphemeOffset(beforeTail, 0)
        if (nextOffset <= 0 || nextOffset > beforeTail.length) return

        val deletedText = beforeTail.substring(0, nextOffset)
        val afterTail = beforeTail.substring(nextOffset)
        editorMutationRevision.advance()
        stringInTail.set(afterTail)
        setComposingTextAfterEdit(
            inputString = beforeInput,
            spannableString = SpannableString(beforeInput + afterTail),
            backgroundColor = if (customComposingTextPreference == true) {
                inputCompositionAfterBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.blue)
            } else {
                getColor(com.kazumaproject.core.R.color.blue)
            },
            textColor = if (customComposingTextPreference == true) {
                inputCompositionTextColor
            } else {
                null
            },
        )
        resetFlagsDeleteKey()
        clearSuggestionStateAfterCommit()
        if (beforeInput.isNotEmpty()) {
            requestCandidateRefresh(CandidateShowFlag.Updating, beforeInput)
        }
        createCompositionHistoryEntry(
            beforeInput = beforeInput,
            beforeTail = beforeTail,
            afterInput = beforeInput,
            afterTail = afterTail,
            previewText = deletedText,
        )?.let(::pushEditHistoryEntry)
    }

    private fun performForwardDelete(selectionWasActive: Boolean) {
        editorMutationRevision.advance()
        if (selectionWasActive) {
            setSuggestionAdaptersOnMain(emptyList())
            suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
            suggestionAdapterFull?.updateHighlightPosition(RecyclerView.NO_POSITION)
        }
        sendDownUpKeyEvents(KeyEvent.KEYCODE_FORWARD_DEL)
        resetEditorSelectionSnapshot()
        clearSuggestionStateAfterCommit()
        resetFlagsDeleteKey()
    }

    /**
     * Deletes the last grapheme cluster before the cursor or deletes the current selection.
     * This correctly handles complex emojis and user text selections.
     */
    private fun deleteLastGraphemeOrSelection() {
        editorMutationRevision.advance()
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun handleLeftKeyPress(gestureType: GestureType, insertString: String) {
        Timber.d("called handleLeftKeyPress $insertString ${stringInTail.get()} $gestureType")
        if (insertString.isEmpty() && stringInTail.get().isEmpty()) {
            when (gestureType) {
                GestureType.FlickRight -> {
                    sendDpadRightIfPossible()
                }

                GestureType.FlickTop -> {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_UP)
                }

                GestureType.FlickLeft -> {
                    sendDpadLeftIfPossible()
                }

                GestureType.FlickBottom -> {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_DOWN)
                }

                GestureType.Null -> {}
                GestureType.Down -> {}
                GestureType.Tap -> {
                    sendDpadLeftIfPossible()
                }
            }
        } else if (!isHenkan.get()) {
            lastFlickConvertedNextHiragana.set(true)
            isContinuousTapInputEnabled.set(true)
            englishSpaceKeyPressed.set(false)
            suggestionClickNum = 0
            if (insertString.isNotEmpty()) {
                val tail = stringInTail.get()
                val stringBuilder = StringBuilder(tail)
                if (insertString.length == 1) {
                    stringInTail.set(stringBuilder.insert(0, insertString.last()).toString())
                    _inputString.update { "" }
                    setSuggestionAdapterSuggestionsOnMain(emptyList())
                    mainLayoutBinding?.let { mainView ->
                        animateSuggestionImageViewVisibility(
                            mainView.suggestionVisibility, false
                        )
                    }
                } else {
                    stringInTail.set(stringBuilder.insert(0, insertString.last()).toString())
                    _inputString.update { it.dropLast(1) }
                }
            }
        }
    }

    private fun handleLeftLongPress() {
        if (isKeyboardLayoutEditModeActive()) return
        if (moveFocusedBunsetsuSegment(delta = -1)) return
        if (!isHenkan.get()) {
            lastFlickConvertedNextHiragana.set(true)
            isContinuousTapInputEnabled.set(true)
            onLeftKeyLongPressUp.set(false)
            suggestionClickNum = 0
            asyncLeftLongPress()
        }
    }

    private fun handleRightLongPress() {
        if (isKeyboardLayoutEditModeActive()) return
        if (moveFocusedBunsetsuSegment(delta = 1)) return
        if (!isHenkan.get()) {
            onRightKeyLongPressUp.set(false)
            suggestionClickNum = 0
            lastFlickConvertedNextHiragana.set(true)
            isContinuousTapInputEnabled.set(true)
            asyncRightLongPress()
        }
    }

    private fun asyncLeftLongPress() {
        Timber.d("asyncLeftLongPress called")
        if (leftLongPressJob?.isActive == true) return
        leftLongPressJob = scope.launch {
            var finalSuggestionFlag: CandidateShowFlag? = null

            while (isActive && leftCursorKeyLongKeyPressed.get() && !onLeftKeyLongPressUp.get()) {

                val insertString = inputString.value

                Timber.d("asyncLeftLongPress called while loop")

                // tail があり composing が空 → Idle で抜ける
                if (stringInTail.get().isNotEmpty() && insertString.isEmpty()) {
                    finalSuggestionFlag = CandidateShowFlag.Idle
                    handleLeftCursorMoveAction()
                    break
                }

                if (insertString.isNotEmpty()) {
                    updateLeftInputString(insertString)
                } else if (stringInTail.get().isEmpty() && selectMode.value) {
                    extendOrShrinkLeftOneChar()
                } else {
                    handleLeftCursorMoveAction()
                }

                delay(LONG_DELAY_TIME)
            }
            requestCandidateRefresh(
                finalSuggestionFlag
                    ?: if (inputString.value.isEmpty()) CandidateShowFlag.Idle else CandidateShowFlag.Updating
            )
        }
    }

    private fun asyncRightLongPress() {
        if (rightLongPressJob?.isActive == true) return
        rightLongPressJob = scope.launch {
            var finalSuggestionFlag: CandidateShowFlag? = null
            while (isActive && rightCursorKeyLongKeyPressed.get() && !onRightKeyLongPressUp.get()) {
                val insertString = inputString.value
                if (stringInTail.get().isEmpty() && insertString.isNotEmpty()) {
                    finalSuggestionFlag = CandidateShowFlag.Updating
                    break
                }
                actionInRightKeyPressed(insertString)
                delay(LONG_DELAY_TIME)
            }
            requestCandidateRefresh(
                finalSuggestionFlag
                    ?: if (inputString.value.isNotEmpty()) CandidateShowFlag.Updating else CandidateShowFlag.Idle
            )

        }
    }

    private fun updateLeftInputString(insertString: String) {
        if (insertString.isNotEmpty()) {
            if (insertString.length == 1) {
                stringInTail.set(insertString + stringInTail.get())
                _inputString.update { "" }
                setSuggestionAdapterSuggestionsOnMain(emptyList())
                mainLayoutBinding?.let { mainView ->
                    animateSuggestionImageViewVisibility(
                        mainView.suggestionVisibility, false
                    )
                }
            } else {
                stringInTail.set(insertString.last() + stringInTail.get())
                _inputString.update { it.dropLast(1) }
            }
        }
    }

    private fun actionInRightKeyPressed(gestureType: GestureType, insertString: String) {
        when {
            insertString.isEmpty() -> {
                if (selectMode.value) {
                    extendOrShrinkSelectionRight()
                } else {
                    handleEmptyInputString(gestureType)
                }
            }

            !isHenkan.get() -> handleNonHenkanTap(insertString)
        }
    }

    private fun actionInRightKeyPressed(insertString: String) {
        when {
            insertString.isEmpty() -> handleEmptyInputString()
            !isHenkan.get() -> handleNonHenkan(insertString)
        }
    }

    private fun handleEmptyInputString(gestureType: GestureType) {
        if (stringInTail.get().isEmpty()) {

            when (gestureType) {
                GestureType.FlickRight -> {
                    sendDpadRightIfPossible()
                }

                GestureType.FlickTop -> {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_UP)
                }

                GestureType.FlickLeft -> {
                    sendDpadRightIfPossible()
                }

                GestureType.FlickBottom -> {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DPAD_DOWN)
                }

                GestureType.Null -> {}
                GestureType.Down -> {}
                GestureType.Tap -> {
                    sendDpadRightIfPossible()
                }
            }
        } else {
            val dropString = stringInTail.get().first()
            stringInTail.set(stringInTail.get().drop(1))
            _inputString.update { dropString.toString() }
        }
    }

    private fun sendDpadLeftIfPossible() {
        horizontalCursorMoveHandler.move(HorizontalCursorMoveHandler.Direction.Left)
    }

    private fun sendDpadRightIfPossible() {
        horizontalCursorMoveHandler.move(HorizontalCursorMoveHandler.Direction.Right)
    }

    private fun handleEmptyInputString() {
        if (stringInTail.get().isEmpty()) {
            if (selectMode.value) {
                extendOrShrinkSelectionRight()
            } else {
                handleRightCursorMoveAction()
            }
        } else {
            val dropString = stringInTail.get().first()
            stringInTail.set(stringInTail.get().drop(1))
            _inputString.update { dropString.toString() }
        }
    }

    private fun handleNonHenkanTap(insertString: String) {
        englishSpaceKeyPressed.set(false)
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        suggestionClickNum = 0
        if (stringInTail.get().isNotEmpty()) {
            _inputString.update { insertString + stringInTail.get().first() }
            stringInTail.set(stringInTail.get().drop(1))
        }
    }

    private fun handleNonHenkan(insertString: String) {
        Timber.d("handleNonHenkan: $insertString ${stringInTail.get()}")
        englishSpaceKeyPressed.set(false)
        lastFlickConvertedNextHiragana.set(true)
        isContinuousTapInputEnabled.set(true)
        suggestionClickNum = 0
        if (stringInTail.get().isNotEmpty()) {
            _inputString.update { insertString + stringInTail.get()[0] }
            stringInTail.set(stringInTail.get().substring(1))
        }
    }

    private fun appendCharToStringBuilder(
        char: Char, insertString: String, stringBuilder: StringBuilder
    ) {
        if (insertString.length == 1) {
            stringBuilder.append(char)
            _inputString.update { stringBuilder.toString() }
        } else {
            try {
                stringBuilder.append(insertString).deleteCharAt(insertString.lastIndex).append(char)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
            _inputString.update {
                stringBuilder.toString()
            }
        }
    }

    private fun deleteStringCommon(insertString: String) {
        editorMutationRevision.advance()
        val length = insertString.length
        when {
            length > 1 -> {
                _inputString.update {
                    it.dropLast(1)
                }
            }

            else -> {
                _inputString.update { "" }
                if (stringInTail.get().isEmpty()) setComposingText("", 0)
            }
        }
    }

    private fun setCurrentInputCharacterContinuous(
        char: Char, insertString: String, sb: StringBuilder
    ) {
        suggestionClickNum = 0
        _dakutenPressed.value = false
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        if (insertString.isNotEmpty()) {
            sb.append(insertString).append(char)
            _inputString.update {
                sb.toString()
            }
        } else {
            _inputString.update {
                char.toString()
            }
        }
    }

    private fun setCurrentInputCharacter(
        char: Char, inputForInsert: String, sb: StringBuilder,
    ) {

        if (inputForInsert.isNotEmpty()) {
            val hiraganaAtInsertPosition = inputForInsert.last()
            val nextChar = hiraganaAtInsertPosition.getNextInputChar(char)
            if (nextChar == null) {
                _inputString.update {
                    sb.append(inputForInsert).append(char).toString()
                }
            } else {
                appendCharToStringBuilder(nextChar, inputForInsert, sb)
            }
        } else {
            _inputString.update {
                char.toString()
            }
        }
    }

    private fun currentFlickPreviewContext(source: FlickPreviewSource): FlickPreviewContext {
        val surfaceEligible = when (source) {
            FlickPreviewSource.TENKEY -> false
            FlickPreviewSource.SUMIRE -> qwertyMode.value == TenKeyQWERTYMode.Number
        }
        return FlickPreviewContext(
            source = source,
            editorSessionId = flickPreviewEditorSessionId,
            settingEnabled = flickEditorPreviewPreference,
            surfaceEligible = surfaceEligible && !isKeyboardLayoutEditModeActive(),
            inputBehaviorUsesComposingText =
                currentInputBehavior == ResolvedInputBehavior.COMPOSING_TEXT,
            safeInputType = currentInputType !in passwordTypes &&
                    currentInputType !in numberTypes &&
                    currentInputType != InputTypeForIME.None,
            isHenkan = isHenkan.get(),
            selectMode = selectMode.value,
            cursorMoveMode = cursorMoveMode.value,
            composingTail = stringInTail.get(),
            hasInputConnection = currentInputConnection != null,
            baseInput = inputString.value,
            isFlickOnlyMode = isFlickOnlyMode == true,
            isContinuousTapInputEnabled = isContinuousTapInputEnabled.get(),
            lastFlickConvertedNextHiragana = lastFlickConvertedNextHiragana.get(),
            previewDelayMillis = flickEditorPreviewDelayMillis.toLong(),
            inputConnectionToken = currentInputConnection,
        )
    }

    private fun applyPendingFlickTextMutation(text: String, isFlick: Boolean): Boolean {
        val mutation = flickInputPreviewCoordinator.consumePendingCommit(text, isFlick)
            ?: return false
        suggestionClickNum = 0
        _dakutenPressed.value = false
        englishSpaceKeyPressed.set(false)
        onDeleteLongPressUp.set(false)
        mutation.effects.continuousTapInputEnabled?.let(isContinuousTapInputEnabled::set)
        mutation.effects.lastFlickConvertedNextHiragana?.let(
            lastFlickConvertedNextHiragana::set
        )
        _inputString.update { mutation.resultInput }
        return true
    }

    private fun sendCharTap(
        charToSend: Char, insertString: String, sb: StringBuilder
    ) {
        if (dispatchDirectTextIfNeeded(charToSend.toString())) return
        if (applyPendingFlickTextMutation(charToSend.toString(), isFlick = false)) return
        when (currentInputType) {
            InputTypeForIME.None,
            InputTypeForIME.Number,
            InputTypeForIME.NumberDecimal,
            InputTypeForIME.NumberSigned,
            InputTypeForIME.Phone,
            InputTypeForIME.Date,
            InputTypeForIME.Datetime,
            InputTypeForIME.Time,
                -> {
                sendKeyChar(charToSend)
            }

            in passwordTypes -> {
                if (showCandidateInPasswordPreference == true) {
                    sendKeyChar(charToSend)
                } else {
                    setCurrentInputCharacterContinuous(
                        charToSend, insertString, sb
                    )
                }
            }

            else -> {
                if (isFlickOnlyMode == true) {
                    sendCharFlick(charToSend, insertString, sb)
                    isContinuousTapInputEnabled.set(true)
                    lastFlickConvertedNextHiragana.set(true)
                } else {
                    if (isContinuousTapInputEnabled.get() && lastFlickConvertedNextHiragana.get()) {
                        setCurrentInputCharacterContinuous(
                            charToSend, insertString, sb
                        )
                        lastFlickConvertedNextHiragana.set(false)
                    } else {
                        setKeyTouch(
                            charToSend, insertString, sb
                        )
                    }
                }
            }
        }
    }

    private fun sendCharFlick(
        charToSend: Char, insertString: String, sb: StringBuilder
    ) {
        if (dispatchDirectTextIfNeeded(charToSend.toString())) return
        if (applyPendingFlickTextMutation(charToSend.toString(), isFlick = true)) return
        when (currentInputType) {
            InputTypeForIME.None,
            InputTypeForIME.Number,
            InputTypeForIME.NumberDecimal,
            InputTypeForIME.NumberSigned,
            InputTypeForIME.Phone,
            InputTypeForIME.Date,
            InputTypeForIME.Datetime,
            InputTypeForIME.Time,
                -> {
                sendKeyChar(charToSend)
            }

            in passwordTypes -> {
                if (showCandidateInPasswordPreference == true) {
                    sendKeyChar(charToSend)
                } else {
                    setCurrentInputCharacterContinuous(
                        charToSend, insertString, sb
                    )
                }
            }

            else -> {
                setCurrentInputCharacterContinuous(
                    charToSend, insertString, sb
                )
            }
        }
    }

    private fun setStringBuilderForConvertStringInHiragana(
        inputChar: Char, sb: StringBuilder, insertString: String
    ) {
        if (insertString.length == 1) {
            sb.append(inputChar)
            _inputString.update {
                sb.toString()
            }
        } else {
            sb.append(insertString).deleteAt(insertString.length - 1).append(inputChar)
            _inputString.update {
                sb.toString()
            }
        }
    }

    private fun toggleDakutenOnlyForCustomKeyboard() {
        val insertString = inputString.value
        if (insertString.isEmpty()) return

        insertString.last().toggleDakutenWithSeion()?.let { toggled ->
            setStringBuilderForConvertStringInHiragana(
                toggled,
                StringBuilder(),
                insertString
            )
        }
    }

    private fun toggleHandakutenOnlyForCustomKeyboard() {
        val insertString = inputString.value
        if (insertString.isEmpty()) return

        insertString.last().toggleHandakutenWithSeion()?.let { toggled ->
            setStringBuilderForConvertStringInHiragana(
                toggled,
                StringBuilder(),
                insertString
            )
        }
    }

    private fun dakutenSmallLetter(
        sb: StringBuilder, insertString: String, gestureType: GestureType
    ) {
        _dakutenPressed.value = true
        englishSpaceKeyPressed.set(false)
        if (insertString.isNotEmpty()) {
            val insertPosition = insertString.last()
            insertPosition.let { c ->
                if (c.isHiragana()) {
                    when (gestureType) {
                        GestureType.Tap, GestureType.FlickBottom -> {
                            c.getDakutenSmallChar()?.let { dakutenChar ->
                                setStringBuilderForConvertStringInHiragana(
                                    dakutenChar, sb, insertString
                                )
                            }
                        }

                        GestureType.FlickLeft -> {
                            c.getDakutenFlickLeft()?.let { dakutenChar ->
                                setStringBuilderForConvertStringInHiragana(
                                    dakutenChar, sb, insertString
                                )
                            }
                        }

                        GestureType.FlickRight -> {
                            c.getDakutenFlickRight()?.let { dakutenChar ->
                                setStringBuilderForConvertStringInHiragana(
                                    dakutenChar, sb, insertString
                                )
                            }
                        }

                        GestureType.FlickTop -> {
                            c.getDakutenFlickTop()?.let { dakutenChar ->
                                setStringBuilderForConvertStringInHiragana(
                                    dakutenChar, sb, insertString
                                )
                            }
                        }

                        else -> {}
                    }
                }
            }
        } else {
            if (!onKeyboardSwitchLongPressUp && qwertyMode.value != TenKeyQWERTYMode.Custom && tenkeyShowIMEButtonPreference == true) {
                switchNextKeyboard()
            }
        }
    }

    // 2) 次のモードに切り替える関数
    fun switchNextKeyboard() {
        if (keyboardOrder.isEmpty()) return

        val currentResolution = resolveKeyboardForDisplay(
            requestedType = keyboardOrder.getOrNull(currentKeyboardOrder),
            savedPosition = null,
            source = "switchNextKeyboard.current",
            applyOrientation = false
        )
        currentKeyboardOrder = currentResolution.resolvedIndex ?: 0

        // モジュール演算で自動的に 0 に戻る
        val nextIndex = (currentKeyboardOrder + 1) % keyboardOrder.size
        val nextResolution = resolveKeyboardForDisplay(
            requestedType = keyboardOrder[nextIndex],
            savedPosition = null,
            source = "switchNextKeyboard.next",
            applyOrientation = false
        )
        val nextType = nextResolution.resolvedKeyboard

        when (nextType) {

            KeyboardType.CUSTOM -> {}
        }

        // 統一された showKeyboard 関数を呼び出す
        showKeyboard(nextType, source = "switchNextKeyboard.display")

        currentKeyboardOrder = nextResolution.resolvedIndex ?: 0
        if (enableShowLastShownKeyboardInRestart == true) {
            nextResolution.resolvedIndex?.let { resolvedIndex ->
                appPreference.save_last_used_keyboard_position_preference = resolvedIndex
                lastSavedKeyboardPosition = resolvedIndex
            }
        }

        if (qwertyMode.value == TenKeyQWERTYMode.Number) {
            val type = when (nextType) {
                KeyboardType.CUSTOM -> TenKeyQWERTYMode.Custom
            }
            _tenKeyQWERTYMode.update { type }
        }

        mainLayoutBinding?.let { mainView ->
            setKeyboardSizeSwitchKeyboard(mainView)
        }
    }

    private fun smallBigLetterConversionEnglish(
        sb: StringBuilder, insertString: String,
    ) {
        _dakutenPressed.value = true
        englishSpaceKeyPressed.set(false)

        if (insertString.isNotEmpty()) {
            val insertPosition = insertString.last()
            insertPosition.let { c ->
                if (!c.isHiragana()) {
                    c.getDakutenSmallChar()?.let { dakutenChar ->
                        setStringBuilderForConvertStringInHiragana(dakutenChar, sb, insertString)
                    }
                }
            }
        } else {
            if (!onKeyboardSwitchLongPressUp && tenkeyShowIMEButtonPreference == true) {
                switchNextKeyboard()
            }
        }
    }

    private fun handleDakutenSmallLetterKey(
        sb: StringBuilder,
        isFlick: Boolean,
        char: Char?,
        insertString: String,
        mainView: MainLayoutBinding,
        gestureType: GestureType
    ) {
    }

    private fun setKeyTouch(
        key: Char, insertString: String, sb: StringBuilder,
    ) {
        suggestionClickNum = 0
        _dakutenPressed.value = false
        englishSpaceKeyPressed.set(false)
        lastFlickConvertedNextHiragana.set(false)
        onDeleteLongPressUp.set(false)
        isContinuousTapInputEnabled.set(false)
        if (isHenkan.get()) {
            clearBunsetsuConversionSession()
            finishComposingText()
            setComposingText("", 0)
            _inputString.update {
                key.toString()
            }
            isHenkan.set(false)
            henkanPressedWithBunsetsuDetect = false
            suggestionAdapter?.updateHighlightPosition(RecyclerView.NO_POSITION)
            isFirstClickHasStringTail = false
        } else {
            setCurrentInputCharacter(
                key, insertString, sb
            )
        }
    }

    private fun setConvertLetterInJapaneseFromButton(
        suggestions: List<Candidate>,
        isSpaceKey: Boolean,
        mainView: MainLayoutBinding,
        insertString: String
    ) {
        if (suggestionClickNum > suggestions.size) suggestionClickNum = 0
        val listIterator = suggestions.listIterator((suggestionClickNum - 1).coerceAtLeast(0))
        Timber.d("setConvertLetterInJapaneseFromButton ${listIterator.hasPrevious()} ${listIterator.hasNext()} $isSpaceKey")
        when {
            !listIterator.hasPrevious() && isSpaceKey -> {
                setSuggestionComposingText(suggestions, insertString)
                val selectedIndex = (suggestionClickNum - 1).coerceAtLeast(0)
                mainView.suggestionRecyclerView.smoothScrollToPosition(selectedIndex)
                suggestionAdapter?.updateHighlightPosition(selectedIndex)
            }

            !listIterator.hasPrevious() && !isSpaceKey -> {
                setSuggestionComposingText(suggestions, insertString)
                val selectedIndex = (suggestionClickNum - 1).coerceAtLeast(0)
                mainView.suggestionRecyclerView.smoothScrollToPosition(selectedIndex)
                suggestionAdapter?.updateHighlightPosition(selectedIndex)
            }

            listIterator.hasNext() && isSpaceKey -> {
                if (suggestionClickNum > suggestions.size) suggestionClickNum = 0
                setSuggestionComposingText(suggestions, insertString)
            }

            listIterator.hasNext() && !isSpaceKey -> {
                if (suggestionClickNum > suggestions.size) suggestionClickNum = 0
                setSuggestionComposingText(suggestions, insertString)
            }
        }
    }

    private fun setSpaceKeyActionEnglishAndNumberNotEmpty(insertString: String, space: String = " ") {
        Timber.d("setSpaceKeyActionEnglishAndNumberNotEmpty: $insertString ${stringInTail.get()}")
        if (stringInTail.get().isNotEmpty()) {
            val extractedText = getExtractedText(ExtractedTextRequest(), 0)
            val currentCursorPosition = extractedText?.selectionEnd ?: 0
            commitText("$insertString$space$stringInTail", 1)
            val newCursorPosition =
                (currentCursorPosition - stringInTail.get().length + 1).coerceAtLeast(0)
            stringInTail.set("")
            setSelection(newCursorPosition, newCursorPosition)
            Timber.d("setSpaceKeyActionEnglishAndNumberNotEmpty: $currentCursorPosition ${extractedText?.text}")
        } else {
            commitText("$insertString$space", 1)
        }
        _inputString.update {
            ""
        }
        if (isHenkan.get()) {
            setSuggestionAdapterSuggestionsOnMain(emptyList())
            isHenkan.set(false)
            henkanPressedWithBunsetsuDetect = false
            suggestionClickNum = 0
            suggestionAdapter?.updateHighlightPosition(-1)
        }
    }

    /**
     * Commits the raw composing text and inserts one half-width space at the
     * logical cursor position. The helper replaces the rendered composition
     * with its tail, then inserts the left text and space before that tail.
     */
    private fun handleCommitAndInsertSpace() {
        if (dispatchDirectSpaceIfNeeded()) return

        if (currentInputConnection == null) return
        if (!commitRawTextAndInsertSpace(inputString.value, stringInTail.get())) return

        clearSuggestionStateAfterCommit()
        resetFlagsEnterKeyNotHenkan()
    }

    private fun setSpaceKeyActionEnglishAndNumberEmpty(isFlick: Boolean) {
        Timber.d("setSpaceKeyActionEnglishAndNumberEmpty: $isFlick ${stringInTail.get()}")
        if (stringInTail.get().isNotEmpty()) {
            commitText(" $stringInTail", 1)
            stringInTail.set("")
        } else {
            mainLayoutBinding?.let { mainView ->
                commitText(
                    resolveEmptySpaceForCurrentMode(
                        isFlick = isFlick,
                        currentInputMode = currentInputModeForSession
                    ),
                    1
                )
            }
        }
        _inputString.update { "" }
        if (isHenkan.get()) {
            setSuggestionAdapterSuggestionsOnMain(emptyList())
            isHenkan.set(false)
            henkanPressedWithBunsetsuDetect = false
            suggestionClickNum = 0
            suggestionAdapter?.updateHighlightPosition(-1)
        }
    }

    private var isFirstClickHasStringTail = false

    private fun setSuggestionComposingText(suggestions: List<Candidate>, insertString: String) {
        if (suggestionClickNum == 1 && stringInTail.get().isNotEmpty()) {
            isFirstClickHasStringTail = true
        }

        Timber.d("setSuggestionComposingText: $isFirstClickHasStringTail $suggestionClickNum ${stringInTail.get()}")

        val index = resolveNonLoadingCandidateIndex(
            suggestions = suggestions,
            insertString = insertString,
            requestedIndex = (suggestionClickNum - 1).coerceAtLeast(0)
        ) ?: return
        if (suggestionClickNum <= 0) suggestionClickNum = 1
        suggestionClickNum = index + 1
        suggestionAdapter?.updateHighlightPosition(index)

        val nextSuggestion = suggestions[index]
        val candidateType = nextSuggestion.type.toInt()
        val suggestionText = nextSuggestion.string
        val suggestionLength = nextSuggestion.length.toInt()
        if (candidateType == 5 || candidateType == 7 || candidateType == 8) {
            val tail = insertString.substring(suggestionLength)
            if (!isFirstClickHasStringTail) stringInTail.set(tail)
        } else if (candidateType == 15) {
            val (correctedReading) = nextSuggestion.string.correctReading()
            val fullText = correctedReading + stringInTail
            applyComposingText(
                text = fullText,
                highlightLength = correctedReading.length,
                backgroundColor = if (customComposingTextPreference == true) {
                    inputConversionBackgroundColor
                        ?: getColor(com.kazumaproject.core.R.color.orange)
                } else {
                    getColor(com.kazumaproject.core.R.color.orange)
                },
                textColor = if (customComposingTextPreference == true) {
                    inputConversionTextColor
                } else {
                    null
                }
            )
            return
        }
        val fullText = suggestionText + stringInTail
        applyComposingText(
            text = fullText,
            highlightLength = suggestionText.length,
            backgroundColor = if (customComposingTextPreference == true) {
                inputConversionBackgroundColor
                    ?: getColor(com.kazumaproject.core.R.color.orange)
            } else {
                getColor(com.kazumaproject.core.R.color.orange)
            },
            textColor = if (customComposingTextPreference == true) {
                inputConversionTextColor
            } else {
                null
            }
        )
    }

    /**
     * ComposingTextを適用する（ハイライト指定あり）
     */
    private fun applyComposingText(
        text: String,
        highlightLength: Int,
        @ColorInt backgroundColor: Int,
        @ColorInt textColor: Int? = null
    ) {
        applyComposingTextRange(
            text = text,
            highlightStart = 0,
            highlightEnd = highlightLength,
            backgroundColor = backgroundColor,
            textColor = textColor
        )
    }

    private fun applyComposingTextRange(
        text: String,
        highlightStart: Int,
        highlightEnd: Int,
        @ColorInt backgroundColor: Int,
        @ColorInt textColor: Int? = null
    ) {
        val spannableString = SpannableString(text)
        val safeStart = highlightStart.coerceIn(0, text.length)
        val safeEnd = highlightEnd.coerceIn(safeStart, text.length)
        val spanFlag = Spannable.SPAN_EXCLUSIVE_EXCLUSIVE or Spannable.SPAN_COMPOSING

        spannableString.apply {
            // 背景色
            setSpan(
                BackgroundColorSpan(backgroundColor),
                safeStart,
                safeEnd,
                spanFlag
            )

            // テキスト色
            textColor?.let { color ->
                setSpan(
                    ForegroundColorSpan(color),
                    safeStart,
                    safeEnd,
                    spanFlag
                )
            }

            if (text.isNotEmpty()) {
                setSpan(
                    UnderlineSpan(),
                    0,
                    text.length,
                    spanFlag
                )
            }
        }

        setComposingText(spannableString, 1)
    }

    private fun setNextReturnInputCharacter(insertString: String) {
        _dakutenPressed.value = true
        englishSpaceKeyPressed.set(false)
        val sb = StringBuilder()
        if (insertString.isNotEmpty()) {
            val insertPosition = insertString.last()
            insertPosition.let { c ->
                c.getNextReturnInputChar()?.let { charForReturn ->
                    appendCharToStringBuilder(
                        charForReturn, insertString, sb
                    )
                }
            }
        }
    }

    private fun toggleEmojiKeyboard() {
        _keyboardSymbolViewState.value = SymbolKeyboardState(
            isShown = !_keyboardSymbolViewState.value.isShown
        )
        stringInTail.set("")
        finishComposingText()
        setComposingText("", 0)
        _inputString.update { "" }
    }

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override fun getTextBeforeCursor(p0: Int, p1: Int): CharSequence? {
        return currentInputConnection?.getTextBeforeCursor(p0, p1)
    }

    override fun getTextAfterCursor(p0: Int, p1: Int): CharSequence? {
        return currentInputConnection?.getTextAfterCursor(p0, p1)
    }

    override fun getSelectedText(p0: Int): CharSequence? {
        return currentInputConnection?.getSelectedText(p0)
    }

    override fun getCursorCapsMode(p0: Int): Int {
        val connection = currentInputConnection ?: return 0
        return connection.getCursorCapsMode(p0)
    }

    override fun getExtractedText(p0: ExtractedTextRequest?, p1: Int): ExtractedText? {
        return currentInputConnection?.getExtractedText(p0, p1)
    }

    override fun deleteSurroundingText(p0: Int, p1: Int): Boolean {
        val connection = currentInputConnection ?: return false
        flickInputPreviewCoordinator.cancel(restore = true)
        val deleted = connection.deleteSurroundingText(p0, p1)
        if (deleted) editorMutationRevision.advance()
        return deleted
    }

    override fun deleteSurroundingTextInCodePoints(p0: Int, p1: Int): Boolean {
        val connection = currentInputConnection ?: return false
        flickInputPreviewCoordinator.cancel(restore = true)
        val deleted = connection.deleteSurroundingTextInCodePoints(p0, p1)
        if (deleted) editorMutationRevision.advance()
        return deleted
    }

    override fun setComposingText(p0: CharSequence?, p1: Int): Boolean {
        val connection = currentInputConnection ?: return false
        // ほかの経路（次の打鍵のかな・カタカナ・チップ・削除など）が書いた: 待っていたラティスの 1 位は捨てる
        if (!composingGateWriting) clearComposingGate()
        return composingTextArbiter.setCanonical(p0, p1)
    }

    override fun setComposingRegion(p0: Int, p1: Int): Boolean {
        val connection = currentInputConnection ?: return false
        flickInputPreviewCoordinator.cancel(restore = true)
        return connection.setComposingRegion(p0, p1)
    }

    override fun finishComposingText(): Boolean {
        val connection = currentInputConnection ?: return false
        // 並べ替え待ちの間の確定（選択・記号・向きの変更など、読みがまだ入力中のもの）: かな・前の 1 位のままにせず、
        // 最終 1 位（来ていれば）かラティスの 1 位を書いてから確定。読みが既に変わった・空なら書かない（削除の後始末など）。
        if (composingGate.isWaiting(inputString.value)) flushComposingGateBeforeCommit()
        flickInputPreviewCoordinator.cancel(restore = true)
        val finished = composingTextArbiter.finishCanonical()
        return finished
    }

    override fun commitText(p0: CharSequence?, p1: Int): Boolean {
        val connection = currentInputConnection ?: return false
        clearComposingGate()
        flickInputPreviewCoordinator.cancel(restore = true)
        val committed = connection.commitText(p0, p1)
        if (committed) {
            editorMutationRevision.advance()
            composingTextArbiter.markCanonicalFinished()
        }
        return committed
    }

    override fun commitCompletion(p0: CompletionInfo?): Boolean {
        val connection = currentInputConnection ?: return false
        flickInputPreviewCoordinator.cancel(restore = true)
        val committed = connection.commitCompletion(p0)
        if (committed) editorMutationRevision.advance()
        return committed
    }

    override fun commitCorrection(p0: CorrectionInfo?): Boolean {
        val connection = currentInputConnection ?: return false
        flickInputPreviewCoordinator.cancel(restore = true)
        val committed = connection.commitCorrection(p0)
        if (committed) editorMutationRevision.advance()
        return committed
    }

    override fun setSelection(p0: Int, p1: Int): Boolean {
        val connection = currentInputConnection ?: return false
        flickInputPreviewCoordinator.cancel(restore = true)
        val changed = connection.setSelection(p0, p1)
        if (changed) editorMutationRevision.advance()
        return changed
    }

    override fun performEditorAction(p0: Int): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.performEditorAction(p0)
    }

    override fun performContextMenuAction(p0: Int): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.performContextMenuAction(p0)
    }

    override fun beginBatchEdit(): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.beginBatchEdit()
    }

    override fun endBatchEdit(): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.endBatchEdit()
    }

    override fun sendKeyEvent(p0: KeyEvent?): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.sendKeyEvent(p0)
    }

    override fun clearMetaKeyStates(p0: Int): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.clearMetaKeyStates(p0)
    }

    override fun reportFullscreenMode(p0: Boolean): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.reportFullscreenMode(p0)
    }

    override fun performPrivateCommand(p0: String?, p1: Bundle?): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.performPrivateCommand(p0, p1)
    }

    override fun requestCursorUpdates(p0: Int): Boolean {
        val connection = currentInputConnection ?: return false
        return connection.requestCursorUpdates(p0)
    }

    override fun getHandler(): Handler? {
        return currentInputConnection?.handler
    }

    override fun closeConnection() {
        val connection = currentInputConnection ?: return
        return connection.closeConnection()
    }

    override fun commitContent(
        inputContent: InputContentInfo, flags: Int, opts: Bundle?
    ): Boolean {
        val connection = currentInputConnection ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N_MR1) {
            connection.commitContent(inputContent, flags, opts)
        } else {
            false
        }
    }

    override fun onToggled(isEnabled: Boolean) {
        isClipboardHistoryFeatureEnabled = isEnabled
        appPreference.clipboard_history_enable = isEnabled
    }

}
