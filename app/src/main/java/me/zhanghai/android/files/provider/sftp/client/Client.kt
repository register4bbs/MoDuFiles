/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.util.AddressResolver
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.closeSafe
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.keepalive.KeepAliveProvider
import me.zhanghai.android.files.provider.common.DelegateInputStream
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import java.io.BufferedInputStream
import net.schmizz.sshj.sftp.RemoteFileAccessor
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import me.zhanghai.android.files.util.enumSetOf
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.WeakHashMap
import java8.nio.file.Path as Java8Path

object Client {
    @Volatile
    lateinit var authenticator: Authenticator

    private val clients = mutableMapOf<Authority, SFTPClient>()

    /**
     * MoDuFiles: the SSH connection behind each pooled SFTP client, so that a parallel download can
     * open an extra channel on the same connection instead of a second TCP connection (the way
     * FileZilla multiplexes its sftp clients). Guarded by `clients`.
     */
    private val sshClients = mutableMapOf<Authority, SSHClient>()

    private val directoryFileAttributesCache =
        Collections.synchronizedMap(WeakHashMap<Path, FileAttributes>())

    @Throws(ClientException::class)
    fun access(path: Path, flags: Set<OpenMode>) {
        val file = open(path, flags, FileAttributes.EMPTY)
        try {
            file.close()
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun lstat(path: Path): FileAttributes {
        val client = getClient(path.authority)
        synchronized(directoryFileAttributesCache) {
            directoryFileAttributesCache[path]?.let {
                return it.also { directoryFileAttributesCache -= path }
            }
        }
        return try {
            client.lstat(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun mkdir(path: Path, attributes: FileAttributes) {
        val client = getClient(path.authority)
        try {
            client.sftpEngine.makeDir(path.remotePath, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(ClientException::class)
    private fun open(path: Path, flags: Set<OpenMode>, attributes: FileAttributes): RemoteFile {
        val client = getClient(path.authority)
        return try {
            client.open(path.remotePath, flags, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun openByteChannel(
        path: Path,
        flags: Set<OpenMode>,
        attributes: FileAttributes
    ): SeekableByteChannel {
        val file = open(path, flags, attributes)
        return NotifyEntryModifiedSeekableByteChannel(
            FileByteChannel(file, flags.contains(OpenMode.APPEND)), path as Java8Path
        )
    }

    /** MoDuFiles: opens a remote file for a pipelined sequential read (see [ReadAheadInputStream]). */
    @Throws(ClientException::class)
    fun openFileInputStream(path: Path): InputStream {
        val file = open(path, enumSetOf(OpenMode.READ), FileAttributes.EMPTY)
        return try {
            ReadAheadInputStream(file)
        } catch (e: IOException) {
            file.closeSafe()
            throw ClientException(e)
        }
    }

    /** MoDuFiles: opens a remote file for a pipelined sequential write (see [PipelinedOutputStream]). */
    @Throws(ClientException::class)
    fun openFileOutputStream(
        path: Path,
        flags: Set<OpenMode>,
        startingOffset: Long
    ): OutputStream = try {
        PipelinedOutputStream(open(path, flags, FileAttributes.EMPTY), startingOffset)
    } catch (e: IOException) {
        throw ClientException(e)
    }

    @Throws(ClientException::class)
    fun readlink(path: Path): String {
        val client = getClient(path.authority)
        return try {
            client.readlink(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun realpath(path: Path): Path {
        val client = getClient(path.authority)
        val realPath = try {
            client.canonicalize(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        return path.resolve(realPath)
    }

    @Throws(ClientException::class)
    fun remove(path: Path) {
        val attributes = lstat(path)
        val isDirectory = attributes.type == FileMode.Type.DIRECTORY
        if (isDirectory) {
            rmdir(path)
        } else {
            unlink(path)
        }
    }

    // Note that unlike POSIX rename(), this won't overwrite an existing file.
    @Throws(ClientException::class)
    fun rename(path: Path, newPath: Path) {
        if (newPath.authority != path.authority) {
            throw ClientException(
                SFTPException(Response.StatusCode.FAILURE, "Paths aren't on the same authority")
            )
        }
        val client = getClient(path.authority)
        try {
            client.rename(path.remotePath, newPath.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        directoryFileAttributesCache -= newPath
        LocalWatchService.onEntryDeleted(path as Java8Path)
        LocalWatchService.onEntryCreated(newPath as Java8Path)
    }

    @Throws(ClientException::class)
    fun rmdir(path: Path) {
        val client = getClient(path.authority)
        try {
            client.rmdir(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(ClientException::class)
    fun scandir(path: Path): List<Path> {
        val client = getClient(path.authority)
        val files = try {
            client.ls(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        return files.map { file ->
            // The attributes here are from lstat().
            // https://github.com/openssh/openssh-portable/blob/71241fc05db4bbb11bb29340b44b92e2575373d8/sftp-server.c#L1110
            path.resolve(file.name).also { directoryFileAttributesCache[it] = file.attributes }
        }
    }

    @Throws(ClientException::class)
    fun setstat(path: Path, attributes: FileAttributes) {
        val client = getClient(path.authority)
        try {
            client.setattr(path.remotePath, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(ClientException::class)
    fun stat(path: Path): FileAttributes {
        val client = getClient(path.authority)
        synchronized(directoryFileAttributesCache) {
            directoryFileAttributesCache[path]?.let {
                if (it.type != FileMode.Type.SYMLINK) {
                    return it.also { directoryFileAttributesCache -= path }
                }
            }
        }
        return try {
            client.stat(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun symlink(link: Path, target: String) {
        val client = getClient(link.authority)
        try {
            client.symlink(link.remotePath, target)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        LocalWatchService.onEntryCreated(link as Java8Path)
    }

    @Throws(ClientException::class)
    fun unlink(path: Path) {
        val client = getClient(path.authority)
        try {
            client.rm(path.remotePath)
        } catch (e: IOException) {
            throw ClientException(e)
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(ClientException::class)
    private fun getClient(authority: Authority): SFTPClient {
        synchronized(clients) {
            var client = clients[authority]
            if (client != null) {
                if (client.sftpEngine.subsystem.isOpen) {
                    return client
                } else {
                    client.closeSafe()
                    clients -= authority
                    sshClients.remove(authority)?.closeSafe()
                }
            }
            val authentication = authenticator.getAuthentication(authority)
                ?: throw ClientException("No authentication found for $authority")
            val sshClient = SSHClient(DefaultConfig().apply {
                // MoDuFiles change (modeled after MoDuFTP's session keep-alive): send transport
                // level keep-alive heartbeats so idle pooled connections are not dropped by
                // NATs or servers while the app is running.
                keepAliveProvider = KeepAliveProvider.KEEP_ALIVE
            }).apply {
                addHostKeyVerifier(TofuHostKeyVerifier(authority.host, authority.port))
            }
            try {
                // Address family preference is configurable (MoDuFTP-style IP mode).
                sshClient.connect(
                    AddressResolver.firstAddress(
                        authority.host,
                        me.zhanghai.android.files.settings.Settings.IP_MODE.valueCompat
                    ),
                    authority.port
                )
            } catch (e: IOException) {
                sshClient.closeSafe()
                throw ClientException(e)
            }
            sshClient.connection.keepAlive.keepAliveInterval = 60
            try {
                sshClient.auth(authority.username, authentication.toAuthMethod())
            } catch (e: UserAuthException) {
                sshClient.closeSafe()
                throw ClientException(e)
            } catch (e: TransportException) {
                sshClient.closeSafe()
                throw ClientException(e)
            }
            client = sshClient.newSFTPClient()
            clients[authority] = client
            sshClients[authority] = sshClient
            me.zhanghai.android.files.storage.ServerConnections.notifyChanged()
            return client
        }
    }

    /**
     * MoDuFiles connection diagnostics (modeled after MoDuFTP): DNS, TCP/SSH, authentication
     * and directory access, with per-step timings.
     */
    fun diagnose(authority: Authority, authentication: Authentication): String {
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
        val sshClient = SSHClient(DefaultConfig().apply {
            keepAliveProvider = KeepAliveProvider.KEEP_ALIVE
        }).apply {
            addHostKeyVerifier(TofuHostKeyVerifier(authority.host, authority.port))
        }
        val tcpStarted = System.currentTimeMillis()
        try {
            sshClient.connect(address, authority.port)
        } catch (e: Exception) {
            report.appendLine("TCP/SSH 连接失败：${e.message ?: e.javaClass.simpleName}")
            return report.toString()
        }
        report.appendLine(
            "TCP/SSH 连接：${address.hostAddress}:${authority.port}" +
                "（${System.currentTimeMillis() - tcpStarted} ms）"
        )
        val authStarted = System.currentTimeMillis()
        try {
            sshClient.auth(authority.username, authentication.toAuthMethod())
        } catch (e: Exception) {
            report.appendLine("认证失败：${e.message ?: e.javaClass.simpleName}")
            runCatching { sshClient.disconnect() }
            return report.toString()
        }
        report.appendLine("认证：成功（${System.currentTimeMillis() - authStarted} ms）")
        val dirStarted = System.currentTimeMillis()
        try {
            sshClient.newSFTPClient().use { sftp ->
                sftp.stat(".")
                report.appendLine(
                    "目录访问：成功（${System.currentTimeMillis() - dirStarted} ms）"
                )
            }
        } catch (e: Exception) {
            report.appendLine("目录访问失败：${e.message ?: e.javaClass.simpleName}")
        }
        runCatching { sshClient.disconnect() }
        return report.toString()
    }

    /**
     * Whether there is a live client for [authority], used by the navigation drawer to show the
     * connection state.
     */
    fun hasClient(authority: Authority): Boolean = synchronized(clients) {
        clients[authority]?.sftpEngine?.subsystem?.isOpen == true
    }

    /** Disconnects and drops the client for [authority]. */
    fun disconnectAll(authority: Authority) {
        val client = synchronized(clients) {
            sshClients.remove(authority)?.closeSafe()
            clients.remove(authority)
        }
        client?.closeSafe()
    }

    /**
     * MoDuFiles: opens a ranged read for the pget-style parallel download
     * ([me.zhanghai.android.files.provider.common.ParallelRangeDownload]) over an extra channel of
     * the existing SSH connection, limited to [length] bytes after [offset].
     */
    @Throws(ClientException::class)
    fun openRangeInputStream(path: Path, offset: Long, length: Long): InputStream {
        val client = openExtraClient(path.authority)
        var file: RemoteFile? = null
        return try {
            file = client.open(path.remotePath, enumSetOf(OpenMode.READ))
            val stream = RangeInputStream(file, offset, length)
            val openedFile = file
            file = null
            object : DelegateInputStream(stream) {
                @Throws(IOException::class)
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        openedFile.closeSafe()
                        client.closeSafe()
                    }
                }
            }
        } catch (e: IOException) {
            file?.closeSafe()
            client.closeSafe()
            throw ClientException(e)
        }
    }

    /**
     * MoDuFiles: opens the tail of a parallel upload. Every segment writes its own range over an
     * extra channel of the same SSH connection; `SSH_FXP_WRITE` carries an offset, so no server has
     * to be trusted with a restart-before-store handshake the way FTP does.
     */
    @Throws(ClientException::class)
    fun openRangeOutputStream(path: Path, offset: Long, length: Long): OutputStream {
        val client = openExtraClient(path.authority)
        var file: RemoteFile? = null
        return try {
            file = client.open(path.remotePath, enumSetOf(OpenMode.WRITE, OpenMode.CREAT))
            val stream = PipelinedOutputStream(file, offset, verifySize = false)
            val openedFile = file
            file = null
            object : DelegateOutputStream(stream) {
                @Throws(IOException::class)
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        openedFile.closeSafe()
                        client.closeSafe()
                    }
                }
            }
        } catch (e: IOException) {
            file?.closeSafe()
            client.closeSafe()
            throw ClientException(e)
        }
    }

    /** MoDuFiles: an extra SFTP channel on the pooled SSH connection, for parallel segments. */
    @Throws(ClientException::class)
    private fun openExtraClient(authority: Authority): SFTPClient {
        getClient(authority)
        val sshClient = synchronized(clients) { sshClients[authority] }
            ?: throw ClientException("No SSH connection for $authority")
        return try {
            sshClient.newSFTPClient()
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
    }
}
