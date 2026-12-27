/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData

/**
 * Stores the progress of running file jobs so that the UI can display an in-app transfer
 * progress (similar to a download progress bar), in addition to the status bar notification.
 */
object TransferProgressStore {
    class Job(
        val title: CharSequence,
        val transferred: Long,
        val total: Long
    )

    private val jobs = LinkedHashMap<Int, Job>()

    private val mutableLiveData = MutableLiveData<List<Job>>()

    val liveData: LiveData<List<Job>> = mutableLiveData

    @JvmStatic
    fun update(id: Int, title: CharSequence, transferred: Long, total: Long) {
        synchronized(jobs) {
            jobs[id] = Job(title, transferred, total)
            mutableLiveData.postValue(jobs.values.toList())
        }
    }

    @JvmStatic
    fun remove(id: Int) {
        synchronized(jobs) {
            if (jobs.remove(id) != null) {
                mutableLiveData.postValue(jobs.values.toList())
            }
        }
    }
}
