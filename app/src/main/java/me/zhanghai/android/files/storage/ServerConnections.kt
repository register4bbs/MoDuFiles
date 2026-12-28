/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.os.AsyncTask
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.provider.ftp.client.Client as FtpClient
import me.zhanghai.android.files.provider.sftp.client.Client as SftpClient
import me.zhanghai.android.files.provider.smb.client.Client as SmbClient
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient

/**
 * Tracks and controls the connection state of remote server storages (FTP/SFTP/SMB/WebDAV),
 * used by the navigation drawer to show a green "connected" dot and to offer a disconnect
 * action.
 */
object ServerConnections {

    private val mutableChangedLiveData = MutableLiveData<Unit>()

    /** Emits whenever a server connection state may have changed. */
    val changedLiveData: LiveData<Unit> = mutableChangedLiveData

    fun isConnected(storage: Storage): Boolean = when (storage) {
        is FtpServer -> FtpClient.hasClient(storage.authority)
        is SftpServer -> SftpClient.hasClient(storage.authority)
        is SmbServer -> SmbClient.hasClient(storage.authority)
        is WebDavServer -> WebDavClient.hasClient(storage.authority)
        else -> false
    }

    fun disconnect(storage: Storage) {
        when (storage) {
            is FtpServer -> FtpClient.disconnectAll(storage.authority)
            is SftpServer -> SftpClient.disconnectAll(storage.authority)
            is SmbServer -> SmbClient.disconnectAll(storage.authority)
            is WebDavServer -> WebDavClient.disconnectAll(storage.authority)
            else -> {}
        }
        notifyChanged()
    }

    /** Disconnects every connected server storage (MoDuFiles exit action). */
    fun disconnectAll() {
        Settings.STORAGES.valueCompat.forEach { storage ->
            when (storage) {
                is FtpServer -> FtpClient.disconnectAll(storage.authority)
                is SftpServer -> SftpClient.disconnectAll(storage.authority)
                is SmbServer -> SmbClient.disconnectAll(storage.authority)
                is WebDavServer -> WebDavClient.disconnectAll(storage.authority)
                else -> {}
            }
        }
        notifyChanged()
    }

    /**
     * Returns the server storage whose root contains [path], or null. Used by the breadcrumb bar
     * (MoDuFiles) to label the first segment with the server name instead of a bare "/".
     */
    fun findServerContaining(path: java8.nio.file.Path): Storage? {
        val pathString = Storages.pathPart(path)
        val host = Storages.pathMatchHost(path)
        for (storage in Settings.STORAGES.valueCompat) {
            if (storage !is FtpServer && storage !is SftpServer && storage !is SmbServer &&
                storage !is WebDavServer
            ) {
                continue
            }
            val serverPath = storage.path ?: continue
            if (Storages.pathMatchHost(serverPath) != host) {
                continue
            }
            val serverString = Storages.pathPart(serverPath)
            // Either inside the server root, or one of its ancestors: a server added with the
            // path "/tmp/a" still shows the bare "/" and "/tmp" segments above it, and those
            // segments belong to this server too (MoDuFiles breadcrumb).
            val isSelfOrDescendant = pathString == serverString ||
                pathString.startsWith("$serverString/")
            val isAncestor = if (pathString == "/") {
                serverString.startsWith("/")
            } else {
                serverString.startsWith("$pathString/")
            }
            if (isSelfOrDescendant || isAncestor) {
                return storage
            }
        }
        return null
    }

    /**
     * Runs a step-by-step connection diagnosis (DNS, TCP, service handshake, authentication,
     * directory access) and returns a human-readable report, modeled after MoDuFTP's connection
     * diagnostics.
     */
    fun diagnose(storage: Storage): String = when (storage) {
        is FtpServer -> FtpClient.diagnose(storage.authority, storage.password)
        is SftpServer -> SftpClient.diagnose(storage.authority, storage.authentication)
        is SmbServer -> SmbClient.diagnose(storage.authority, storage.password)
        is WebDavServer -> WebDavClient.diagnose(storage.authority, storage.authentication)
        else -> "不支持对该存储类型进行连接诊断"
    }

    fun notifyChanged() {
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            mutableChangedLiveData.postValue(Unit)
        }
    }
}
