/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import me.zhanghai.android.files.util.closeSafe
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteFileAccessor
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * MoDuFiles: how many SFTP read requests may be in flight while reading sequentially.
 *
 * OpenSSH's sftp-server answers at most 32 KiB per read packet, so the number of in-flight requests
 * is what sets the ceiling: 48 of them is about 1.5 MiB, which keeps a single stream busy across a
 * wireless round trip instead of waiting on every packet.
 */
internal const val READ_AHEAD_REQUESTS = 48

/** MoDuFiles: how many SFTP write packets may be in flight while writing sequentially. */
internal const val PIPELINED_WRITES = 48

/** MoDuFiles: stream buffer used by the pipelined transfer streams. */
internal const val TRANSFER_BUFFER_SIZE = 256 * 1024

/**
 * MoDuFiles: sequential input stream for a remote file which keeps several SFTP read requests in
 * flight, so a copy costs one round trip per [READ_AHEAD_REQUESTS] packets instead of per packet.
 *
 * Skipping is answered by repositioning the read head instead of transferring and discarding the
 * skipped bytes, which is what a resumed download needs.
 */
internal class ReadAheadInputStream(private val file: RemoteFile) : InputStream() {
    private var offset: Long = 0L
    private var delegate: InputStream = newStream(0L)

    private fun newStream(fileOffset: Long): InputStream =
        BufferedInputStream(
            RemoteFileAccessor.newReadAheadInputStream(file, READ_AHEAD_REQUESTS, fileOffset),
            TRANSFER_BUFFER_SIZE
        )

    @Throws(IOException::class)
    override fun read(): Int = delegate.read().also { if (it != -1) ++offset }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        delegate.read(buffer, offset, length).also { if (it > 0) this.offset += it }

    @Throws(IOException::class)
    override fun skip(count: Long): Long {
        if (count <= 0L) {
            return 0L
        }
        // Never let the call fall through to the underlying stream: without a seekable skip it
        // would transfer and discard the skipped range, which is exactly what a resumed transfer
        // must avoid. Reposition instead by starting to read at the new offset.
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

/** MoDuFiles: sequential output stream which keeps [PIPELINED_WRITES] SFTP write packets in flight. */
internal class PipelinedOutputStream(
    private val file: RemoteFile,
    startingOffset: Long
) : OutputStream() {
    private val delegate: OutputStream = BufferedOutputStream(
        RemoteFileAccessor.newPipelinedOutputStream(file, startingOffset, PIPELINED_WRITES),
        TRANSFER_BUFFER_SIZE
    )

    @Throws(IOException::class)
    override fun write(buffer: ByteArray, offset: Int, length: Int) =
        delegate.write(buffer, offset, length)

    @Throws(IOException::class)
    override fun write(byte: Int) = delegate.write(byte)

    @Throws(IOException::class)
    override fun flush() = delegate.flush()

    @Throws(IOException::class)
    override fun close() {
        try {
            delegate.close()
        } finally {
            file.closeSafe()
        }
    }
}
