/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import java8.nio.file.Path

/**
 * Locally opened directories shown in the navigation drawer, most recent first.
 *
 * MoDuFiles change: kept in memory only, so the list survives the app going to the background
 * but starts empty again when the process is restarted (per user request). The limit of 10
 * entries matches the previous persisted behavior.
 */
object OpenedDirectories {

    private val mutableLiveData = MutableLiveData(emptyList<Path>())

    val liveData: LiveData<List<Path>> = mutableLiveData

    private const val LIMIT = 10

    @JvmStatic
    fun add(path: Path) {
        synchronized(this) {
            val directories = mutableLiveData.value.orEmpty()
                .filter { it != path }
                .toMutableList()
            directories.add(0, path)
            mutableLiveData.postValue(directories.take(LIMIT))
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
