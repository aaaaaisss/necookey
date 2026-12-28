package com.kazumaproject.markdownhelperkeyboard.custom_keyboard.seed

import android.content.Context
import com.kazumaproject.custom_keyboard.layout.KeyboardDefaultLayouts
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.repository.KeyboardRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * necookey: the custom keyboard is the only input keyboard, so at least one custom layout must
 * always exist. [ensureDefaultLayout] stores the built-in flick kana template as a normal custom
 * layout whenever there are none: on a fresh install, for existing users upgrading from a version
 * that still had tenkey/QWERTY (checked once at app start via [needsStartupCheck]), and from the
 * IME whenever the user deletes their last layout.
 */
object NecookeyDefaultLayoutSeeder {
    private const val PREFS = "necookey_seed"
    // v3: also repair defaults seeded without flick mappings (label-keyed template bug).
    private const val KEY_CHECKED = "default_flick_layout_checked_v3"
    private val mutex = Mutex()

    fun needsStartupCheck(context: Context): Boolean =
        !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CHECKED, false)

    /** Startup variant: runs [ensureDefaultLayout] and records that the check happened. */
    suspend fun seedIfNeeded(context: Context, repository: KeyboardRepository) {
        if (ensureDefaultLayout(context, repository)) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_CHECKED, true).commit()
        }
    }

    /**
     * Inserts the default layout when no custom layout exists.
     * @return true when the check completed (layout present or inserted), false on failure.
     */
    suspend fun ensureDefaultLayout(context: Context, repository: KeyboardRepository): Boolean =
        mutex.withLock {
            runCatching {
                val template = KeyboardDefaultLayouts.createFlickKanaTemplateLayout(isDefaultKey = true)
                if (repository.getLayoutsNotFlow().isEmpty()) {
                    val id = repository.saveLayout(
                        layout = template,
                        name = context.getString(R.string.template_flick_kana_cursor),
                        id = null,
                    )
                    Timber.i("necookey: inserted default flick layout id=%d", id)
                } else {
                    val repaired = repository.repairLayoutsMissingFlickMappings(template)
                    if (repaired > 0) {
                        Timber.i("necookey: repaired %d layout(s) missing flick mappings", repaired)
                    }
                }
                true
            }.getOrElse {
                Timber.e(it, "necookey: ensuring default flick layout failed")
                false
            }
        }
}
