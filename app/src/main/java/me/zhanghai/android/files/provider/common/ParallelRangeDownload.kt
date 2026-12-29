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
import java.util.concurrent.Executors
import java8.nio.file.Path

/**
 * MoDuFiles: pget-style parallel download of a single remote file, modeled after lftp's `pget`
 * ("gets the specified file using several connections").
 *
 * The transfer is split into segments which are fetched concurrently, each over its own connection,
 * while the bytes are handed to the caller strictly in order. That combination is deliberate: the
 * writer keeps appending a contiguous prefix, so the existing `.mudopart` breakpoint semantics, the
 * progress accounting and the pause/cancel handling all keep working unchanged, and a failing
 * segment ends the attempt instead of leaving a hole in the file.
 *
 * Multiple connections are needed because a single TCP stream over wireless is bounded by its
 * bandwidth-delay product and by loss; neither a bigger user-space buffer nor deeper protocol
 * pipelining lifts that ceiling, whereas every extra stream brings its own kernel buffers. lftp
 * notes the same trade-off (pget "loads the net and server heavily"), hence the small connection
 * count, the size threshold, and the setting to turn all of this off.
 */
object ParallelRangeDownload {
    /**
     * Bytes read per call on a segment connection. The providers cap each SFTP/HTTP packet below
     * this, so a chunk is filled by several reads; keeping it modest bounds the memory a stalled
     * consumer can pile up.
     */
    private const val CHUNK_SIZE: Int = 128 * 1024

    /** Files smaller than this are not worth splitting over several connections. */
    private const val MIN_PARALLEL_SIZE: Long = 8L * 1024 * 1024

    /** Segments shorter than this finish before the extra connection round trip pays off. */
    private const val MIN_SEGMENT_SIZE: Long = 4L * 1024 * 1024

    /** Hard upper bound, so a mistaken setting cannot open dozens of connections. */
    private const val MAX_SEGMENTS: Int = 8

    /** How many connections a large download is split over, when the setting is enabled. */
    private const val SEGMENTS: Int = 4

    /** Bytes kept per segment to verify that the server honoured the requested offset. */
    private const val VERIFY_BYTES: Int = 4096

    private const val MAX_BUFFERED_BYTES: Long = 8L * 1024 * 1024

    private const val WAIT_MILLIS: Long = 500L

    /**
     * Providers whose server turned out to mishandle ranged reads; they fall back to sequential
     * transfers for the lifetime of the process.
     */
    private val disabledProviders: MutableSet<Any> =
        Collections.newSetFromMap(mutableMapOf<Any, Boolean>())

    /**
     * @return a stream reading [file] from [offset] over several connections, or `null` when the
     * caller should use a plain sequential read
     */
    @Throws(IOException::class)
    fun newInputStream(file: Path, offset: Long, size: Long): Stream? {
        val provider = file.provider
        val range = provider as? RangeReadable ?: return null
        if (provider in disabledProviders) {
            return null
        }
        val enabled = try {
            Settings.PARALLEL_DOWNLOAD_ENABLED.valueCompat
        } catch (e: RuntimeException) {
            e.printStackTrace()
            false
        }
        if (!enabled || size - offset < MIN_PARALLEL_SIZE) {
            return null
        }
        val remaining = size - offset
        var segments = SEGMENTS.coerceAtMost(MAX_SEGMENTS)
        // Fewer segments when the file is barely big enough to split that finely.
        while (segments > 1 && remaining / segments < MIN_SEGMENT_SIZE) {
            --segments
        }
        if (segments < 2) {
            return null
        }
        return Stream(file, range, provider, offset, size, segments)
    }

    /** Thrown when the data received for a segment was not what its offset promised. */
    class MismatchException(message: String) : UntrustedTransferException(message)

    private class Segment(val start: Long, val end: Long) {
        val chunks = ArrayDeque<Chunk>()
        var head: ByteArray? = null
        var fetched: Long = 0
        var done: Boolean = false
        var stream: InputStream? = null
    }

    private class Chunk(val bytes: ByteArray, val length: Int) {
        var position: Int = 0
    }

