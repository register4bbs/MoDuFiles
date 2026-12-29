/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.Path as Java8Path
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.SocketException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.DelegateInputStream
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.util.AddressResolver
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedOutputStream
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPClientConfig
import org.apache.commons.net.ftp.FTPCmd
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient

object Client {
    /**
     * MoDuFiles: commons-net wraps the data streams in a buffer of this size. Note that this is
     * *not* the socket buffer: the socket buffers stay untouched on purpose, because setting
     * SO_RCVBUF/SO_SNDBUF switches off the kernel's auto-tuning, which is exactly what a wireless
     * link with a varying round trip time needs (FileZilla likewise only ever sets what it must).
     */
    private const val FTP_TRANSFER_BUFFER_SIZE = 256 * 1024

    private val TIMESTAMP_FORMATTER =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT)
            .withChronology(IsoChronology.INSTANCE)
            .withZone(ZoneOffset.UTC)

    @Volatile
    lateinit var authenticator: Authenticator

    private val clientPool = mutableMapOf<Authority, MutableList<FTPClient>>()

    private val directoryFilesCache = Collections.synchronizedMap(WeakHashMap<Path, FTPFile>())

    @Throws(IOException::class)
    private fun acquireClient(authority: Authority): FTPClient {
        while (true) {
            val client = acquireClientUnchecked(authority) ?: break
            if (!client.isConnected) {
                client.disconnect()
                continue
            }
            val isAlive = try {
                client.sendNoOp()
            } catch (e: IOException) {
                e.printStackTrace()
                false
            }
            if (!isAlive) {
                closeClient(client)
                continue
            }
            return client
        }
        return createClient(authority)
    }

    private fun acquireClientUnchecked(authority: Authority): FTPClient? =
        synchronized(clientPool) {
            val pooledClients = clientPool[authority] ?: return null
            pooledClients.removeLastOrNull().also {
                if (pooledClients.isEmpty()) {
                    clientPool -= authority
                }
            }
        }

    @Throws(IOException::class)
    private fun createClient(authority: Authority): FTPClient {
        val password = authenticator.getPassword(authority)
            ?: throw IOException("No password found for $authority")
        val socketFactory = PasvFallbackSocketFactory()
        val remoteAddress = AddressResolver.firstAddress(
            authority.host, me.zhanghai.android.files.settings.Settings.IP_MODE.valueCompat
        )
        return authority.protocol.createClient().apply {
            configure(FTPClientConfig(""))
            // This has to be set before connect().
            controlEncoding = authority.encoding
            listHiddenFiles = true
            // MoDuFiles: let the caller do the buffering (see FTP_TRANSFER_BUFFER_SIZE), so that
            // data is not copied through two stacked buffers per transfer.
            setBufferSize(0)
            // MoDuFiles change (modeled after MoDuFTP): fall back from PASV intranet addresses
            // to the control connection's peer address, and keep connections alive with TCP
            // keep-alive on every socket created by this factory.
            setSocketFactory(socketFactory)
            connect(remoteAddress, authority.port)
            socketFactory.controlPeerAddress = remoteAddress
            // MoDuFiles: small delayed packets stall bulk transfers, so disable Nagle.
            try {
                setTcpNoDelay(true)
            } catch (e: SocketException) {
                e.printStackTrace()
            }
            try {
                if (!FTPReply.isPositiveCompletion(replyCode)) {
                    throwNegativeReplyCodeException()
                }
                if (!login(authority.username, password)) {
                    throwNegativeReplyCodeException()
                }
            } catch (t: Throwable) {
                disconnect()
                throw t
            }
            // This has to be called after connect() despite being entirely local.
            if (authority.mode == Mode.PASSIVE) {
                enterLocalPassiveMode()
            }
            try {
                if (this is FTPSClient) {
                    // @see https://datatracker.ietf.org/doc/html/rfc4217#section-9
                    execPBSZ(0)
                    execPROT("P")
                }
                if (!setFileType(FTPClient.BINARY_FILE_TYPE)) {
                    throwNegativeReplyCodeException()
                }
            } catch (t: Throwable) {
                closeClient(this)
                throw t
            }
        }
    }

    private fun releaseClient(authority: Authority, client: FTPClient) {
        if (!client.isConnected) {
            client.disconnect()
            return
        }
        // FIXME: Disconnect clients based on time.
        if (false) {
            closeClient(client)
            return
        }
        synchronized(clientPool) {
            clientPool.getOrPut(authority) { mutableListOf() } += client
        }
        me.zhanghai.android.files.storage.ServerConnections.notifyChanged()
    }

    /**
     * Whether there is any pooled (idle but still connected) client for [authority], used by the
     * navigation drawer to show the connection state.
     */
    fun hasClient(authority: Authority): Boolean = synchronized(clientPool) {
        clientPool[authority]?.any { it.isConnected } == true
    }

    /** Disconnects and drops all pooled clients for [authority]. */
    fun disconnectAll(authority: Authority) {
        val pooledClients = synchronized(clientPool) { clientPool.remove(authority) }
        pooledClients?.forEach { client ->
            try {
                closeClient(client)
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
    }

    /**
     * MoDuFiles connection diagnostics (modeled after MoDuFTP): DNS, TCP, service banner,
     * authentication and directory access, with per-step timings.
     */
    fun diagnose(authority: Authority, password: String): String {
        val report = StringBuilder()
        val dnsStarted = System.currentTimeMillis()
        val addresses = try {
            AddressResolver.lookup(
                authority.host, me.zhanghai.android.files.settings.Settings.IP_MODE.valueCompat
            )
        } catch (e: Exception) {
            report.append("DNS 解析失败：").append(e.message ?: e.javaClass.simpleName)
            return report.toString()
        }
        report.appendLine(
            "DNS 解析：${addresses.joinToString("  ") { it.hostAddress }}" +
                "（${System.currentTimeMillis() - dnsStarted} ms）"
        )
        val address = addresses.first()
        val client = authority.protocol.createClient().apply {
            configure(FTPClientConfig(""))
            controlEncoding = authority.encoding
            listHiddenFiles = true
            setSocketFactory(PasvFallbackSocketFactory())
            connectTimeout = 8_000
            defaultTimeout = 15_000
        }
        val tcpStarted = System.currentTimeMillis()
        try {
            client.connect(address, authority.port)
        } catch (e: Exception) {
            report.appendLine("TCP 连接失败：${e.message ?: e.javaClass.simpleName}")
            return report.toString()
        }
        report.appendLine(
            "TCP 连接：${address.hostAddress}:${authority.port}" +
                "（${System.currentTimeMillis() - tcpStarted} ms）"
        )
        try {
            if (!FTPReply.isPositiveCompletion(client.replyCode)) {
                report.appendLine("服务标识：负面响应 ${client.replyCode}")
                client.disconnect()
                return report.toString()
            }
            report.appendLine("服务标识：${client.getSystemName() ?: "未知"}")
        } catch (e: Exception) {
            report.appendLine("服务标识获取失败：${e.message ?: e.javaClass.simpleName}")
        }
        val authStarted = System.currentTimeMillis()
        try {
            if (!client.login(authority.username, password)) {
                report.appendLine("认证失败：回复 ${client.replyCode}")
                client.disconnect()
                return report.toString()
            }
            report.appendLine("认证：成功（${System.currentTimeMillis() - authStarted} ms）")
        } catch (e: Exception) {
            report.appendLine("认证失败：${e.message ?: e.javaClass.simpleName}")
            runCatching { client.disconnect() }
            return report.toString()
        }
        val dirStarted = System.currentTimeMillis()
        try {
            if (authority.mode == Mode.PASSIVE) {
                client.enterLocalPassiveMode()
            }
            val names = client.listNames(".")
            report.appendLine(
                "目录访问：成功，${names?.size ?: 0} 项" +
                    "（${System.currentTimeMillis() - dirStarted} ms）"
            )
        } catch (e: Exception) {
            report.appendLine("目录访问失败：${e.message ?: e.javaClass.simpleName}")
        }
        runCatching { client.disconnect() }
        return report.toString()
    }

    private fun closeClient(client: FTPClient) {
        try {
            client.logout()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        client.disconnect()
    }

    private inline fun <R> useClient(authority: Authority, block: (FTPClient) -> R): R {
        val client = acquireClient(authority)
        try {
            return block(client)
        } finally {
            releaseClient(authority, client)
        }
    }

    @Throws(IOException::class)
    fun createDirectory(path: Path) {
        useClient(path.authority) { client ->
            if (!client.makeDirectory(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(IOException::class)
    fun createFile(path: Path) {
        storeFile(path).close()
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(IOException::class)
    fun delete(path: Path) {
        val file = listFile(path, true)
        delete(path, file.isDirectory)
    }

    @Throws(IOException::class)
    fun delete(path: Path, isDirectory: Boolean) {
        if (isDirectory) {
            deleteDirectory(path)
        } else {
            deleteFile(path)
        }
    }

    @Throws(IOException::class)
    fun deleteFile(path: Path) {
        useClient(path.authority) { client ->
            if (!client.deleteFile(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        directoryFilesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(IOException::class)
    fun deleteDirectory(path: Path) {
        useClient(path.authority) { client ->
            if (!client.removeDirectory(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        directoryFilesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(IOException::class)
    fun renameFile(source: Path, target: Path) {
        if (source.authority != target.authority) {
            throw IOException("Paths aren't on the same authority")
        }
        useClient(source.authority) { client ->
            if (!client.rename(source.remotePath, target.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        directoryFilesCache -= source
        directoryFilesCache -= target
        LocalWatchService.onEntryDeleted(source as Java8Path)
        LocalWatchService.onEntryCreated(target as Java8Path)
    }

    @Throws(IOException::class)
    fun retrieveFile(path: Path): InputStream {
        val authority = path.authority
        val client = acquireClient(authority)
        val inputStream = try {
            client.retrieveFileStream(path.remotePath) ?: client.throwNegativeReplyCodeException()
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        // MoDuFiles: read ahead in large blocks instead of one small socket read per 8 KiB.
        return BufferedInputStream(
            CompletePendingCommandInputStream(inputStream, authority, client),
            FTP_TRANSFER_BUFFER_SIZE
        )
    }

    /**
     * MoDuFiles: starts a ranged read (`REST` before `RETR`) for the pget-style parallel download
     * in [me.zhanghai.android.files.provider.common.ParallelRangeDownload].
     *
     * The segment runs over its own control connection from the pool, which is what makes several
     * segments able to fill the pipe at the same time.
     */
    @Throws(IOException::class)
    fun retrieveFileRange(path: Path, offset: Long, length: Long): InputStream {
        val authority = path.authority
        val client = acquireClient(authority)
        val inputStream = try {
            if (offset > 0L) {
                // restart() clears this again while sending REST, so a pooled client can never
                // replay an old restart point.
                client.setRestartOffset(offset)
            }
            client.retrieveFileStream(path.remotePath)
                ?: throw IOException("RETR failed: ${client.replyString}")
        } catch (t: Throwable) {
            try {
                client.setRestartOffset(0L)
            } catch (e: IOException) {
                e.printStackTrace()
            }
            closeClient(client)
            throw t
        }
        return RangedInputStream(
            BufferedInputStream(inputStream, FTP_TRANSFER_BUFFER_SIZE), authority, client, length
        )
    }

    @Throws(IOException::class)
    fun listDirectory(path: Path): List<Path> {
        useClient(path.authority) { client ->
            val files = client.mlistDirCompat(path.remotePath)
                ?: client.throwNegativeReplyCodeException()
            return files.mapNotNull { file ->
                if (file.name == "." || file.name == "..") {
                    return@mapNotNull null
                }
                path.resolve(file.name).also { directoryFilesCache[it] = file }
            }
        }
    }

    @Throws(IOException::class)
    fun listFileOrNull(path: Path, noFollowLinks: Boolean): FTPFile? =
        try {
            listFile(path, noFollowLinks)
        } catch (e: NegativeReplyCodeException) {
            null
        }

    @Throws(IOException::class)
    fun listFile(path: Path, noFollowLinks: Boolean): FTPFile {
        val file = listFileNoFollowLinks(path, noFollowLinks)
        if (!file.isSymbolicLink || noFollowLinks) {
            return file
        }
        val targetString = file.link ?: throw IOException("FTPFile.getLink() returned null: $file")
        val target = path.resolve(targetString)
        return listFileNoFollowLinks(target, false)
    }

    @Throws(IOException::class)
    private fun listFileNoFollowLinks(path: Path, preserveCacheForSymbolicLink: Boolean): FTPFile {
        synchronized(directoryFilesCache) {
            directoryFilesCache[path]?.let {
                if (!(it.isSymbolicLink && preserveCacheForSymbolicLink)) {
                    directoryFilesCache -= path
                }
                return it
            }
        }
        useClient(path.authority) { client ->
            return client.mlistFileCompat(path.remotePath)
                ?: client.throwNegativeReplyCodeException()
        }
    }

    @Throws(IOException::class)
    fun openByteChannel(path: Path, isAppend: Boolean): SeekableByteChannel {
        val authority = path.authority
        val client = acquireClient(authority)
        if (!client.hasFeature(FTPCmd.REST)) {
            throw IOException("Missing feature ${FTPCmd.REST.command}")
        }
        return NotifyEntryModifiedSeekableByteChannel(
            FileByteChannel(
                client, { releaseClient(authority, client) }, path.remotePath, isAppend
            ), path as Java8Path
        )
    }

    @Throws(IOException::class)
    fun setLastModifiedTime(path: Path, lastModifiedTime: Instant) {
        val lastModifiedTimeString = TIMESTAMP_FORMATTER.format(lastModifiedTime)
        useClient(path.authority) { client ->
            if (!client.setModificationTimeCompat(path.remotePath, lastModifiedTimeString)) {
                client.throwNegativeReplyCodeException()
            }
        }
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(IOException::class)
    fun storeFile(path: Path): OutputStream =
        storeFile(path, append = false)

    /**
     * Streams [path] through a single data connection. MoDuFiles: [append] resumes an interrupted
     * upload instead of restarting it, and both directions are buffered so that a copy loop feeds
     * the socket in large blocks.
     */
    @Throws(IOException::class)
    fun storeFile(path: Path, append: Boolean): OutputStream {
        val authority = path.authority
        val client = acquireClient(authority)
        val stream = try {
            val dataStream = if (append) {
                client.appendFileStream(path.remotePath)
            } else {
                client.storeFileStream(path.remotePath)
            }
            dataStream ?: client.throwNegativeReplyCodeException()
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        return BufferedOutputStream(
            NotifyEntryModifiedOutputStream(
                CompletePendingCommandOutputStream(stream, authority, client), path as Java8Path
            ),
            FTP_TRANSFER_BUFFER_SIZE
        )
    }

    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
    }

    private class CompletePendingCommandInputStream(
        inputStream: InputStream,
        private val authority: Authority,
        private val client: FTPClient
    ) : DelegateInputStream(inputStream) {
        @Throws(IOException::class)
        override fun close() {
            try {
                super.close()
                if (!client.completePendingCommand()) {
                    // We may close the input stream before the file is fully read (may happen when
                    // decoding images) and it will result in an error reported here, but that's
                    // totally fine.
                    client.createNegativeReplyCodeException().printStackTrace()
                }
            } finally {
                releaseClient(authority, client)
            }
        }
    }

    /**
     * MoDuFiles: finishes a ranged read. A segment that arrived completely is wrapped up with
     * `QUIT`-free command completion and its control connection goes back to the pool; anything
     * shorter means the connection state is unknown, so it is aborted and discarded instead.
     */
    private class RangedInputStream(
        inputStream: InputStream,
        private val authority: Authority,
        private val client: FTPClient,
        private val length: Long
    ) : DelegateInputStream(inputStream) {
        private var readTotal: Long = 0L
        private var closed: Boolean = false

        @Throws(IOException::class)
        override fun read(): Int = super.read().also { if (it >= 0) {
            ++readTotal
        } }

        @Throws(IOException::class)
        override fun read(buffer: ByteArray, off: Int, len: Int): Int =
            super.read(buffer, off, len).also { if (it > 0) {
                readTotal += it.toLong()
            } }

        @Throws(IOException::class)
        override fun close() {
            // Closing twice would hand the same control connection back to the pool twice.
            synchronized(this) {
                if (closed) {
                    return
                }
                closed = true
            }
            try {
                super.close()
            } catch (e: IOException) {
                e.printStackTrace()
            }
            var pooled = false
            try {
                if (readTotal >= length && client.completePendingCommand()) {
                    releaseClient(authority, client)
                    pooled = true
                }
            } catch (e: IOException) {
                e.printStackTrace()
            }
            if (!pooled) {
                try {
                    client.abort()
                } catch (e: IOException) {
                    e.printStackTrace()
                }
                closeClient(client)
            }
        }
    }

    private class CompletePendingCommandOutputStream(
        outputStream: OutputStream,
        private val authority: Authority,
        private val client: FTPClient
    ) : DelegateOutputStream(outputStream) {
        @Throws(IOException::class)
        override fun close() {
            try {
                super.close()
                if (!client.completePendingCommand()) {
                    client.throwNegativeReplyCodeException()
                }
            } finally {
                releaseClient(authority, client)
            }
        }
    }
}
