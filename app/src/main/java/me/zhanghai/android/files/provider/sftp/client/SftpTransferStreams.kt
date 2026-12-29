/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import me.zhanghai.android.files.util.closeSafe
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteFileAccessor
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * MoDuFiles: the largest payload one SFTP packet may carry.
 *
 * sshj hands the range it is given to a single `SSH_FXP_READ`/`SSH_FXP_WRITE`, and OpenSSH's
 * sftp-server keeps that payload in a fixed size buffer and refuses a larger write, which turns a
 * too big write into a failed transfer (last time: zero byte uploads). One packet of data is
 * therefore always bounded here, and speed comes from having many of them in flight instead.
 */
internal const val SFTP_PACKET_DATA_LIMIT: Int = 32 * 1024

/**
 * MoDuFiles: how many read requests, respectively write packets, may be in flight on one file.
 *
 * Upstream keeps a single outstanding operation, so a copy pays one round trip per packet: measured
 * against the same server on the same network it reached 7.3 MB/s for downloads and 3.6 MB/s for
 * uploads, while a single-connection FTP ran at the link limit of 11 MB/s. 32 packets of 32 KiB is
 * about 1 MiB in flight, which covers a wireless round trip without needing a second connection.
 */
internal const val SFTP_PENDING_PACKETS: Int = 32

/**
 * MoDuFiles: sequential read for a remote file with several read requests in flight on the same
 * connection.
 *
 * Skipping repositions the read head instead of transferring and discarding the bytes, which is
 * what resuming a download from a part file needs.
 */
internal class ReadAheadInputStream(private val file: RemoteFile) : InputStream() {
    private var offset: Long = 0L
    private var delegate: InputStream = newStream(0L)

    private fun newStream(fileOffset: Long): InputStream =
        RemoteFileAccessor.newReadAheadInputStream(file, SFTP_PENDING_PACKETS, fileOffset)

    @Throws(IOException::class)
    override fun read(): Int {
        if (offset >= size) {
            return -1
        }
        val read = delegate.read()
        if (read >= 0) {
            ++offset
        }
        return read
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (this.offset >= size) {
            return -1
        }
        // Ask for no more than one packet at a time: sshj reserves its read buffer per requested
        // byte, so a bigger request only costs memory without getting more data per round trip.
        val ask = minOf(length, SFTP_PACKET_DATA_LIMIT)
        val read = delegate.read(buffer, offset, ask)
        if (read > 0) {
            this.offset += read.toLong()
        }
        return read
    }

    @Throws(IOException::class)
    override fun skip(count: Long): Long {
        if (count <= 0L) {
            return 0L
        }
        val skipped = (size - offset).coerceAtMost(count)
        if (skipped <= 0L) {
            return 0L
        }
        delegate.close()
        delegate = newStream(offset + skipped)
        offset += skipped
        return skipped
    }

    override fun available(): Int = delegate.available()

    /** Total readable length, so that reads and skips cannot run past the end of the file. */
    var size: Long = Long.MAX_VALUE
        internal set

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
 * MoDuFiles: sequential write for a remote file with several write packets in flight on the same
 * connection, starting at [startingOffset] (the size of an already transferred part file when a
 * resumed upload continues).
 *
 * The remote size is compared with what was handed over before reporting success: a server that
 * refused the writes must not look like a transfer that merely got interrupted, because the part
 * file would then be resumed from data that never arrived.
 */
internal class PipelinedOutputStream(
    private val file: RemoteFile,
    private val startingOffset: Long
) : OutputStream() {
    private val delegate =
        RemoteFileAccessor.newPipelinedOutputStream(file, startingOffset, SFTP_PENDING_PACKETS)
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
        delegate.write(buffer, 0, bufferSize)
        written += bufferSize.toLong()
        bufferSize = 0
    }

    @Throws(IOException::class)
    override fun flush() {
        flushPacket()
        delegate.flush()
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
        // The size has to be read while the handle is still open, or the check cannot run.
        val expected = startingOffset + written
        var actual: Long = -1L
        if (thrown == null) {
            try {
                actual = file.length()
            } catch (e: IOException) {
                // Not being able to check must not fail an otherwise sound transfer.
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
            throw thrown
        }
        if (actual >= 0L && actual != expected && expected > 0L) {
            throw IOException("Remote file holds $actual bytes after $expected were written")
        }
    }
}
