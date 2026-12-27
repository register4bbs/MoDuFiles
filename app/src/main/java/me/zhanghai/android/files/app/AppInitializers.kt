/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.os.AsyncTask
import android.os.Build
import android.os.Environment
import android.webkit.WebView
import java8.nio.file.Paths
import androidx.core.content.edit
import jcifs.context.SingletonContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.coil.initializeCoil
import me.zhanghai.android.files.filejob.fileJobNotificationTemplate
import me.zhanghai.android.files.ftpserver.ftpServerServiceNotificationTemplate
import me.zhanghai.android.files.hiddenapi.HiddenApi
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.navigation.getExternalStorageDirectory
import me.zhanghai.android.files.settings.PathSettings
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.FtpServerAuthenticator
import me.zhanghai.android.files.storage.SftpServerAuthenticator
import me.zhanghai.android.files.storage.SmbServerAuthenticator
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.storage.WebDavServerAuthenticator
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import java.util.Properties
import me.zhanghai.android.files.provider.ftp.client.Client as FtpClient
import me.zhanghai.android.files.provider.sftp.client.Client as SftpClient
import me.zhanghai.android.files.provider.smb.client.Client as SmbClient
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient

val appInitializers = listOf(
    ::disableHiddenApiChecks,
    ::initializeWebViewDebugging,
    ::initializeCoil,
    ::initializeFileSystemProviders,
    // Must run AFTER initializeFileSystemProviders: touching Settings triggers Settings.<clinit>
    // which calls Paths.get(), and that requires the java8.nio default provider to be installed
    // first (fixed the v1.0.5 startup crash).
    ::migrateCommonDirectoryDefaults,
    ::upgradeApp,
    ::initializeLiveDataObjects,
    ::initializeCustomTheme,
    ::initializeNightMode,
    ::createNotificationChannels
)

private const val COMMON_DEFAULTS_VERSION = 2

/**
 * MoDoFiles change, applied once per version bump:
 *  1. Hide the Linux file system root ("根目录") — without root it only produces permission
 *     errors; it can be shown again via "Add storage" → "Root".
 *  2. Normalize the sort of the common directories (DCIM/Pictures/Documents/Downloads) to
 *     "last modified, newest first".
 */
private fun migrateCommonDirectoryDefaults() {
    val preferences = defaultSharedPreferences
    if (preferences.getInt(PREF_COMMON_DEFAULTS_VERSION, 0) >= COMMON_DEFAULTS_VERSION) {
        return
    }
    // 1) Hide the Linux file system root, which only produces permission errors without root.
    val storages = Settings.STORAGES.valueCompat
    val fileSystemRoot = storages.find { it is FileSystemRoot } as FileSystemRoot?
    if (fileSystemRoot != null && fileSystemRoot.isVisible) {
        Settings.STORAGES.putValue(
            storages.map { if (it is FileSystemRoot) it.copy(isVisible = false) else it }
        )
    }
    // 2) Normalize the sort of the common directories to "last modified, newest first". Earlier
    //    versions may have stored name-order values for these paths, which would shadow the
    //    built-in default, so overwrite them once (later manual changes are kept).
    for (directory in listOf(
            Environment.DIRECTORY_DCIM, Environment.DIRECTORY_PICTURES,
            Environment.DIRECTORY_DOCUMENTS, Environment.DIRECTORY_DOWNLOADS
        )
    ) {
        PathSettings.getFileListSortOptions(
            Paths.get(getExternalStorageDirectory(directory))
        ).putValue(
            FileSortOptions(
                FileSortOptions.By.LAST_MODIFIED, FileSortOptions.Order.DESCENDING, true
            )
        )
    }
    preferences.edit().putInt(PREF_COMMON_DEFAULTS_VERSION, COMMON_DEFAULTS_VERSION).apply()
}

private const val PREF_COMMON_DEFAULTS_VERSION = "mudofiles_common_defaults_version"

private fun disableHiddenApiChecks() {
    HiddenApi.disableHiddenApiChecks()
}

private fun initializeWebViewDebugging() {
    if (BuildConfig.DEBUG) {
        WebView.setWebContentsDebuggingEnabled(true)
    }
}

private fun initializeFileSystemProviders() {
    FileSystemProviders.install()
    FileSystemProviders.overflowWatchEvents = true
    // SingletonContext.init() calls NameServiceClientImpl.initCache() which connects to network.
    AsyncTask.THREAD_POOL_EXECUTOR.execute {
        SingletonContext.init(
            Properties().apply {
                setProperty("jcifs.netbios.cachePolicy", "0")
                setProperty("jcifs.smb.client.maxVersion", "SMB1")
            }
        )
    }
    FtpClient.authenticator = FtpServerAuthenticator
    SftpClient.authenticator = SftpServerAuthenticator
    SmbClient.authenticator = SmbServerAuthenticator
    WebDavClient.authenticator = WebDavServerAuthenticator
}

private fun initializeLiveDataObjects() {
    // Force initialization of LiveData objects so that it won't happen on a background thread.
    StorageVolumeListLiveData.value
    Settings.FILE_LIST_DEFAULT_DIRECTORY.value
}

private fun initializeCustomTheme() {
    CustomThemeHelper.initialize(application)
}

private fun initializeNightMode() {
    NightModeHelper.initialize(application)
}

private fun createNotificationChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        notificationManager.createNotificationChannels(
            listOf(
                backgroundActivityStartNotificationTemplate.channelTemplate,
                fileJobNotificationTemplate.channelTemplate,
                ftpServerServiceNotificationTemplate.channelTemplate
            ).map { it.create(application) }
        )
    }
}
