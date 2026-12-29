/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import me.zhanghai.android.files.provider.common.UntrustedTransferException
import me.zhanghai.android.files.util.closeSafe
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteFileAccessor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * MoDuFiles: the largest payload a single SFTP packet may carry.
 *
 * sshj does not split anything for us: `RemoteFile#write()` and the stream classes hand the range
 * they are given to one `SSH_FXP_WRITE`. OpenSSH's sftp-server keeps that payload in a fixed size
 * buffer and refuses a larger request, which is what turned pipelined uploads into zero byte files.
 * 32 KiB is accepted everywhere and is also what OpenSSH answers for a read, so both directions are
 * chunked to it here.
 */
internal const val SFTP_PACKET_DATA_LIMIT: Int = 32 * 1024

/**
 * MoDuFiles: how many SFTP read requests may be in flight while reading sequentially. With packets
 * of [SFTP_PACKET_DATA_LIMIT] that is about 1 MiB of in-flight data: enough to keep a stream busy
 * across a wireless round trip, without the tens of megabytes that asking for more per request made
 * sshj reserve.
 */
internal const val READ_AHEAD_REQUESTS: Int = 32

/** MoDuFiles: how many SFTP write packets may be in flight while writing sequentially. */
internal const val PIPELINED_WRITES: Int = 32

/**
 * MoDuFiles: cleared once a pipelined write turned out to be unusable against the current server,
 * so that transfers fall back to the plain byte channel path.
 */
internal object SftpPipelining {
    @Volatile
    var writes: Boolean = true
}

/**
 * MoDuFiles: sequential input stream for a remote file, with several SFTP read requests in flight
 * so that a copy costs one round trip per [READ_AHEAD_REQUESTS] packets instead of per packet.
 *
 * Skipping repositions the read head instead of transferring and discarding the skipped bytes, which
 * is what a resumed download needs.
 */
internal class ReadAheadInputStream(private val file: RemoteFile) : InputStream() {
    private var offset: Long = 0L
    private var delegate: InputStream = newStream(0L)

    private fun newStream(fileOffset: Long): InputStream = PacketLimitedInputStream(
        RemoteFileAccessor.newReadAheadInputStream(file, READ_AHEAD_REQUESTS, fileOffset)
    )

    @Throws(IOException::class)
    override fun read(): Int = delegate.read().also { if (it != -1) ++offset }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate.read(buffer, offset, length).also { if (it > 0) this.offset += it.toLong() }

    @Throws(IOException::class)
    override fun skip(count: Long): Long {
        if (count <= 0L) {
            return 0L
        }
        // Never fall through to the underlying stream: it has no seek, so skipping would transfer
        // and discard the whole skipped range, exactly what a resumed download must avoid.
        delegate.close()
        delegate = newStream(this.offset + count)
        this.offset += count
        return count
    }

    override fun available(): Int = delegate.available()

    @Throws(IOException::class)
    override fun close() {
        try {
            delegate.close()
        } finally {
            file.closeSafe()
        }
    }
}

/**
 * MoDuFiles: reads one range of a remote file with several read requests in flight, for the
 * pget-style parallel download. The stream stops at the end of its range, so a segment can never
 * overrun into the next one.
 */
internal class RangeInputStream(
    private val file: RemoteFile,
    fileOffset: Long,
    length: Long
) : InputStream() {
    private val delegate = PacketLimitedInputStream(
        RemoteFileAccessor.newReadAheadInputStream(file, READ_AHEAD_REQUESTS, fileOffset, length),
        length
    )

    @Throws(IOException::class)
    override fun read(): Int = delegate.read()

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate.read(buffer, offset, length)

    override fun available(): Int = delegate.available()

    @Throws(IOException::class)
    override fun close() {
        try {
            delegate.close()
        } finally {
            file.closeSafe()
        }
    }
}

/**
 * MoDuFiles: caps every call into [delegate] at one packet of data and, when given, at [limit] bytes
 * in total.
 *
 * The packet cap matters twice: it keeps sshj from reserving a read buffer per requested byte, and
 * it keeps writes inside what a server accepts.
 */
