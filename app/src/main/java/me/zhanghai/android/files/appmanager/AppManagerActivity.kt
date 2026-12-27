/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import android.content.Intent
import android.net.Uri
import android.os.AsyncTask
import android.os.Bundle
import android.os.Environment
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java8.nio.file.Paths
import kotlin.random.Random
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.util.ApkSmartRename
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.showToast

/**
 * Installed-app manager (MoDuBox feature parity): list installed applications with icon, name,
 * version and APK size, and offer backup (copy the APK to the primary storage `backups/apps`
 * directory named after the app), uninstall and open actions.
 */
class AppManagerActivity : AppActivity() {

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val versionName: String?,
        val versionCode: Long,
        val size: Long,
        val icon: android.graphics.drawable.Drawable?
    )

    private lateinit var adapter: Adapter
    private lateinit var emptyText: android.view.View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_app_manager)
        title = getString(R.string.navigation_app_manager_title)
        emptyText = findViewById(R.id.appManagerEmptyText)
        val recyclerView = findViewById<RecyclerView>(R.id.recyclerView)
        recyclerView.layoutManager = LinearLayoutManager(this)
        adapter = Adapter()
        recyclerView.adapter = adapter
        loadApps()
    }

    private fun loadApps() {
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
                        icon = try {
                            applicationInfo.loadIcon(packageManager)
                        } catch (e: Exception) {
                            null
                        }
                    )
                }.sortedBy { it.label.lowercase() }
            } catch (e: Exception) {
                e.printStackTrace()
                emptyList()
            }
            runOnUiThread {
                adapter.submit(entries)
                emptyText.visibility =
                    if (entries.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
            }
        }
    }

    private fun showAppDialog(entry: AppEntry) {
        val items = listOf(
            getString(R.string.app_manager_backup_apk),
            getString(R.string.app_manager_uninstall),
            getString(R.string.app_manager_open)
        ).toTypedArray<CharSequence>()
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
                val targetDirectory = File(
                    Environment.getExternalStorageDirectory(), "backups/apps"
                )
                if (!targetDirectory.isDirectory && !targetDirectory.mkdirs()) {
                    throw java.io.IOException(
                        "Cannot create directory ${targetDirectory.absolutePath}"
                    )
                }
                val targetName = ApkSmartRename.build(
                    entry.label, entry.versionName
                ) { candidate -> File(targetDirectory, candidate).exists() }
                    ?: "app_${entry.packageName}_${entry.versionCode}_${Random.nextLong()}.apk"
                val targetFile = File(targetDirectory, targetName)
                sourceFile.inputStream().use { inputStream ->
                    targetFile.outputStream().use { outputStream ->
                        inputStream.copyTo(outputStream, DEFAULT_BUFFER_SIZE)
                    }
                }
                runOnUiThread {
                    // MoDuFiles: the result stays on screen until dismissed manually (like the
                    // transfer progress dialog) and offers an action to open the backup folder.
                    showBackupResultDialog(
                        getString(R.string.app_manager_backup_done_title),
                        getString(
                            R.string.app_manager_backup_done_format, targetFile.absolutePath
                        ),
                        targetDirectory
                    )
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    showBackupResultDialog(
                        getString(R.string.app_manager_backup_failed_title),
                        getString(R.string.app_manager_backup_failed_format, e.toString()),
                        null
                    )
                }
            }
        }
    }

    private fun showBackupResultDialog(
        title: String,
        message: String,
        openDirectory: File?
    ) {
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
            startActivity(
                FileListActivity.createViewIntent(Paths.get(directory.absolutePath))
            )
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
            startActivity(
                Intent(Intent.ACTION_DELETE, Uri.parse("package:${entry.packageName}"))
            )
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

    private class Adapter : RecyclerView.Adapter<Adapter.Holder>() {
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
            val binding = holder.binding
            entry.icon?.let { binding.iconImage.setImageDrawable(it) }
            binding.titleText.text = entry.label
            val sizeText = if (entry.size > 0) {
                entry.size.asFileSize().formatHumanReadable(binding.subtitleText.context)
            } else {
                "?"
            }
            binding.subtitleText.text = "${entry.versionName ?: "?"} ($sizeText)"
            binding.root.setOnClickListener {
                (binding.root.context as? AppManagerActivity)?.showAppDialog(entry)
            }
        }

        private class Holder(
            val binding: me.zhanghai.android.files.databinding.AppManagerItemBinding
        ) : RecyclerView.ViewHolder(binding.root)
    }
}
