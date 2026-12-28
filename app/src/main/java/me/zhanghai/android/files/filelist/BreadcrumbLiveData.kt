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
                    findServerWithRootPath(root.path)?.serverIdentity() ?: root.getName(context)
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
                val server = ServerConnections.findServerContaining(path)
                val serverName = server?.serverIdentity()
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
