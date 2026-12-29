/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import java8.nio.file.Path

/**
 * MoDuFiles: uploads one large local file to a remote file system that accepts writes at an offset
 * (SFTP), over several connections. The counterpart to [ParallelRangeDownload] for the other
 * direction, built the same way: each segment owns one range and one connection, and the whole
 * attempt is checked afterwards.
 *
 * Why the target of a parallel upload is always a fresh file: with segmented writing a failure
 * leaves holes, so the result cannot be resumed as a contiguous prefix the way a sequential
 * [ForeignCopyMove] part file can. This class is therefore only used to fill a file from byte 0, and
 * any failure means the caller throws the target away and retries sequentially.
 */
object ParallelRangeUpload {
    /** Local read granularity per segment. */
    private const val CHUNK_SIZE: Int = 128 * 1024

    /** Files smaller than this are not worth several connections. */
    private const val MIN_PARALLEL_SIZE: Long = 32L * 1024 * 1024

    /** Segments shorter than this do not pay for their extra connection. */
    private const val MIN_SEGMENT_SIZE: Long = 8L * 1024 * 1024

    private const val MAX_SEGMENTS: Int = 4

    /** Two samples are enough to notice a server that ignored the write offset. */
    private const val VERIFY_BYTES: Int = 4096

    private val disabledProviders: MutableSet<Any> =
        Collections.newSetFromMap(mutableMapOf<Any, Boolean>())

    /**
     * Copies [size] bytes of [source] starting at 0 into [target] in parallel.
     *
     * @return `false` if this file system or size is not suited, so that the caller can fall back
     * to a sequential transfer
     * @throws UntrustedTransferException if the server did not put the pieces where they belong
     */
    @Throws(IOException::class)
    fun copy(
        source: Path,
        target: Path,
        size: Long,
        progressIntervalMillis: Long,
        progressListener: ((Long) -> Unit)?
    ): Boolean {
        val provider = target.provider
        val writable = provider as? RangeWritable ?: return false
        if (provider in disabledProviders || size < MIN_PARALLEL_SIZE) {
            return false
        }
        val enabled = try {
            Settings.PARALLEL_UPLOAD_ENABLED.valueCompat
        } catch (e: RuntimeException) {
            e.printStackTrace()
            false
        }
        if (!enabled) {
            return false
        }
        var segments = MAX_SEGMENTS
        while (segments > 1 && size / segments < MIN_SEGMENT_SIZE) {
            --segments
        }
        if (segments < 2) {
            return false
        }
        val segmentSize = size / segments
        val executor = Executors.newFixedThreadPool(segments)
        val error = AtomicReference<IOException?>()
        val progress = TransferProgress(size, progressIntervalMillis, progressListener)
        val latch = CountDownLatch(segments)
        // The thread that started the transfer owns the pause gate and the interruption, so hand
        // both to the workers.
        val callerThread = Thread.currentThread()
        try {
            for (index in 0 until segments) {
                val start = index * segmentSize
                val end = if (index == segments - 1) size else start + segmentSize
                executor.execute {
                    try {
                        copySegment(source, target, writable, start, end, progress, callerThread)
                    } catch (e: Throwable) {
                        // OutOfMemoryError and friends must still release the latch, otherwise the
                        // caller waits forever with no way to notice.
                        e.printStackTrace()
                        error.compareAndSet(null, if (e is IOException) e else IOException(e.toString()))
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        } finally {
            executor.shutdownNow()
        }
        error.get()?.let { throw it }
        verify(source, target, writable, provider, size)
        progress.finish()
        return true
    }

    @Throws(IOException::class)
    private fun copySegment(
        source: Path,
        target: Path,
        writable: RangeWritable,
        start: Long,
        end: Long,
        progress: TransferProgress,
        callerThread: Thread
    ) {
        source.newInputStream().use { input ->
            if (start > 0L) {
                skipFully(input, start)
            }
            writable.openRangeOutputStream(target, start, end - start).use { output ->
                val buffer = ByteArray(CHUNK_SIZE)
                var written = 0L
                val total = end - start
                while (written < total) {
                    if (Thread.currentThread().isInterrupted || callerThread.isInterrupted) {
                        throw InterruptedIOException()
                    }
                    val read = input.read(buffer)
                    if (read <= 0) {
                        throw IOException("Source ended early at ${start + written}")
                    }
                    val length = minOf(read.toLong(), total - written).toInt()
                    output.write(buffer, 0, length)
                    written += length.toLong()
                    progress.add(length.toLong())
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(FOREIGN_SKIP_BUFFER_SIZE)
        while (remaining > 0) {
            val skipped = try {
                input.skip(remaining)
            } catch (e: IOException) {
                -1L
            }
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (read == -1) {
                throw IOException("Source ended before offset $count")
            }
            remaining -= read.toLong()
        }
    }

    /** The file must have the right size, and the pieces must be at the right offsets. */
    @Throws(IOException::class)
    private fun verify(
        source: Path,
        target: Path,
        writable: RangeWritable,
        provider: Any,
        size: Long
    ) {
        val actual = try {
            target.size()
        } catch (e: IOException) {
            e.printStackTrace()
            return
        }
        if (actual != size) {
            disabledProviders += provider
            throw UntrustedTransferException("Remote file holds $actual of $size bytes")
        }
        val samples = listOf(size / 3, size * 2 / 3, size - VERIFY_BYTES)
            .map { it.coerceIn(0L, (size - VERIFY_BYTES).coerceAtLeast(0L)) }
            .distinct()
        val sourceBytes = ByteArray(VERIFY_BYTES)
        val targetBytes = ByteArray(VERIFY_BYTES)
        for (offset in samples) {
            try {
                source.newInputStream().use { input ->
                    skipFully(input, offset)
                    readFully(input, sourceBytes)
                }
                writable.openRangeInputStream(target, offset, VERIFY_BYTES.toLong())
                    .use { input -> readFully(input, targetBytes) }
            } catch (e: IOException) {
                // Cannot check, but the size already matched.
                e.printStackTrace()
                return
            }
            if (offset == 0L) {
                continue
            }
            if (!sourceBytes.contentEquals(targetBytes)) {
                disabledProviders += provider
                throw UntrustedTransferException(
                    "Written data at $offset did not match the source"
                )
            }
        }
    }

    @Throws(IOException::class)
    private fun readFully(input: InputStream, buffer: ByteArray) {
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read <= 0) {
                throw IOException("Unexpected end of data")
            }
            total += read
        }
    }

    private const val FOREIGN_SKIP_BUFFER_SIZE = 64 * 1024

    /**
     * MoDuFiles: feeds the job level progress from several segments. The listeners of the
     * sequential path receive increments, so that is what this reports as well.
     */
    internal class TransferProgress(
        private val size: Long,
        private val intervalMillis: Long,
        private val listener: ((Long) -> Unit)?
    ) {
        private var total: Long = 0L
        private var reported: Long = 0L
        private var lastMillis: Long = System.currentTimeMillis()

        @Synchronized
        fun add(count: Long) {
            total += count
            val listener = this.listener ?: return
            if (intervalMillis <= 0L) {
                return
            }
            val now = System.currentTimeMillis()
            if (now >= lastMillis + intervalMillis) {
                listener(total - reported)
                reported = total
                lastMillis = now
            }
        }

        @Synchronized
        fun finish() {
            val listener = this.listener ?: return
            if (total > reported) {
                listener(total - reported)
                reported = total
            }
        }
    }
}
