/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.AsyncTask
import android.os.Bundle
import android.os.Environment
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java8.nio.file.Paths
import kotlin.random.Random
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.util.ApkSmartRename
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.showToast

/**
 * Installed-app manager laid out after MoDuBox: a user/system segmented list with search,
 * sorting and refresh, plus backup (copy the APK to `backups/apps` named
 * `应用名-v版本名.apk`), uninstall and open actions.
 */
class AppManagerActivity : AppActivity() {

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val versionName: String?,
        val versionCode: Long,
        val size: Long,
        val installTime: Long,
        val isSystem: Boolean,
        val icon: Drawable?
    )

    private enum class SortBy { NAME, SIZE, INSTALL_TIME }

    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: Adapter
    private lateinit var emptyText: android.view.View
    private lateinit var summaryText: android.widget.TextView

    private var userApps: List<AppEntry> = emptyList()
    private var systemApps: List<AppEntry> = emptyList()

    private var showUserApps = true
    private var query: String = ""
    private var sortBy: SortBy = SortBy.NAME
    private var ascending: Boolean = true
    private var isLoading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_manager)
        title = getString(R.string.navigation_app_manager_title)
        // Keep the content below the status bar instead of drawing into it.
        findViewById<android.view.View>(R.id.appManagerLayout).fitsSystemWindows = true
        emptyText = findViewById(R.id.appManagerEmptyText)
        summaryText = findViewById(R.id.summaryText)
        recyclerView = findViewById(R.id.recyclerView)
        recyclerView.layoutManager = LinearLayoutManager(this)
        adapter = Adapter()
        recyclerView.adapter = adapter
        findViewById<android.view.View>(R.id.sortButton).setOnClickListener { showSortMenu(it) }
        findViewById<android.view.View>(R.id.refreshButton).setOnClickListener { loadApps() }
        findViewById<android.widget.EditText>(R.id.searchEdit).apply {
            doAfterTextChanged { text ->
                query = text?.toString()?.trim().orEmpty()
                applyAndRender()
            }
            setOnEditorActionListener { _, actionId, _ ->
                actionId == EditorInfo.IME_ACTION_SEARCH
            }
        }
        findViewById<MaterialButtonToggleGroup>(R.id.filterToggleGroup).addOnButtonCheckedListener {
                _, checkedId, isChecked ->
            if (!isChecked) {
                return@addOnButtonCheckedListener
            }
            showUserApps = checkedId == R.id.userAppsButton
            applyAndRender()
        }
        restoreSortSettings()
        loadApps()
    }

    override fun onResume() {
        super.onResume()
        // Reflect installs/uninstalls performed from the backup or uninstall screens.
        if (!isLoading) {
            loadApps()
        }
    }

    private fun restoreSortSettings() {
        val preferences = defaultSharedPreferences
        sortBy = when (preferences.getString(PREF_SORT_BY, SortBy.NAME.name)) {
            SortBy.SIZE.name -> SortBy.SIZE
            SortBy.INSTALL_TIME.name -> SortBy.INSTALL_TIME
            else -> SortBy.NAME
        }
        ascending = preferences.getBoolean(PREF_SORT_ASCENDING, true)
    }

    private fun showSortMenu(anchor: android.view.View) {
        PopupMenu(this, anchor).apply {
            menu.add(if (ascending) R.string.app_manager_sort_ascending else R.string.app_manager_sort_descending)
                .setOnMenuItemClickListener {
                    ascending = !ascending
                    saveSortSettings()
                    applyAndRender()
                    true
                }
            menu.add(R.string.app_manager_sort_by_name).setOnMenuItemClickListener {
                sortBy = SortBy.NAME
                saveSortSettings()
                applyAndRender()
                true
            }
            menu.add(R.string.app_manager_sort_by_size).setOnMenuItemClickListener {
                sortBy = SortBy.SIZE
                saveSortSettings()
                applyAndRender()
                true
            }
            menu.add(R.string.app_manager_sort_by_install_time).setOnMenuItemClickListener {
                sortBy = SortBy.INSTALL_TIME
                saveSortSettings()
                applyAndRender()
                true
            }
            show()
        }
    }

    private fun saveSortSettings() {
        defaultSharedPreferences.edit()
            .putString(PREF_SORT_BY, sortBy.name)
            .putBoolean(PREF_SORT_ASCENDING, ascending)
            .apply()
    }

    private fun loadApps() {
        isLoading = true
        AsyncTask.execute {
            val packageManager = packageManager
            val entries = try {
                packageManager.getInstalledPackages(0).mapNotNull { packageInfo ->
                    val applicationInfo = packageInfo.applicationInfo ?: return@mapNotNull null
                    val label = try {
                        applicationInfo.loadLabel(packageManager).toString()
                    } catch (e: Exception) {
                        applicationInfo.packageName
                    }
                    val installTime = try {
                        packageManager.getPackageInfo(packageInfo.packageName, 0)
                            .firstInstallTime
                    } catch (e: Exception) {
                        0L
                    }
                    AppEntry(
                        packageName = packageInfo.packageName,
                        label = label,
                        versionName = packageInfo.versionName,
                        versionCode = androidx.core.content.pm.PackageInfoCompat
                            .getLongVersionCode(packageInfo),
                        size = try {
                            File(applicationInfo.sourceDir).length()
                        } catch (e: Exception) {
                            0L
                        },
                        installTime = installTime,
                        isSystem = (applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                        icon = try {
                            applicationInfo.loadIcon(packageManager)
                        } catch (e: Exception) {
                            null
                        }
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
                emptyList()
            }
            isLoading = false
            runOnUiThread {
                userApps = entries.filter { !it.isSystem }
                systemApps = entries.filter { it.isSystem }
                applyAndRender()
            }
        }
    }

    private fun currentList(): List<AppEntry> {
        val source = if (showUserApps) userApps else systemApps
        val filtered = if (query.isEmpty()) {
            source
        } else {
            source.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }
        val byName = Comparator { a: AppEntry, b: AppEntry ->
            a.label.compareTo(b.label, ignoreCase = true)
        }
        val bySize = compareBy(AppEntry::size)
        val byTime = compareBy(AppEntry::installTime)
        val comparator: Comparator<AppEntry> = when (sortBy) {
            SortBy.NAME -> byName
            SortBy.SIZE -> bySize
            SortBy.INSTALL_TIME -> byTime
        }.let { if (ascending) it else it.reversed() }
        return filtered.sortedWith(comparator)
    }

    private fun applyAndRender() {
        if (this::adapter.isInitialized.not()) {
            return
        }
        val list = currentList()
        adapter.submit(list)
        summaryText.text = getString(
            R.string.app_manager_summary_format, userApps.size, systemApps.size, list.size
        )
        emptyText.visibility = if (list.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
    }

    private fun showAppDialog(entry: AppEntry) {
        val items = arrayOf<CharSequence>(
            getString(R.string.app_manager_backup_apk),
            getString(R.string.app_manager_uninstall),
            getString(R.string.app_manager_open)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> backupApk(entry)
                    1 -> uninstallApp(entry)
                    2 -> openApp(entry)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun backupApk(entry: AppEntry) {
        AsyncTask.execute {
            try {
                val applicationInfo = packageManager.getApplicationInfo(entry.packageName, 0)
                val sourceFile = File(applicationInfo.sourceDir)
                // Same backup location as MoDuBox: primary storage backups/apps.
                val targetDirectory = File(Environment.getExternalStorageDirectory(), "backups/apps")
                if (!targetDirectory.isDirectory && !targetDirectory.mkdirs()) {
                    throw java.io.IOException("Cannot create directory ${targetDirectory.absolutePath}")
                }
                val targetName = ApkSmartRename.build(entry.label, entry.versionName) { candidate ->
                    File(targetDirectory, candidate).exists()
                } ?: "app_${entry.packageName}_${entry.versionCode}_${Random.nextLong()}.apk"
                val targetFile = File(targetDirectory, targetName)
                sourceFile.inputStream().use { inputStream ->
                    targetFile.outputStream().use { outputStream ->
                        inputStream.copyTo(outputStream, DEFAULT_BUFFER_SIZE)
                    }
                }
                runOnUiThread {
                    showBackupResultDialog(
                        getString(R.string.app_manager_backup_done_title), targetFile.absolutePath,
                        targetDirectory
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    showBackupResultDialog(
                        getString(R.string.app_manager_backup_failed_title), e.toString(), null
                    )
                }
            }
        }
    }

    /**
     * MoDuFiles: the backup result stays on screen until closed manually and offers to open the
     * backup folder in the file list.
     */
    private fun showBackupResultDialog(title: String, message: String, openDirectory: File?) {
        if (isFinishing || isDestroyed) {
            return
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setNegativeButton(R.string.close, null)
        if (openDirectory != null) {
            builder.setPositiveButton(R.string.app_manager_open_backup_folder) { _, _ ->
                openBackupFolder(openDirectory)
            }
        }
        builder.show()
    }

    private fun openBackupFolder(directory: File) {
        try {
            startActivity(FileListActivity.createViewIntent(Paths.get(directory.absolutePath)))
        } catch (e: Exception) {
            e.printStackTrace()
            showToast(
                getString(R.string.app_manager_backup_failed_format, e.toString()),
                Toast.LENGTH_LONG
            )
        }
    }

    private fun uninstallApp(entry: AppEntry) {
        try {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${entry.packageName}")))
        } catch (e: Exception) {
            e.printStackTrace()
            showToast(getString(R.string.app_manager_backup_failed_format, e.toString()))
        }
    }

    private fun openApp(entry: AppEntry) {
        val launchIntent = packageManager.getLaunchIntentForPackage(entry.packageName)
        if (launchIntent != null) {
            startActivity(launchIntent)
        } else {
            showToast(R.string.app_manager_no_open_intent)
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
        private var entries: List<AppEntry> = emptyList()

        fun submit(entries: List<AppEntry>) {
            this.entries = entries
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder =
            Holder(
                me.zhanghai.android.files.databinding.AppManagerItemBinding.inflate(
                    parent.context.layoutInflater, parent, false
                )
            )

        override fun getItemCount(): Int = entries.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = entries[position]
            holder.bind(entry)
        }

        inner class Holder(
            private val binding: me.zhanghai.android.files.databinding.AppManagerItemBinding
        ) : RecyclerView.ViewHolder(binding.root) {
            fun bind(entry: AppEntry) {
                entry.icon?.let { binding.iconImage.setImageDrawable(it) }
                binding.titleText.text = entry.label
                val sizeText = entry.size.asFileSize().formatHumanReadable(binding.subtitleText.context)
                binding.subtitleText.text = binding.subtitleText.context.getString(
                    R.string.app_manager_item_subtitle_format,
                    entry.versionName ?: "?", sizeText, entry.packageName
                )
                binding.root.setOnClickListener { showAppDialog(entry) }
            }
        }
    }

    companion object {
        private const val PREF_SORT_BY = "app_manager_sort_by"
        private const val PREF_SORT_ASCENDING = "app_manager_sort_ascending"
    }
}
