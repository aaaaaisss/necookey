# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# com.kazumaproject.core.domain.extensions.hide the original source file name.
#-renamesourcefileattribute SourceFile

-keep class com.kazumaproject.markdownhelperkeyboard.user_dictionary.database.UserWord { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.custom_keyboard.data.** { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.custom_keyboard.import_export.** { *; }
-keep class com.kazumaproject.custom_keyboard.data.** { *; }
-keep enum com.kazumaproject.custom_keyboard.data.KeyboardLayoutUsageMode { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.learning.database.LearnEntity { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.clipboard_history.database.ClipboardHistoryItem { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.custom_romaji.database.RomajiMapEntity { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ng_word.database.NgWord { *; }
# Gson reads these fields reflectively when importing both old and new NG word backups.
-keep class com.kazumaproject.markdownhelperkeyboard.ng_word.NgWordBackup$NgWordBackupEntry { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.setting_activity.backup.PrefBackup { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.setting_activity.backup.PrefEntry { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.system_user_dictionary.database.SystemUserDictionaryEntry { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ngram_rule.ui.NgramRuleBackup { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ngram_rule.ui.NgramRuleBackupItem { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ngram_rule.ui.LegacyNgramRuleBackup { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ngram_rule.ui.TwoNodeRuleBackup { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ngram_rule.ui.ThreeNodeRuleBackup { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.ngram_rule.ui.NodeFeatureInput { *; }

# Keep Gson generic type metadata and annotations used by backup import/export parsing.
-keepattributes Signature
-keepattributes RuntimeVisibleAnnotations
-keepattributes RuntimeInvisibleAnnotations
-keepattributes *Annotation*
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Legacy data compatibility: Pair fields may still appear in old JSON payloads.
-keep class kotlin.Pair { *; }


# necookey: keep class/member names (readable crash traces; Gson/enum names stored in prefs and
# backups stay stable across builds). R8 still removes unused code and optimizes.
-dontobfuscate
# Gson (de)serializes these reflectively: keep their fields so R8 does not drop "unread" ones.
-keepclassmembers enum * { <fields>; }
-keep class com.kazumaproject.markdownhelperkeyboard.dictionary_override.DictionaryOverrideMetadata { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.setting_activity.circular_slot.CircularSlotActionSetting { *; }
-keep class com.kazumaproject.markdownhelperkeyboard.clipboard_history.dto.** { *; }

# S9 (JNI, 2026-12-07 local experiment): native method names are bound by symbol name.
-keep class com.kazumaproject.markdownhelperkeyboard.s9.S9Native { *; }

# h1213 S5: release plants no Timber tree (Application plants DebugTree only in debug), so d/v calls are no-ops.
# Remove them in release so their message templates are not built on every keystroke. w/e/i are kept.
# Off switch: delete this block.
-assumenosideeffects class timber.log.Timber {
    public static *** d(...);
    public static *** v(...);
}
-assumenosideeffects class timber.log.Timber$Forest {
    public *** d(...);
    public *** v(...);
}

# S9 (JNI, AI marks 2026-12-15): native method names are bound by symbol name.
-keep class com.kazumaproject.markdownhelperkeyboard.s9.S9Native { *; }
