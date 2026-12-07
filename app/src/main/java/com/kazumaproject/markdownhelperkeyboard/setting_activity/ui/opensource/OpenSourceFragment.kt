package com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.opensource

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import androidx.navigation.fragment.findNavController
import com.kazumaproject.markdownhelperkeyboard.R
import com.kazumaproject.markdownhelperkeyboard.databinding.FragmentOpenSourceBinding
import com.kazumaproject.markdownhelperkeyboard.setting_activity.other.LicenseDialogLicense
import com.kazumaproject.markdownhelperkeyboard.setting_activity.other.MozcLicense
import com.kazumaproject.markdownhelperkeyboard.setting_activity.other.NeologdLicense
import com.kazumaproject.markdownhelperkeyboard.setting_activity.other.ShuntorgeLicense
import com.kazumaproject.markdownhelperkeyboard.setting_activity.other.WikiLicense
import com.kazumaproject.markdownhelperkeyboard.setting_activity.other.WikiTextLicense
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingsListCardDecoration
import com.kazumaproject.markdownhelperkeyboard.setting_activity.ui.setting.SettingsListCards
import de.psdev.licensesdialog.LicensesDialog
import de.psdev.licensesdialog.licenses.ApacheSoftwareLicense20
import de.psdev.licensesdialog.licenses.MITLicense
import de.psdev.licensesdialog.model.Notice

class OpenSourceFragment : Fragment() {

    private data class LicenseEntry(
        val label: String,
        val onClick: () -> Unit,
    )

