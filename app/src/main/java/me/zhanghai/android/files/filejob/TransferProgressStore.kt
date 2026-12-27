/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.os.SystemClock
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import kotlin.math.abs

/**
 * Stores the progress of running file jobs so that the UI can display an in-app transfer
 * progress with speed and ETA (modeled after MoDuFTP's TransferManager), in addition to the
 * status bar notification.
 */
object TransferProgressStore {
    class Job(
        val title: CharSequence,
        val transferred: Long,
        val total: Long,
        /** Blended speed in bytes per second; 0 while still warming up. */
        val speedBps: Long,
        /** Smoothed ETA in seconds; null while unknown. */
        val etaSeconds: Long?
    ) {
        val isIndeterminate: Boolean
            get() = total <= 0

        val progress: Float
            get() = if (total > 0) {
                (transferred.toFloat() / total).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    private class JobInternal(
        var title: CharSequence,
        var transferred: Long,
        var total: Long,
        val window: RateWindow,
        var lastEtaSeconds: Long?,
        var lastSpeedBps: Long
    )

    private val jobs = LinkedHashMap<Int, JobInternal>()

    private val mutableLiveData = MutableLiveData<List<Job>>()

    val liveData: LiveData<List<Job>> = mutableLiveData

    /**
     * Reports progress for the job [id]. [transferred] and [total] are cumulative bytes for the
     * whole job (all files it covers), matching what the notification shows.
     */
    @JvmStatic
    fun update(id: Int, title: CharSequence, transferred: Long, total: Long) {
        val now = SystemClock.elapsedRealtime()
        synchronized(jobs) {
            val internal = jobs.getOrPut(id) {
                JobInternal(title, transferred, total, RateWindow(), null, 0)
            }
            internal.title = title
            internal.transferred = transferred
            internal.total = total
            internal.window.push(now, transferred)
            val atEnd = total > 0 && transferred >= total
            val speedBps = internal.window.blendedSpeed(now, atEnd)
            internal.lastSpeedBps = speedBps
            val rawEtaMs = if (speedBps > 0 && total > 0) {
                ((total - transferred).coerceAtLeast(0) * 1000 / speedBps)
            } else {
                null
            }
            internal.lastEtaSeconds = smoothEtaSeconds(
                internal.lastEtaSeconds, rawEtaMs?.let { msToSeconds(it) }
            )
            mutableLiveData.postValue(jobs.values.map { it.toJob() })
        }
    }

    @JvmStatic
    fun remove(id: Int) {
        synchronized(jobs) {
            if (jobs.remove(id) != null) {
                mutableLiveData.postValue(jobs.values.map { it.toJob() })
            }
        }
    }

    /** Whether any transfer job is currently running. */
    val hasRunningJobs: Boolean
        @JvmStatic get() = synchronized(jobs) { jobs.isNotEmpty() }

    private fun JobInternal.toJob(): Job = Job(
        title, transferred, total, lastSpeedBps, lastEtaSeconds
    )

    /** Jitter filtering from MoDuFTP: a change under 20% is ignored, otherwise only half is applied. */
    private fun smoothEtaSeconds(prev: Long?, rawSeconds: Long?): Long? {
        if (rawSeconds == null) {
            return null
        }
        val raw = rawSeconds.coerceAtLeast(0)
        if (prev == null || prev <= 0) {
            return raw
        }
        if (abs(raw - prev) * 100 <= prev * 20) {
            return prev
        }
        return (prev + raw) / 2
    }

    /** Milliseconds → seconds, rounding up: it should never read "0 seconds left" while moving. */
    private fun msToSeconds(ms: Long): Long = when {
        ms <= 0 -> 0L
        else -> (ms + 999) / 1000
    }
}
