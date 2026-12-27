/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import android.os.Environment
import java8.nio.file.Path
import me.zhanghai.android.files.filelist.FileSortOptions.By
import me.zhanghai.android.files.filelist.FileSortOptions.Order
import me.zhanghai.android.files.navigation.getExternalStorageDirectory
import me.zhanghai.android.files.settings.PathSettings
import me.zhanghai.android.files.settings.SettingLiveData
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

class FileSortOptionsLiveData(pathLiveData: LiveData<Path>) : MediatorLiveData<FileSortOptions>() {
    private lateinit var pathSortOptionsLiveData: SettingLiveData<FileSortOptions?>

    private var currentPath: Path? = null

    private fun loadValue() {
        if (!this::pathSortOptionsLiveData.isInitialized) {
            // Not yet initialized.
            return
        }
        val path = currentPath
        if (pathSortOptionsLiveData.value == null && path != null
            && isTimeDescendingDefaultPath(path)
        ) {
            // MoDoFiles: seed the common directories once with time-descending order so the
            // choice is persisted per directory and later manual changes keep working.
            val seeded = FileSortOptions(By.LAST_MODIFIED, Order.DESCENDING, true)
            pathSortOptionsLiveData.putValue(seeded)
            if (this.value != seeded) {
                this.value = seeded
            }
            return
        }
        val value = pathSortOptionsLiveData.value
            // MoDoFiles change: the common directories (photos/pictures/screenshots/downloads)
            // default to sorting by time, newest first.
            ?: path?.takeIf { isTimeDescendingDefaultPath(it) }
                ?.let { FileSortOptions(By.LAST_MODIFIED, Order.DESCENDING, true) }
            ?: Settings.FILE_LIST_SORT_OPTIONS.valueCompat
        if (this.value != value) {
            this.value = value
        }
    }

    fun putBy(by: By) {
        putValue(valueCompat.copy(by = by))
    }

    fun putOrder(order: Order) {
        putValue(valueCompat.copy(order = order))
    }

    fun putIsDirectoriesFirst(isDirectoriesFirst: Boolean) {
        putValue(valueCompat.copy(isDirectoriesFirst = isDirectoriesFirst))
    }

    private fun putValue(value: FileSortOptions) {
        val path = currentPath
        if (pathSortOptionsLiveData.value != null
            || (path != null && isTimeDescendingDefaultPath(path))
        ) {
            pathSortOptionsLiveData.putValue(value)
        } else {
            Settings.FILE_LIST_SORT_OPTIONS.putValue(value)
        }
    }

    init {
        addSource(Settings.FILE_LIST_SORT_OPTIONS) { loadValue() }
        addSource(pathLiveData) { path: Path ->
            if (this::pathSortOptionsLiveData.isInitialized) {
                removeSource(pathSortOptionsLiveData)
            }
            currentPath = path
            pathSortOptionsLiveData = PathSettings.getFileListSortOptions(path)
            addSource(pathSortOptionsLiveData) { loadValue() }
        }
    }

    companion object {
        private val timeDescendingDefaultPaths = listOf(
            getExternalStorageDirectory(Environment.DIRECTORY_DCIM),
            getExternalStorageDirectory(Environment.DIRECTORY_PICTURES),
            getExternalStorageDirectory(Environment.DIRECTORY_DOWNLOADS),
            getExternalStorageDirectory(Environment.DIRECTORY_DOCUMENTS)
        )

        private fun isTimeDescendingDefaultPath(path: Path): Boolean {
            val pathString = path.toString()
            return timeDescendingDefaultPaths.any {
                pathString == it || pathString.startsWith("$it/")
            }
        }
    }
}
