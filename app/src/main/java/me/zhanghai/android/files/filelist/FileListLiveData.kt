/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.AsyncTask
import androidx.lifecycle.Observer
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.filejob.TransferProgressStore
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.util.CloseableLiveData
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

class FileListLiveData(private val path: Path) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    private val observer: PathObserver

    @Volatile
    private var isChangedWhileInactive = false

    /**
     * While transfer jobs are writing into this directory, intermediate directory changes are
     * suppressed so that the list won't refresh and jump around during transfers; a single
     * refresh happens after all jobs have finished (MoDuFiles transfer progress behavior).
     */
    private var isRefreshPending = false

    private val transferProgressObserver =
        Observer<TransferProgressStore.State> { state ->
            if (state.activeJobs.isEmpty() && isRefreshPending) {
                isRefreshPending = false
                if (hasActiveObservers()) {
                    loadValue()
                } else {
                    isChangedWhileInactive = true
                }
            }
        }

    init {
        loadValue()
        observer = PathObserver(path) { onChangeObserved() }
        TransferProgressStore.liveData.observeForever(transferProgressObserver)
    }

    fun loadValue() {
        future?.cancel(true)
        value = Loading(value?.value)
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            val value = try {
                path.newDirectoryStream().use { directoryStream ->
                    val fileList = mutableListOf<FileItem>()
                    for (path in directoryStream) {
                        try {
                            fileList.add(path.loadFileItem())
                        } catch (e: DirectoryIteratorException) {
                            // TODO: Ignoring such a file can be misleading and we need to support
                            //  files without information.
                            e.printStackTrace()
                        } catch (e: IOException) {
                            e.printStackTrace()
                        }
                    }
                    Success(fileList as List<FileItem>)
                }
            } catch (e: Exception) {
                Failure(valueCompat.value, e)
            }
            postValue(value)
        }
    }

    private fun onChangeObserved() {
        if (TransferProgressStore.hasRunningJobs) {
            // Don't refresh the list during transfers; the pending refresh will happen once
            // after all jobs finish.
            isRefreshPending = true
            return
        }
        isRefreshPending = false
        if (hasActiveObservers()) {
            loadValue()
        } else {
            isChangedWhileInactive = true
        }
    }

    override fun onActive() {
        if (isChangedWhileInactive) {
            loadValue()
            isChangedWhileInactive = false
        }
    }

    override fun close() {
        TransferProgressStore.liveData.removeObserver(transferProgressObserver)
        observer.close()
        future?.cancel(true)
    }
}