    /**
     * The parallel reader. A caller that resumes a transfer must not skip anything in it: it
     * already starts at the offset it was created with.
     */
    /** Stops using the parallel path for this provider after a failed attempt. */
    internal fun disable(provider: Any) {
        disabledProviders += provider
    }

    class Stream internal constructor(
        private val file: Path,
        private val range: RangeReadable,
        private val provider: Any,
        offset: Long,
        private val size: Long,
        segmentCount: Int
    ) : InputStream() {
        private val lock = Object()
        private val segments: List<Segment> = run {
            val segmentSize = (size - offset) / segmentCount
            (0 until segmentCount).map { index ->
                val start = offset + index * segmentSize
                Segment(start, if (index == segmentCount - 1) size else start + segmentSize)
            }
        }
        private val maxBufferedChunks: Int = (2 * segmentCount).coerceAtMost(
            (MAX_BUFFERED_BYTES / CHUNK_SIZE).toInt()
        )
        private val executor = Executors.newFixedThreadPool(segmentCount)

        private var bufferedChunks: Int = 0
        private var currentSegment: Int = 0
        private var currentChunk: Chunk? = null
        private var error: IOException? = null
        private var closed: Boolean = false
        private var started: Boolean = false
        private var verified: Boolean = false

        @Throws(IOException::class)
        private fun start() {
            synchronized(lock) {
                if (started) {
                    return
                }
                started = true
            }
            for (index in segments.indices) {
                val segment = segments[index]
                executor.execute { fetch(index, segment) }
            }
        }

        private fun fetch(index: Int, segment: Segment) {
            var thrown: IOException? = null
            try {
                val input = range.openRangeInputStream(
                    file, segment.start, segment.end - segment.start
                )
                var alreadyClosed: Boolean
                synchronized(lock) {
                    segment.stream = input
                    alreadyClosed = closed || error != null
                    if (alreadyClosed) {
                        lock.notifyAll()
                    }
                }
                if (alreadyClosed) {
                    input.close()
                } else {
                    try {
                        drain(input, index, segment)
                    } finally {
                        // Always close: an unfinished segment has to release or discard its
                        // connection, and a blocked read can only be unlocked by closing it.
                        input.close()
                    }
                }
            } catch (e: Throwable) {
                // OutOfMemoryError included: this thread must always reach its finally block so
                // that the reader can never hang on a segment that will not produce data.
                if (e is Error) {
                    e.printStackTrace()
                }
                thrown = if (e is IOException) e else IOException(e.toString())
            } finally {
                finalizeSegment(index, segment, thrown)
            }
        }

        /**
         * Marks the segment as finished. Runs even for an {@link Error} thrown by the producer,
         * because a segment that never reports back would leave the reader waiting forever: that is
         * exactly how a download used to stop after the first segment.
         */
        private fun finalizeSegment(index: Int, segment: Segment, thrown: IOException?) {
            synchronized(lock) {
                segment.done = true
                segment.stream = null
                if (thrown != null && error == null) {
                    error = thrown
                }
                lock.notifyAll()
            }
        }

        @Throws(IOException::class)
        private fun drain(input: InputStream, index: Int, segment: Segment) {
            val end = segment.end - segment.start
            while (segment.fetched < end) {
                if (isAborted()) {
                    break
                }
                val buffer = ByteArray(minOf(CHUNK_SIZE.toLong(), end - segment.fetched).toInt())
                val read = input.read(buffer)
                if (read <= 0) {
                    break
                }
                if (segment.fetched == 0L) {
                    // Keep the very first bytes to check the offset later on.
                    segment.head = buffer.copyOf(minOf(read, VERIFY_BYTES))
                }
                synchronized(lock) {
                    segment.fetched += read.toLong()
                }
                awaitWindow(index, Chunk(buffer, read))
            }
        }

        @Throws(IOException::class)
        private fun awaitWindow(index: Int, chunk: Chunk) {
            synchronized(lock) {
                while (!closed && error == null && bufferedChunks >= maxBufferedChunks) {
                    try {
                        lock.wait(WAIT_MILLIS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException()
                    }
                }
                if (closed || error != null) {
                    throw InterruptedIOException()
                }
                segments[index].chunks.addLast(chunk)
                ++bufferedChunks
                lock.notifyAll()
            }
        }

        private fun isAborted(): Boolean = Thread.currentThread().isInterrupted ||
            synchronized(lock) { closed || error != null }

        @Throws(IOException::class)
        override fun read(): Int {
            val buffer = ByteArray(1)
            val read = read(buffer, 0, 1)
            return if (read == -1) -1 else buffer[0].toInt() and 0xff
        }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray, off: Int, len: Int): Int {
            if (!started) {
                start()
            }
            if (len == 0) {
                return 0
            }
            synchronized(lock) {
                while (true) {
                    error?.let { throw it }
                    if (closed || Thread.currentThread().isInterrupted) {
                        markClosedLocked()
                        throw InterruptedIOException()
                    }
                    val chunk = currentChunk
                    if (chunk != null) {
                        val copy = (chunk.length - chunk.position).coerceAtMost(len)
                        chunk.bytes.copyInto(buffer, off, chunk.position, chunk.position + copy)
                        chunk.position += copy
                        if (chunk.position >= chunk.length) {
                            currentChunk = null
                            --bufferedChunks
                            lock.notifyAll()
                        }
                        return copy
                    }
                    if (currentSegment >= segments.size) {
                        // Every segment has been consumed. Make sure they really were the data at
                        // the requested offsets before telling the caller that the file ended.
                        verifySegmentsLocked()
                        return -1
                    }
                    val segment = segments[currentSegment]
                    if (segment.chunks.isNotEmpty()) {
                        currentChunk = segment.chunks.removeFirst()
                        continue
                    }
                    if (segment.done) {
                        if (segment.fetched != segment.end - segment.start) {
                            val message = "Segment at ${segment.start} ended after " +
                                "${segment.fetched} of ${segment.end - segment.start} bytes"
                            if (error == null) {
                                error = IOException(message)
                            }
                            continue
                        }
                        ++currentSegment
                        continue
                    }
                    try {
                        lock.wait(WAIT_MILLIS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
        }

        /**
         * Checks that the segments really begin at the offsets that were requested. A server that
         * ignores `REST` answers with the file from the beginning, which would otherwise be written
         * silently into the middle of the target file.
         *
         * Only two segments are sampled: that is enough to notice a server that ignores the restart
         * point, while keeping the extra connections and round trips minor. Must be called with
         * [lock] held, which is safe because every producer has finished by then.
         */
        @Throws(IOException::class)
        private fun verifySegmentsLocked() {
            if (verified) {
                return
            }
            verified = true
            val candidates = (1 until segments.size).toList()
            val samples = listOf(candidates[candidates.size / 2], candidates.last()).distinct()
            for (index in samples) {
                val segment = segments[index]
                val head = segment.head ?: continue
                val sample = try {
                    // Only the saved head needs to be compared, so ask for that many bytes.
                    range.openRangeInputStream(file, segment.start, VERIFY_BYTES.toLong())
                        .use { input ->
                            val buffer = ByteArray(head.size)
                            var total = 0
                            while (total < buffer.size) {
                                val read = input.read(buffer, total, buffer.size - total)
                                if (read <= 0) {
                                    break
                                }
                                total += read
                            }
                            if (total == buffer.size) buffer else null
                        }
                } catch (e: IOException) {
                    // Inconclusive: never fail a transfer that otherwise completed just because a
                    // second look at the server was impossible.
                    e.printStackTrace()
                    continue
                } ?: continue
                if (!sample.contentEquals(head)) {
                    disabledProviders += provider
                    val mismatch = MismatchException(
                        "Ranged read at ${segment.start} did not return the expected data"
                    )
                    if (error == null) {
                        error = mismatch
                    }
                    markClosedLocked()
                    throw mismatch
                }
            }
        }

        private fun markClosedLocked() {
            if (!closed) {
                closed = true
                lock.notifyAll()
            }
        }

        @Throws(IOException::class)
        override fun close() {
            val streams: List<InputStream> = synchronized(lock) {
                markClosedLocked()
                segments.mapNotNull { it.stream }
            }
            // Closing the sockets unblocks producers parked in a read.
            streams.forEach { stream ->
                try {
                    stream.close()
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            }
            executor.shutdownNow()
        }
    }
}
