package com.kazumaproject.markdownhelperkeyboard.dictionary_override

import android.content.Context
import android.content.res.AssetFileDescriptor
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DictionarySourceResolver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: DictionaryOverrideStore,
) {
    fun openForKey(key: DictionaryFileKey): InputStream =
        if (shouldUseOverride(key)) openOverrideForKey(key) else openBundledForKey(key)

    fun openForKeyInPlan(
        key: DictionaryFileKey,
        forceOverrideKeys: Set<DictionaryFileKey> = emptySet(),
        forceOverrideCategories: Set<DictionaryCategory> = emptySet(),
    ): InputStream =
        if (shouldUseOverrideInPlan(key, forceOverrideKeys, forceOverrideCategories)) {
            openOverrideForKey(key)
        } else {
            openBundledForKey(key)
        }

    fun openBundledForKey(key: DictionaryFileKey): InputStream =
        context.assets.open(DictionaryFileSpecs.get(key).bundledAssetPath)

    fun openBundledAsset(assetPath: String): InputStream = context.assets.open(assetPath)

    /** 読み込み済み S9 辞書の場所（S9Engine.DIR / LEX と同じ）。 */
    fun s9LexiconFile(): File = File(File(context.filesDir, "s9"), "kkc_lex.bin")

    /** 同梱資産があるか（補助辞書は APK から外してあるので、無い場合は Missing として扱う）。 */
    fun bundledAssetExists(assetPath: String): Boolean {
        val dir = assetPath.substringBeforeLast('/', "")
        val name = assetPath.substringAfterLast('/')
        return runCatching { context.assets.list(dir)?.contains(name) == true }.getOrDefault(false)
    }

    fun openBundledAssetFileDescriptor(assetPath: String): AssetFileDescriptor =
        context.assets.openFd(assetPath)

    fun openOverrideForKey(key: DictionaryFileKey): InputStream = store.openOverride(key)

    fun shouldUseOverride(key: DictionaryFileKey): Boolean {
        val spec = DictionaryFileSpecs.get(key)
        if (!store.isValidOverride(key)) return false
        return if (spec.partOfTripleDictionary) {
            shouldUseOverrideCategory(spec.category)
        } else {
            store.isExternalEnabledForKey(key)
        }
    }

    fun shouldUseOverrideInPlan(
        key: DictionaryFileKey,
        forceOverrideKeys: Set<DictionaryFileKey> = emptySet(),
        forceOverrideCategories: Set<DictionaryCategory> = emptySet(),
    ): Boolean {
        val spec = DictionaryFileSpecs.get(key)
        if (!store.isValidOverride(key)) return false
        if (key in forceOverrideKeys) return true
        return if (spec.partOfTripleDictionary) {
            spec.category in forceOverrideCategories || shouldUseOverrideCategory(spec.category)
        } else {
            store.isExternalEnabledForKey(key)
        }
    }

    fun shouldUseOverrideCategory(category: DictionaryCategory): Boolean =
        store.isExternalEnabledForCategory(category) && isTripleComplete(category)

    fun isTripleComplete(category: DictionaryCategory): Boolean =
        DictionaryFileSpecs.forCategory(category).all { store.isValidOverride(it.key) }

    fun hasValidOverride(key: DictionaryFileKey): Boolean = store.isValidOverride(key)

    fun isOptionalBundledEnabled(category: DictionaryCategory): Boolean =
        store.isOptionalBundledEnabled(category)

    fun resolveCategoryLoadState(category: DictionaryCategory): DictionaryCategoryLoadState {
        val specs = DictionaryFileSpecs.forCategory(category)
        val hasAny = specs.any { store.hasOverride(it.key) }
        val hasAll = specs.all { store.hasOverride(it.key) }
        val validAll = specs.all { store.isValidOverride(it.key) }
        val hasInvalid = specs.any {
            store.hasOverride(it.key) &&
                (store.getOverrideMetadata(it.key)?.validationStatus == ValidationStatus.INVALID)
        }

        if (specs.all { !it.partOfTripleDictionary }) {
            return DictionaryCategoryLoadState.Bundled
        }
        if (category == DictionaryCategory.ENGLISH_READING &&
            !store.isOptionalBundledEnabled(category)
        ) {
            return DictionaryCategoryLoadState.Disabled
        }
        if (hasInvalid) return DictionaryCategoryLoadState.Invalid
        // wiki・地名・人名は同梱に戻した（2026-12-29）。neologd・web等、同梱していない
        // 補助辞書は外部辞書が無ければ Missing。設定でオンでも読みに行って落ちないようにする。
        if (category.isOptionalMozcUt() && !validAll &&
            specs.none { bundledAssetExists(it.bundledAssetPath) }
        ) {
            return DictionaryCategoryLoadState.Missing
        }
        if (hasAny && (!hasAll || !validAll)) return DictionaryCategoryLoadState.Partial
        if (validAll && store.isExternalEnabledForCategory(category)) return DictionaryCategoryLoadState.User
        if (category.isDisableableBundledDictionary()) {
            return if (store.isOptionalBundledEnabled(category)) {
                DictionaryCategoryLoadState.Bundled
            } else {
                DictionaryCategoryLoadState.Disabled
            }
        }
        return DictionaryCategoryLoadState.Bundled
    }
}
