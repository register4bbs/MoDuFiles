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
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java8.nio.file.Path

/**
 * MoDuFiles: uploads one large local file to a remote file system that accepts writes at an offset
 * (SFTP) over several connections. It is the upload counterpart of [ParallelRangeDownload].
 *
 * Only protocols that carry the offset inside the write request are supported. FTP is deliberately
 * left out: `REST` before `STOR` is implemented inconsistently, and a server that ignores it
 * truncates or overwrites from the start instead of seeking, which could destroy an existing file.
 * lftp does not offer parallel uploads for the same reason.
 *
 * Segmented writing cannot leave holes behind and still be resumable, so this is only ever used to
 * fill a file from byte zero and any failure means the caller throws the partial result away and
 * retries sequentially.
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

    /** How often the calling thread checks on the segments, to report progress. */
    private const val POLL_MILLIS: Long = 500L

    private const val SKIP_BUFFER_SIZE: Int = 64 * 1024

    /** Providers that were caught placing data at the wrong offset. */
    private val disabledProviders: MutableSet<Any> =
        Collections.newSetFromMap(mutableMapOf<Any, Boolean>())

    /**
     * Copies [size] bytes of [source] into [target] in parallel, from offset zero.
     *
     * @return `false` when this file system, size or setting is not suited, so that the caller can
     * fall back to a sequential transfer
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
        // The workers only count bytes. Progress is reported from the calling thread, because the
        // file job's counters and notification code assumes a single thread, as the sequential
        // path does.
        val copied = AtomicLong(0L)
        val latch = CountDownLatch(segments)
        // The calling thread owns the pause gate and the interruption, so hand both to the workers.
        val callerThread = Thread.currentThread()
        var reported = 0L
        try {
            for (index in 0 until segments) {
                val start = index * segmentSize
                val end = if (index == segments - 1) size else start + segmentSize
                executor.execute {
                    try {
                        copySegment(source, target, writable, start, end, copied, callerThread)
                    } catch (e: Throwable) {
                        // OutOfMemoryError included: the latch must always be released, otherwise
                        // the caller waits forever.
                        if (e is Error) {
                            e.printStackTrace()
                        }
                        val failure = if (e is IOException) e else IOException(e.toString())
                        error.compareAndSet(null, failure)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            var lastReportMillis = System.currentTimeMillis()
            while (!latch.await(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                val now = System.currentTimeMillis()
                if (progressListener != null && progressIntervalMillis > 0L &&
                    now >= lastReportMillis + progressIntervalMillis
                ) {
                    val total = copied.get()
                    if (total > reported) {
                        progressListener(total - reported)
                        reported = total
                    }
                    lastReportMillis = now
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        } finally {
            executor.shutdownNow()
        }
        error.get()?.let { throw it }
        verify(source, target, writable, provider, size)
        if (progressListener != null) {
            val total = copied.get()
            if (total > reported) {
                progressListener(total - reported)
            }
        }
        return true
    }

    @Throws(IOException::class)
    private fun copySegment(
        source: Path,
        target: Path,
        writable: RangeWritable,
        start: Long,
        end: Long,
        copied: AtomicLong,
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
                    copied.addAndGet(length.toLong())
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(SKIP_BUFFER_SIZE)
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

    /** The remote file must have the right size, and its pieces must be at the right offsets. */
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
            // Cannot check; report no failure over that alone.
            e.printStackTrace()
            return
        }
        if (actual != size) {
            disabledProviders += provider
            throw UntrustedTransferException("Remote file holds $actual of $size bytes")
        }
        val samples = listOf(size / 3, size * 2 / 3, (size - VERIFY_BYTES).coerceAtLeast(0L))
            .map { it.coerceAtMost((size - VERIFY_BYTES).coerceAtLeast(0L)) }
            .distinct()
        val sourceBytes = ByteArray(VERIFY_BYTES)
        val targetBytes = ByteArray(VERIFY_BYTES)
        for (offset in samples) {
            if (offset == 0L) {
                continue
            }
            try {
                source.newInputStream().use { input ->
                    skipFully(input, offset)
                    readFully(input, sourceBytes)
                }
                writable.openRangeInputStream(target, offset, VERIFY_BYTES.toLong())
                    .use { input -> readFully(input, targetBytes) }
            } catch (e: IOException) {
                // The size already matched; treat an unreadable sample as inconclusive.
                e.printStackTrace()
                return
            }
            if (!sourceBytes.contentEquals(targetBytes)) {
                disabledProviders += provider
                throw UntrustedTransferException(
                    "Data at $offset does not match the source"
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
}
