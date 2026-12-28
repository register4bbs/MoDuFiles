/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path

/**
 * The locally opened directories shown in the navigation drawer (MoDuFiles).
 *
 * At most [LIMIT] entries, most recent first, and kept in memory only: the list survives the app
 * going to the background but starts empty again after a process restart. The entry that matches
 * the directory currently on screen is drawn highlighted by NavigationListAdapter.
 */
object OpenedDirectories {

    private val mutableLiveData = MutableLiveData(emptyList<Path>())

    val liveData: LiveData<List<Path>> = mutableLiveData

    private const val LIMIT = 5

    /**
     * Moves [path] to the front of the opened-directory list, keeping at most [LIMIT] entries
     * (MoDuFiles).
     */
    @JvmStatic
    fun add(path: Path) {
        synchronized(this) {
            val directories = mutableLiveData.value.orEmpty().filter { it != path }.toMutableList()
            directories.add(0, path)
            while (directories.size > LIMIT) {
                directories.removeAt(directories.size - 1)
            }
            mutableLiveData.postValue(directories)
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
