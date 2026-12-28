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

    private var isRefreshDeferred = false

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val deferredRefreshRunnable = Runnable {
        if (isRefreshDeferred) {
            isRefreshDeferred = false
            reloadNow()
        }
    }

    private var lastLoadTimeMillis = 0L

    private val transferProgressObserver =
        Observer<TransferProgressStore.State> { state ->
            if (state.activeJobs.isEmpty() && isRefreshPending) {
                isRefreshPending = false
                reloadNow()
            }
        }

    init {
        loadValue()
        observer = PathObserver(path) { onChangeObserved() }
        TransferProgressStore.liveData.observeForever(transferProgressObserver)
    }

    fun loadValue() = loadValue(silent = false)

    /**
     * MoDuFiles: a silent refresh keeps the currently displayed rows on screen while the new list
     * is loaded. Remote file systems can report a directory change on every poll, and going
     * through the loading state each time looked like the page was constantly reloading.
     */
    fun loadValue(silent: Boolean) {
        future?.cancel(true)
        val previous = value?.value
        if (!silent || previous == null) {
            value = Loading(previous)
        }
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
        val elapsedSinceLastLoad = System.currentTimeMillis() - lastLoadTimeMillis
        if (elapsedSinceLastLoad < MIN_RELOAD_INTERVAL_MILLIS) {
            // MoDuFiles: coalesce bursts of change events (for example a remote directory
            // observer that reports a change on every poll) so the list no longer restarts
            // continuously; a single trailing refresh is scheduled instead.
            isRefreshDeferred = true
            if (!handler.hasCallbacks(deferredRefreshRunnable)) {
                handler.postDelayed(
                    deferredRefreshRunnable, MIN_RELOAD_INTERVAL_MILLIS - elapsedSinceLastLoad
                )
            }
            return
        }
        reloadNow()
    }

    private fun reloadNow() {
        isRefreshDeferred = false
        lastLoadTimeMillis = System.currentTimeMillis()
        if (hasActiveObservers()) {
            // Directory-change reloads are silent (MoDuFiles).
            loadValue(silent = value?.value != null)
        } else {
            isChangedWhileInactive = true
        }
    }

    override fun onActive() {
        if (isChangedWhileInactive) {
            loadValue(silent = value?.value != null)
            isChangedWhileInactive = false
        }
    }

    override fun close() {
        handler.removeCallbacks(deferredRefreshRunnable)
        TransferProgressStore.liveData.removeObserver(transferProgressObserver)
        observer.close()
        future?.cancel(true)
    }
    companion object {
        /** Minimum delay between two directory reloads triggered by change events (MoDuFiles). */
        private const val MIN_RELOAD_INTERVAL_MILLIS = 1_000L
    }
}