    private var _binding: FragmentOpenSourceBinding? = null
    private val binding get() = _binding!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        (activity as AppCompatActivity).supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
        }
    }

    override fun onResume() {
        super.onResume()
        (activity as AppCompatActivity).supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOpenSourceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupToolbarAndMenu()

        val licenses = buildLicenseEntries()
        binding.openSourceLicenseList.apply {
            adapter = LicenseAdapter(licenses)
            addItemDecoration(SettingsListCardDecoration())
        }
    }

    private fun buildLicenseEntries(): List<LicenseEntry> {
        val entries = mutableListOf<LicenseEntry>()
        val apacheLicenses = listOf(
            "androidx.core:core-ktx",
            "androidx.appcompat:appcompat",
            "com.google.android.material:material",
            "androidx.constraintlayout:constraintlayout",
            "androidx.preference:preference-ktx",
            "androidx.lifecycle:lifecycle-extensions",
            "androidx.lifecycle:lifecycle-livedata-ktx",
            "androidx.lifecycle:lifecycle-runtime-ktx",
            "androidx.lifecycle:lifecycle-viewmodel-ktx",
            "com.google.dagger:hilt-android",
            "com.google.dagger:hilt-android-compiler",
            "androidx.lifecycle:lifecycle-livedata-ktx",
            "androidx.hilt:hilt-compiler",
            "androidx.room:room-runtime",
            "androidx.room:room-compiler",
            "androidx.room:room-ktx",
            "androidx.navigation:navigation-fragment-ktx",
            "androidx.navigation:navigation-ui-ktx",
        )

        apacheLicenses.forEach { name ->
            entries += LicenseEntry(name) {
                showLicenseDialog(
                    title = "Apache Software License",
                    notice = Notice(
                        name,
                        "",
                        "Copyright (c) 2005-2011, The Android Open Source Project",
                        ApacheSoftwareLicense20()
                    )
                )
            }
        }

        entries += LicenseEntry("org.jetbrains.kotlinx:kotlinx-coroutines-core") {
            showLicenseDialog(
                title = "MIT Software License",
                notice = Notice(
                    "org.jetbrains.kotlinx:kotlinx-coroutines-core",
                    "",
                    "Copyright (c) 2018 Wellington Costa",
                    MITLicense()
                )
            )
        }

        entries += LicenseEntry("de.psdev.licensesdialog:licensesdialog") {
            showLicenseDialog(
                title = "Apache License",
                notice = Notice(
                    "de.psdev.licensesdialog:licensesdialog",
                    "https://github.com/PSDev/LicensesDialog.git",
                    "Apache License",
                    LicenseDialogLicense()
                )
            )
        }

        entries += LicenseEntry("mozc") {
            showLicenseDialog(
                title = "Copyright 2010-2018, Google Inc.",
                notice = Notice(
                    "mozc",
                    "https://github.com/google/mozc",
                    "Copyright 2010-2018, Google Inc.",
                    MozcLicense()
                )
            )
        }

        entries += LicenseEntry("com.github.MasayukiSuda:BubbleLayout") {
            showLicenseDialog(
                title = "MIT License",
                notice = Notice(
                    "com.github.MasayukiSuda:BubbleLayout",
                    "https://github.com/MasayukiSuda/BubbleLayout",
                    "Copyright 2016 MasayukiSuda",
                    MITLicense()
                )
            )
        }

        entries += LicenseEntry("jawiki-latest-pages-articles-multistream-index.txt: CC BY-SA") {
            showLicenseDialog(
                title = "jawiki-latest-pages-articles-multistream-index.txt: CC BY-SA",
                notice = Notice(
                    "jawiki-latest-pages-articles-multistream-index.txt: CC BY-SA",
                    "https://ja.wikipedia.org/wiki/Wikipedia:%E3%82%A6%E3%82%A3%E3%82%AD%E3%83%9A%E3%83%87%E3%82%A3%E3%82%A2%E3%82%92%E4%BA%8C%E6%AC%A1%E5%88%A9%E7%94%A8%E3%81%99%E3%82%8B",
                    "Wikipedia CC BY-SA",
                    WikiLicense()
                )
            )
        }

        entries += LicenseEntry("mecab-ipadic-neologd") {
            showLicenseDialog(
                title = "mecab-ipadic-neologd",
                notice = Notice(
                    "mecab-ipadic-neologd",
                    "https://github.com/neologd/mecab-ipadic-neologd/blob/master/COPYING",
                    "2015-2019 Toshinori Sato (@overlast)",
                    NeologdLicense()
                )
            )
        }

        entries += LicenseEntry("merge-ut-dictionaries") {
            showLicenseDialog(
                title = "merge-ut-dictionaries",
                notice = Notice(
                    "merge-ut-dictionaries",
                    "https://github.com/utuhiro78/merge-ut-dictionaries/blob/main/LICENSE",
                    "",
                    ApacheSoftwareLicense20()
                )
            )
        }

        entries += LicenseEntry("Salesforce/wikitext") {
            showLicenseDialog(
                title = "Salesforce/wikitext",
                notice = Notice(
                    "Salesforce/wikitext",
                    "https://huggingface.co/datasets/Salesforce/wikitext",
                    "Creative Commons Attribution-ShareAlike License (CC BY-SA 4.0)",
                    WikiTextLicense()
                )
            )
        }

        listOf(
            "com.afollestad.material-dialogs:core:3.3.0",
            "com.afollestad.material-dialogs:color:3.3.0"
        ).forEach { name ->
            entries += LicenseEntry(name) {
                showLicenseDialog(
                    title = name,
                    notice = Notice(
                        name,
                        "https://github.com/afollestad/material-dialogs",
                        "Copyright 2018 Aidan Follestad",
                        LicenseDialogLicense()
                    )
                )
            }
        }

        entries += LicenseEntry("shuntelligence S9（変換モデル・推論エンジン）") {
            showLicenseDialog(
                title = "MIT License",
                notice = Notice(
                    "shuntelligence S9（shunti IME）",
                    "https://github.com/shuntilettuce/Japanese-IME-for-HarmonyOS-next",
                    "Copyright (c) 2026 shuntilettuce",
                    MITLicense()
                )
            )
        }

        entries += LicenseEntry("shuntorge（S9 の辞書）: CC BY-SA 4.0") {
            showLicenseDialog(
                title = "shuntorge: CC BY-SA 4.0",
                notice = Notice(
                    "shuntorge（kkc_lex.bin）",
                    "https://github.com/shuntilettuce/Japanese-IME-for-HarmonyOS-next/blob/main/DATA_SOURCES.md",
                    "shuntilettuce; Wikipedia contributors, Japanese Wikipedia; Electronic Dictionary Research and Development Group (JMdict/EDICT)",
                    ShuntorgeLicense()
                )
            )
        }

        return entries
    }

    private fun showLicenseDialog(title: String, notice: Notice) {
        LicensesDialog.Builder(requireContext())
            .setTitle(title)
            .setNotices(notice)
            .setNoticesCssStyle(darkNoticesCss())
            .setCloseText(R.string.st_close)
            .build()
            .show()
    }

    private fun setupToolbarAndMenu() {
        (activity as? AppCompatActivity)?.supportActionBar?.apply {
            title = getString(R.string.st_licenses)
            setDisplayHomeAsUpEnabled(true)
        }

        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) = Unit

            override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                return when (menuItem.itemId) {
                    android.R.id.home -> {
                        findNavController().popBackStack()
                        true
                    }

                    else -> false
                }
            }
        }, viewLifecycleOwner, Lifecycle.State.RESUMED)
    }

    /** ライセンス本文（WebView）をダイアログと同じ暗い色にする。 */
    private fun darkNoticesCss(): String {
        val root = binding.root
        fun hex(attr: Int): String =
            String.format("#%06X", 0xFFFFFF and MaterialColors.getColor(root, attr))
        val surface = hex(com.google.android.material.R.attr.colorSurfaceContainerHigh)
        val surfaceHighest = hex(com.google.android.material.R.attr.colorSurfaceContainerHighest)
        val onSurface = hex(com.google.android.material.R.attr.colorOnSurface)
        val onSurfaceVariant = hex(com.google.android.material.R.attr.colorOnSurfaceVariant)
        val primary = hex(androidx.appcompat.R.attr.colorPrimary)
        return "body { font-family: sans-serif; overflow-wrap: break-word; " +
            "background-color: $surface; color: $onSurface; } " +
            "a { color: $primary; } p.license { background: transparent; } " +
            "pre { background-color: $surfaceHighest; color: $onSurfaceVariant; padding: 1em; " +
            "border-radius: 12px; white-space: pre-wrap; }"
    }

    private class LicenseAdapter(
        private val entries: List<LicenseEntry>,
    ) : RecyclerView.Adapter<LicenseAdapter.Holder>() {

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(android.R.id.title)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.settings_pref_row, parent, false)
            view.findViewById<View>(android.R.id.summary).visibility = View.GONE
            view.findViewById<View>(android.R.id.widget_frame).visibility = View.GONE
            SettingsListCards.prepare(view)
            return Holder(view)
        }

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = entries[position]
            holder.title.text = entry.label
            holder.itemView.setOnClickListener { entry.onClick() }
        }
    }
}
