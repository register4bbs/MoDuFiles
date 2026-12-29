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
 * sshj does not split anything for us: `RemoteFile#write()` and its stream classes send the range
 * they are given as one `SSH_FXP_WRITE`. OpenSSH's sftp-server keeps that payload in a fixed size
 * buffer and refuses a larger request, which used to turn pipelined uploads into zero byte files.
 * 32 KiB is what every server we target accepts, and it is also what OpenSSH answers for a read.
 */
internal const val SFTP_PACKET_DATA_LIMIT: Int = 32 * 1024

/**
 * MoDuFiles: how many SFTP read requests may be in flight while reading sequentially.
 *
 * With [SFTP_PACKET_DATA_LIMIT] sized requests that is about 1 MiB of in-flight data: enough to keep
 * a stream busy across a wireless round trip, without sshj allocating a read buffer per requested
 * byte (asking for more than one packet only burns memory, the server answers 32 KiB anyway).
 */
internal const val READ_AHEAD_REQUESTS: Int = 32

/** MoDuFiles: how many SFTP write packets may be in flight while writing sequentially. */
internal const val PIPELINED_WRITES: Int = 32

/**
 * MoDuFiles: cleared once a pipelined write turned out to be unusable against the current server,
 * so that retries fall back to the plain byte channel path.
 */
internal object SftpPipelining {
    @Volatile
    var writes: Boolean = true
}

/**
 * MoDuFiles: sequential input stream for a remote file which keeps several SFTP read requests in
 * flight, so a copy costs one round trip per [READ_AHEAD_REQUESTS] packets instead of per packet.
 *
 * Skipping repositions the read head instead of transferring and discarding the skipped bytes,
 * which is what a resumed download needs.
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
        delegate.close()
        delegate = newStream(this.offset + count)
        this.offset += count
        return count
    }

    override fun available(): Int = delegate.available()

    @Throws(IOException::class)
    override fun close() {
        var thrown: IOException? = null
        try {
            flush()
            delegate.close()
        } catch (e: IOException) {
            thrown = e
        }
        // The size has to be read before the handle is closed, otherwise the check can never run.
        var actual: Long = -1L
        val expected = startingOffset + written
        if (thrown == null && verifySize) {
            try {
                actual = file.length()
            } catch (e: IOException) {
                // Cannot check; do not fail a transfer over that alone.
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
