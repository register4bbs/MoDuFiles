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
 * Stores the progress of running file jobs and the results of finished jobs so that the UI can
 * display an in-app transfer progress with speed and ETA (modeled after MoDuFTP's
 * TransferManager), in addition to the status bar notification.
 *
 * MoDuFiles change: like MoDuFTP, the result line of a finished transfer (transferred size,
 * elapsed time and average speed) stays visible until the user closes it with the ✕ button.
 */
object TransferProgressStore {
    class Job(
        /** Identifies the job so that the UI can pause, resume or cancel it. */
        val id: Int,
        val title: CharSequence,
        val transferred: Long,
        val total: Long,
        /** Blended speed in bytes per second; 0 while still warming up. */
        val speedBps: Long,
        /** Smoothed ETA in seconds; null while unknown. */
        val etaSeconds: Long?,
        val directoryCount: Int,
        val fileCount: Int,
        /** MoDuFiles: whether the user paused this transfer. */
        val isPaused: Boolean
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

    /** Result of a finished transfer; kept on screen until the user dismisses it. */
    class FinishedJob(
        val title: CharSequence,
        val transferred: Long,
        val total: Long,
        val elapsedSeconds: Long,
        val averageSpeedBps: Long,
        val finishedAt: Long,
        val directoryCount: Int,
        val fileCount: Int
    )

    class State(
        val activeJobs: List<Job>,
        val finishedJobs: List<FinishedJob>
    )

    private class JobInternal(
        var title: CharSequence,
        var isPaused: Boolean,
        var transferred: Long,
        var total: Long,
        val window: RateWindow,
        var lastEtaSeconds: Long?,
        var lastSpeedBps: Long,
        var startedElapsedRealtime: Long,
        var lastDirectoryCount: Int,
        var lastFileCount: Int
    )

    private val jobs = LinkedHashMap<Int, JobInternal>()

    private val finishedJobs = mutableListOf<FinishedJob>()

    private val mutableLiveData = MutableLiveData<State>()

    val liveData: LiveData<State> = mutableLiveData

    /**
     * Reports progress for the job [id]. [transferred] and [total] are cumulative bytes for the
     * whole job (all files it covers), matching what the notification shows.
     */
    @JvmStatic
    fun update(
        id: Int,
        title: CharSequence,
        transferred: Long,
        total: Long,
        directoryCount: Int,
        fileCount: Int
    ) {
        val now = SystemClock.elapsedRealtime()
        synchronized(jobs) {
            val internal = jobs.getOrPut(id) {
                JobInternal(
                    title, false, transferred, total, RateWindow(), null, 0, now,
                    directoryCount, fileCount
                )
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
            internal.lastDirectoryCount = directoryCount
            internal.lastFileCount = fileCount
            mutableLiveData.postValue(toStateLocked())
        }
    }

    /** MoDuFiles: marks a job as paused/resumed so that the banner can reflect it. */
    @JvmStatic
    fun setPaused(id: Int, paused: Boolean) {
        val now = SystemClock.elapsedRealtime()
        synchronized(jobs) {
            val internal = jobs[id] ?: return
            if (internal.isPaused == paused) {
                return
            }
            internal.isPaused = paused
            if (paused) {
                // Do not let the paused time stay inside the speed window.
                internal.window.pause()
                internal.lastSpeedBps = 0
                internal.lastEtaSeconds = null
            }
            mutableLiveData.postValue(toStateLocked())
        }
    }

    @JvmStatic
    fun remove(id: Int) {
        val now = SystemClock.elapsedRealtime()
        synchronized(jobs) {
            val internal = jobs.remove(id)
            if (internal != null) {
                val elapsedMs = if (internal.startedElapsedRealtime in 1 until now) {
                    now - internal.startedElapsedRealtime
                } else {
                    0L
                }
                finishedJobs += FinishedJob(
                    internal.title,
                    internal.transferred,
                    internal.total,
                    msToSeconds(elapsedMs),
                    if (elapsedMs > 0) internal.transferred * 1000 / elapsedMs else 0,
                    now,
                    internal.lastDirectoryCount,
                    internal.lastFileCount
                )
                // Keep the result list bounded.
                while (finishedJobs.size > FINISHED_JOB_LIMIT) {
                    finishedJobs.removeAt(0)
                }
            }
            mutableLiveData.postValue(toStateLocked())
        }
    }

    /** Clears all finished transfer results from the screen (user tapped ✕). */
    @JvmStatic
    fun dismissFinishedJobs() {
        synchronized(jobs) {
            finishedJobs.clear()
            mutableLiveData.postValue(toStateLocked())
        }
    }

    /** Whether any transfer job is currently running. */
    val hasRunningJobs: Boolean
        @JvmStatic get() = synchronized(jobs) { jobs.isNotEmpty() }

    private fun toStateLocked(): State = State(
        jobs.map { (id, internal) -> internal.toJob(id) },
        finishedJobs.toList()
    )

    private fun JobInternal.toJob(id: Int): Job = Job(
        id, title, transferred, total, lastSpeedBps, lastEtaSeconds,
        lastDirectoryCount, lastFileCount, isPaused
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

    private const val FINISHED_JOB_LIMIT = 5
}
