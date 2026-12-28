/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path

/**
 * The locally opened directory shown in the navigation drawer (MoDuFiles).
 *
 * Kept in memory only, so it survives the app going to the background but starts empty again
 * after a process restart. Only the directory currently open is listed: switching back and forth
 * between folders used to pile up entries that nobody asked for.
 */
object OpenedDirectories {

    private val mutableLiveData = MutableLiveData(emptyList<Path>())

    val liveData: LiveData<List<Path>> = mutableLiveData

    /**
     * Publishes [path] as the only opened directory (MoDuFiles): browsing back and forth shouldn't
     * pile up entries in the drawer, so the list always holds just the directory currently open.
     */
    @JvmStatic
    fun add(path: Path) {
        synchronized(this) {
            val current = mutableLiveData.value.orEmpty()
            if (current.size == 1 && current[0] == path) {
                return
            }
            mutableLiveData.postValue(listOf(path))
        }
    }

    @JvmStatic
    fun remove(path: Path) {
        synchronized(this) {
            mutableLiveData.postValue(
                mutableLiveData.value.orEmpty().filter { it != path }
            )
        }
    }

    /** Clears the list (MoDuFiles exit action). */
    @JvmStatic
    fun clear() {
        synchronized(this) {
            mutableLiveData.postValue(emptyList())
        }
    }
}
