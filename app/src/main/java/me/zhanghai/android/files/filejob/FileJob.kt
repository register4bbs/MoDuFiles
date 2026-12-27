/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import me.zhanghai.android.files.util.showToast
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Random

abstract class FileJob {
    val id = Random().nextInt()

    internal lateinit var service: FileJobService
        private set

    fun runOn(service: FileJobService) {
        this.service = service
        val startedElapsedRealtime = android.os.SystemClock.elapsedRealtime()
        var completed = false
        try {
            run()
            completed = true
            // TODO: Toast
        } catch (e: InterruptedIOException) {
            // TODO
            e.printStackTrace()
        } catch (e: Exception) {
            e.printStackTrace()
            service.showToast(e.toString())
        } finally {
            TransferProgressStore.remove(id)
            if (completed) {
                // MoDuFiles change (modeled after MoDuFTP): keep a completion notification
                // instead of silently removing the progress one.
                postCompletionNotification(
                    (android.os.SystemClock.elapsedRealtime() - startedElapsedRealtime) / 1000
                )
            } else {
                service.notificationManager.cancel(id)
            }
        }
    }

    @Throws(IOException::class)
    protected abstract fun run()
}