private class PacketLimitedInputStream(
    private val delegate: InputStream,
    private val limit: Long = Long.MAX_VALUE
) : InputStream() {
    private var remaining: Long = limit

    @Throws(IOException::class)
    override fun read(): Int {
        if (remaining <= 0L) {
            return -1
        }
        val read = delegate.read()
        if (read >= 0) {
            --remaining
        }
        return read
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining <= 0L) {
            return -1
        }
        val ask = minOf(length.toLong(), remaining, SFTP_PACKET_DATA_LIMIT.toLong()).toInt()
        val read = delegate.read(buffer, offset, ask)
        if (read > 0) {
            remaining -= read.toLong()
        }
        return read
    }

    override fun available(): Int =
        (delegate.available().toLong().coerceAtMost(remaining)).toInt()

    @Throws(IOException::class)
    override fun close() {
        delegate.close()
    }
}

/**
 * MoDuFiles: sequential output stream that keeps [PIPELINED_WRITES] SFTP write packets in flight,
 * each carrying at most [SFTP_PACKET_DATA_LIMIT] bytes.
 *
 * On close the remote size is compared with what was handed over. A server that refused the writes
 * must not look like a transfer that merely got interrupted, because resuming from such a part file
 * could corrupt the result: a mismatch is reported as an [UntrustedTransferException] and turns
 * pipelined writing off for the rest of the process.
 */
internal class PipelinedOutputStream(
    private val file: RemoteFile,
    private val startingOffset: Long,
    /**
     * Segment streams of a parallel upload share one file, so only the coordinator can judge the
     * final size; they pass `false`.
     */
    private val verifySize: Boolean = true
) : OutputStream() {
    private val delegate =
        RemoteFileAccessor.newPipelinedOutputStream(file, startingOffset, PIPELINED_WRITES)
    private val buffer = ByteArray(SFTP_PACKET_DATA_LIMIT)
    private var bufferSize: Int = 0
    private var written: Long = 0L

    @Throws(IOException::class)
    override fun write(byte: Int) {
        if (bufferSize == buffer.size) {
            flushPacket()
        }
        buffer[bufferSize++] = byte.toByte()
    }

    @Throws(IOException::class)
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        var position = offset
        var remaining = length
        while (remaining > 0) {
            val copy = minOf(remaining, buffer.size - bufferSize)
            bytes.copyInto(buffer, bufferSize, position, position + copy)
            bufferSize += copy
            position += copy
            remaining -= copy
            if (bufferSize == buffer.size) {
                flushPacket()
            }
        }
    }

    @Throws(IOException::class)
    private fun flushPacket() {
        if (bufferSize == 0) {
            return
        }
        try {
            delegate.write(buffer, 0, bufferSize)
        } catch (e: IOException) {
            SftpPipelining.writes = false
            throw e
        }
        written += bufferSize.toLong()
        bufferSize = 0
    }

    @Throws(IOException::class)
    override fun flush() {
        flushPacket()
        try {
            delegate.flush()
        } catch (e: IOException) {
            SftpPipelining.writes = false
            throw e
        }
    }

    @Throws(IOException::class)
    override fun close() {
        var thrown: IOException? = null
        try {
            flush()
            delegate.close()
        } catch (e: IOException) {
            thrown = e
        }
        // The size has to be read before the handle is closed, or the check can never run.
        val expected = startingOffset + written
        var actual: Long = -1L
        if (thrown == null && verifySize) {
            try {
                actual = file.length()
            } catch (e: IOException) {
                // Cannot check; do not fail an otherwise sound transfer over that alone.
                e.printStackTrace()
            }
        }
        try {
            file.closeSafe()
        } catch (e: IOException) {
            if (thrown == null) {
                thrown = e
            } else {
                thrown.addSuppressed(e)
            }
        }
        if (thrown != null) {
            SftpPipelining.writes = false
            throw thrown
        }
        if (verifySize && actual >= 0L && actual != expected) {
            SftpPipelining.writes = false
            throw UntrustedTransferException(
                "Remote file holds $actual bytes after $expected were written"
            )
        }
    }
}
