/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import java8.nio.file.Path
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import me.zhanghai.android.files.storage.ServerConnections
import me.zhanghai.android.files.storage.Storages
import me.zhanghai.android.files.storage.findServerWithRootPath
import me.zhanghai.android.files.storage.serverIdentity
import me.zhanghai.android.files.util.valueCompat

class BreadcrumbLiveData(
    private val trailLiveData: LiveData<TrailData>
) : MediatorLiveData<BreadcrumbData>() {
    init {
        addSource(trailLiveData) { loadValue() }
        addSource(NavigationRootMapLiveData) { loadValue() }
    }

    private fun loadValue() {
        val navigationRootMap = NavigationRootMapLiveData.valueCompat
        val trailData = trailLiveData.valueCompat
        val paths = mutableListOf<Path>()
        val nameProducers = mutableListOf<(Context) -> String>()
        var selectedIndex = trailData.currentIndex
        for (path in trailData.trail) {
            val itemCount = nameProducers.size
            val navigationRoot = navigationRootMap[path]
            val storage = if (navigationRoot != null) null
            else Storages.findStorageWithRootPath(path)
            val rootPath: Path
            val rootName: (Context) -> String
            if (navigationRoot != null && selectedIndex >= itemCount) {
                val root = navigationRoot
                rootPath = navigationRoot.path
                // MoDuFiles: for a server root show the server itself (custom name, or
                // "user@host"); the start directory is spelled out by the segments after it.
                rootName = { context ->
                    findServerWithRootPath(root.path)?.serverIdentity()
                        ?: remoteIdentityFromPath(root.path) ?: root.getName(context)
                }
            } else if (storage != null && storage.path != null && selectedIndex >= itemCount) {
                val server = storage
                rootPath = storage.path!!
                rootName = { context -> server.serverIdentity() ?: server.getName(context) }
            } else if (nameProducers.isEmpty()) {
                // MoDuFiles: name the leading file-system root of a server after the server alone
                // (custom name, or "user@host"), never including its start directory, and never a
                // bare "/".
                paths.add(path)
                // MoDuFiles: the leading segment of a remote file system always identifies the
                // server — either through a matching storage entry, or straight from the path URI
                // (so that browsing above a start directory, e.g. "/" when the storage opens at
                // "/tmp/a", keeps showing the server address instead of a bare "/").
                val server = ServerConnections.findServerContaining(path)
                val serverName = server?.serverIdentity() ?: remoteIdentityFromPath(path)
                if (serverName != null) {
                    nameProducers.add { serverName }
                } else {
                    nameProducers.add { path.name }
                }
                continue
            } else {
                paths.add(path)
                nameProducers.add { path.name }
                continue
            }
            // MoDuFiles: rebase the trail on the storage root. For remote servers the whole chain
            // from the file-system root down to the storage root is kept, so a server opened at
            // "/tmp/a/" reads "host ▸ tmp ▸ a" (方案 B); other roots keep the upstream single
            // segment and avoid an artificial "/storage/emulated" chain.
            selectedIndex = selectedIndex - itemCount
            paths.clear()
            nameProducers.clear()
            val chain = if (isRemoteScheme(rootPath)) ancestorsOf(rootPath) else listOf(rootPath)
            for ((index, ancestor) in chain.withIndex()) {
                paths.add(ancestor)
                nameProducers.add(
                    if (index == 0) rootName else { _: Context -> ancestor.name }
                )
            }
            selectedIndex += chain.size - 1
        }
        val breadcrumbData = BreadcrumbData(paths, nameProducers, selectedIndex)
        value = breadcrumbData
    }

    /**
     * Reads a "user@host:port" style identity straight from a remote path's URI (MoDuFiles), so
     * the leading breadcrumb segment never collapses to a bare "/" even when no storage matches.
     */
    private fun remoteIdentityFromPath(path: Path): String? = try {
        val uri = path.toUri()
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        if (scheme == null || scheme !in REMOTE_SCHEMES || host.isNullOrEmpty()) {
            null
        } else {
            val userInfo = uri.userInfo
            val port = uri.port.takeIf { it > 0 && it != defaultPortOf(scheme) }
            buildString {
                if (!userInfo.isNullOrEmpty()) {
                    append(userInfo).append('@')
                }
                append(host)
                if (port != null) {
                    append(':').append(port)
                }
            }
        }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }

    private fun defaultPortOf(scheme: String): Int = when (scheme) {
        "ftp", "dav" -> 21
        "ftps" -> 990
        "sftp" -> 22
        "smb" -> 445
        "davs" -> 443
        else -> -1
    }

    private fun isRemoteScheme(path: Path): Boolean = try {
        path.toUri().scheme?.lowercase() in REMOTE_SCHEMES
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }

    /** Returns [path] preceded by all of its ancestors, starting from the file-system root. */
    private fun ancestorsOf(path: Path): List<Path> =
        generateSequence(path) { it.parent }.toList().reversed()

    companion object {
        private val REMOTE_SCHEMES = setOf("ftp", "ftps", "sftp", "smb", "dav", "davs")
    }
}
