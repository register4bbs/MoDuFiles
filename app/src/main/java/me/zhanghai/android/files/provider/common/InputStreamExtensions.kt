/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

/**
 * Buffer used by the streaming copy loops of the file providers (MoDuFiles).
 *
 * This is only a buffer size, not a change of algorithm: the transfer still goes through one
 * connection with the upstream sequential copy loop. The 8 KiB default meant one round trip every
 * 8 KiB, which is far below what a local area network carries.
 */
const val COPY_BUFFER_SIZE: Int = 128 * 1024

/** MoDuFiles: waits while the user paused this transfer, then honours cancellation. */
@Throws(InterruptedIOException::class)
private fun throwIfPausedOrInterrupted() {
    JobPauses.awaitIfPaused()
    if (Thread.interrupted()) {
        throw InterruptedIOException()
    }
}

// Can handle ProgressCopyOption.
@Throws(IOException::class)
fun InputStream.copyTo(
    outputStream: OutputStream,
    intervalMillis: Long,
    listener: ((Long) -> Unit)?
) {
    val buffer = ByteArray(COPY_BUFFER_SIZE)
    var lastProgressMillis = System.currentTimeMillis()
    var copiedSize = 0L
    while (true) {
        val readSize = read(buffer)
        if (readSize == -1) {
            break
        }
        outputStream.write(buffer, 0, readSize)
        copiedSize += readSize.toLong()
        throwIfPausedOrInterrupted()
        val currentTimeMillis = System.currentTimeMillis()
        if (listener != null && currentTimeMillis >= lastProgressMillis + intervalMillis) {
            listener(copiedSize)
            lastProgressMillis = currentTimeMillis
            copiedSize = 0
        }
    }
    listener?.invoke(copiedSize)
}

@Throws(IOException::class)
fun InputStream.readFully(buffer: ByteArray, offset: Int, length: Int): Int {
    var totalReadSize = 0
    while (totalReadSize < length) {
        val readSize = read(buffer, offset + totalReadSize, length - totalReadSize)
        if (readSize == -1) {
            break
        }
        totalReadSize += readSize
    }
    return totalReadSize
}

