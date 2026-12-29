/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.ArrayDeque

private const val MAX_QUEUED_CHUNKS = 8
private const val WAIT_MILLIS = 200L
private const val JOIN_MILLIS = 3000L

/**
 * MoDuFiles: copies bytes through a bounded queue so that waiting for the network and waiting for
 * the disk never add up (FileZilla overlaps them the same way with its asynchronous buffer pool; see
 * `controlsocket.cpp` and `lib/aio/aio.cpp` there).
 *
 * The calling thread keeps doing the writing on purpose: it stays the thread that owns the pause
 * gate and that the job service interrupts when a transfer is cancelled, so pausing, resuming and
 * cancelling behave exactly as with [copyTo]. Byte order and the numbers handed to the progress
 * listener are identical too.
 */
@Throws(IOException::class)
fun InputStream.copyToOverlapped(
    outputStream: OutputStream,
    intervalMillis: Long,
    listener: ((Long) -> Unit)?
) {
    val pump = CopyPump(this)
    var unreportedBytes = 0L
    var lastProgressMillis = System.currentTimeMillis()
    try {
        pump.startReader()
        while (true) {
            JobPauses.awaitIfPaused()
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
            when (val event = pump.next()) {
                is CopyPumpEvent.Data -> {
                    outputStream.write(event.bytes)
                    unreportedBytes += event.bytes.size.toLong()
                    val now = System.currentTimeMillis()
                    if (listener != null && intervalMillis > 0L &&
                        now >= lastProgressMillis + intervalMillis
                    ) {
                        listener(unreportedBytes)
                        unreportedBytes = 0L
                        lastProgressMillis = now
                    }
                }
                CopyPumpEvent.End -> {
                    pump.stop()
                    break
                }
                is CopyPumpEvent.Failed -> {
                    pump.stop()
                    throw event.error
                }
            }
        }
    } catch (e: IOException) {
        pump.stop()
        throw e
    } finally {
        pump.joinReader()
    }
    listener?.invoke(unreportedBytes)
}

private sealed class CopyPumpEvent {
    class Data(val bytes: ByteArray) : CopyPumpEvent()
    object End : CopyPumpEvent()
    class Failed(val error: IOException) : CopyPumpEvent()
}

/** A bounded byte queue between one reader thread and the calling writer thread. */
private class CopyPump(private val source: InputStream) {
    private val lock = Object()
    private val queue = ArrayDeque<ByteArray>()
    private var sourceError: IOException? = null
    private var sourceDone = false
    private var stopped = false
    private lateinit var reader: Thread

    fun startReader() {
        reader = Thread { readLoop() }
        reader.name = "MoDuFilesCopyReader"
        reader.isDaemon = true
        reader.start()
    }

    private fun readLoop() {
        var failure: IOException? = null
        try {
            while (true) {
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                val read = source.read(buffer)
                if (read <= 0) {
                    break
                }
                val chunk = if (read == buffer.size) buffer else buffer.copyOf(read)
                if (!enqueue(chunk)) {
                    break
                }
            }
        } catch (e: Throwable) {
            // OutOfMemoryError included: the writer must never be left waiting for a chunk that
            // will never arrive.
            if (e is Error) {
                e.printStackTrace()
            }
            failure = if (e is IOException) e else IOException(e.toString())
        }
        synchronized(lock) {
            if (sourceError == null) {
                sourceError = failure
            }
            sourceDone = true
            lock.notifyAll()
        }
    }

    /** Waits for room in the window, then queues [chunk]. Returns false when the pump stopped. */
    @Throws(IOException::class)
    private fun enqueue(chunk: ByteArray): Boolean {
        synchronized(lock) {
            while (queue.size >= MAX_QUEUED_CHUNKS && !stopped &&
                !Thread.currentThread().isInterrupted
            ) {
                try {
                    lock.wait(WAIT_MILLIS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            if (stopped) {
                return false
            }
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
            queue.addLast(chunk)
            lock.notifyAll()
            return true
        }
    }

    /** Blocks until a chunk, the end of the source, or an error is available. */
    @Throws(IOException::class)
    fun next(): CopyPumpEvent {
        while (true) {
            var result: CopyPumpEvent? = null
            synchronized(lock) {
                if (queue.isNotEmpty()) {
                    result = CopyPumpEvent.Data(queue.removeFirst())
                    lock.notifyAll()
                } else if (sourceError != null) {
                    result = CopyPumpEvent.Failed(sourceError!!)
                } else if (sourceDone) {
                    result = CopyPumpEvent.End
                } else {
                    try {
                        lock.wait(WAIT_MILLIS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        result = CopyPumpEvent.Failed(InterruptedIOException())
                    }
                }
            }
            result?.let { return it }
        }
    }

    fun stop() {
        synchronized(lock) {
            stopped = true
            lock.notifyAll()
        }
    }

    /** Releases the source and waits briefly, so a cancelled job cannot hang on a socket read. */
    fun joinReader() {
        stop()
        if (!::reader.isInitialized || !reader.isAlive) {
            return
        }
        try {
            source.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        try {
            reader.join(JOIN_MILLIS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (reader.isAlive) {
            reader.interrupt()
        }
    }
}
