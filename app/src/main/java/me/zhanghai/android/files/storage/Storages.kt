/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.removeFirst
import me.zhanghai.android.files.util.valueCompat

object Storages {
    /**
     * Returns the storage whose root path is [path]. Matching is done on strings instead of
     * [java8.nio.file.Path.equals] because remote paths also compare the file system instance,
     * and that instance gets replaced once an idle file system closes, which made the breadcrumb
     * matching unreliable (MoDuFiles).
     */
    fun findStorageWithRootPath(path: java8.nio.file.Path): Storage? =
        Settings.STORAGES.valueCompat.find { storagePath ->
            storagePath.path != null && pathMatchKey(storagePath.path!!) == pathMatchKey(path)
        }

    /** Whether [path] is [root] or lies inside it (string based, see [findStorageWithRootPath]). */
    fun isPathInRoot(path: java8.nio.file.Path, root: java8.nio.file.Path): Boolean {
        if (pathMatchHost(path) != pathMatchHost(root)) {
            return false
        }
        val pathString = pathPart(path)
        val rootString = pathPart(root)
        return pathString == rootString || pathString.startsWith("$rootString/")
    }

    internal fun pathMatchKey(path: java8.nio.file.Path): String =
        pathMatchHost(path) + "|" + pathPart(path)

    internal fun pathMatchHost(path: java8.nio.file.Path): String = try {
        path.toUri().host ?: path.toUri().scheme ?: ""
    } catch (e: Exception) {
        ""
    }

    internal fun pathPart(path: java8.nio.file.Path): String =
        path.toString().trimEnd('/').ifEmpty { "/" }

    fun addOrReplace(storage: Storage) {
        val storages = Settings.STORAGES.valueCompat.toMutableList().apply {
            val index = indexOfFirst { it.id == storage.id }
            if (index != -1) {
                this[index] = storage
            } else {
                this += storage
            }
        }
        Settings.STORAGES.putValue(storages)
    }

    fun replace(storage: Storage) {
        val storages = Settings.STORAGES.valueCompat.toMutableList()
            .apply { this[indexOfFirst { it.id == storage.id }] = storage }
        Settings.STORAGES.putValue(storages)
    }

    fun move(fromPosition: Int, toPosition: Int) {
        val bookmarkDirectories = Settings.STORAGES.valueCompat.toMutableList()
            .apply { add(toPosition, removeAt(fromPosition)) }
        Settings.STORAGES.putValue(bookmarkDirectories)
    }

    fun remove(storage: Storage) {
        val bookmarkDirectories = Settings.STORAGES.valueCompat.toMutableList()
            .apply { removeFirst { it.id == storage.id } }
        Settings.STORAGES.putValue(bookmarkDirectories)
    }
}
