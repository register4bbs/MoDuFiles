/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

/**
 * MoDuFiles: lets the user pause a running transfer from the in-app progress banner (modeled after
 * MoDuFTP's pause/resume). The byte pumping loops call [awaitIfPaused] once per buffer, so a
 * paused job stops moving data within one buffer and continues exactly where it stopped.
 */
class JobPauser {
    @Volatile
    var isPaused: Boolean = false
        private set

    private val lock = Object()

    fun setPaused(paused: Boolean) {
        if (isPaused == paused) {
            return
        }
        isPaused = paused
        if (!paused) {
            synchronized(lock) { lock.notifyAll() }
        }
    }

    /** Blocks while paused; returns when resumed, or when the thread is interrupted (cancelled). */
    fun awaitIfPaused() {
        while (isPaused && !Thread.currentThread().isInterrupted) {
            synchronized(lock) {
                if (!isPaused) {
                    break
                }
                try {
                    lock.wait(WAIT_MILLIS)
                } catch (e: InterruptedException) {
                    // Keep the interrupt pending so the caller's interruption check fires.
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }

    private companion object {
        private const val WAIT_MILLIS = 1000L
    }
}

/**
 * MoDuFiles: the pauser of the job running on the current thread, so that the generic copy loops in
 * the providers can honor the pause without knowing anything about file jobs.
 */
object JobPauses {
    private val current = ThreadLocal<JobPauser?>()

    fun setCurrent(pauser: JobPauser?) {
        current.set(pauser)
    }

    fun awaitIfPaused() {
        current.get()?.awaitIfPaused()
    }
}
