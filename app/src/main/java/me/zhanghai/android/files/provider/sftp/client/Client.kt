/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.util.AddressResolver
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.closeSafe
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.keepalive.KeepAliveProvider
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
import java.io.OutputStream
import java.io.InputStream
import java.util.Collections
import java.util.WeakHashMap
import java8.nio.file.Path as Java8Path

object Client {
    @Volatile
    lateinit var authenticator: Authenticator

    private val clients = mutableMapOf<Authority, SFTPClient>()


    /** MoDuFiles: temporary file used by the throughput probe in [diagnose]. */
    private const val PROBE_FILE_NAME = ".modufiles-throughput-probe.tmp"

    /** MoDuFiles: how long the throughput probe may run. */
    private const val PROBE_MILLIS = 3000L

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



    /**
     * MoDuFiles: opens a remote file for a sequential read with several packets in flight on this
     * one connection (see [ReadAheadInputStream]).
     */
    @Throws(ClientException::class)
    fun openFileInputStream(path: Path): InputStream {
        val file = open(path, enumSetOf(OpenMode.READ), FileAttributes.EMPTY)
        return try {
            val stream = ReadAheadInputStream(file)
            stream.size = try {
                file.length()
            } catch (e: IOException) {
                Long.MAX_VALUE
            }
            stream
        } catch (e: IOException) {
            file.closeSafe()
            throw ClientException(e)
        }
    }

    /**
     * MoDuFiles: opens a remote file for a sequential write with several packets in flight on this
     * one connection (see [PipelinedOutputStream]).
     */
    @Throws(ClientException::class)
    fun openFileOutputStream(path: Path, flags: Set<OpenMode>): OutputStream =
        try {
            val stream = PipelinedOutputStream(open(path, flags, FileAttributes.EMPTY))
            // The byte channel path reports modifications through NotifyEntryModifiedSeekableByteChannel;
            // do the equivalent here so an open directory still refreshes after a write.
            object : DelegateOutputStream(stream) {
                @Throws(IOException::class)
                override fun close() {
                    try {
                        super.close()
                    } finally {
                        LocalWatchService.onEntryModified(path as Java8Path)
                    }
                }
            }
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
                report.appendLine(probeWriteThroughput(sftp))
            }
        } catch (e: Exception) {
            report.appendLine("目录访问失败：${e.message ?: e.javaClass.simpleName}")
        }
        runCatching { sshClient.disconnect() }
        return report.toString()
    }

    /**
     * MoDuFiles: measures how fast this connection actually carries data, by writing a temporary
     * file for up to a few seconds through the same code path a transfer uses. That separates
     * "the network is slow" from "the transfer layer is slow" without needing another tool, and it
     * is only ever run from the diagnostics entry point the user picks.
     */
    private fun probeWriteThroughput(sftp: SFTPClient): String {
        val name = PROBE_FILE_NAME
        var file: RemoteFile? = null
        var sent = 0L
        val started = System.currentTimeMillis()
        return try {
            file = sftp.open(name, enumSetOf(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC))
            val chunk = ByteArray(SFTP_PACKET_DATA_LIMIT)
            while (System.currentTimeMillis() - started < PROBE_MILLIS) {
                file.write(sent, chunk, 0, chunk.size)
                sent += chunk.size
            }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            val mibPerSecond = sent * 1000 / elapsed / 1024 / 1024
            "写入吞吐：约 ${mibPerSecond} MB/s（${sent / 1024} KiB / ${elapsed} ms，走应用同一通道）"
        } catch (e: Exception) {
            failed = e.message ?: e.javaClass.simpleName
            "写入吞吐：未能测量（$failed）"
        } finally {
            try {
                file?.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }
            try {
                sftp.rm(name)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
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
        val client = synchronized(clients) { clients.remove(authority) }
        client?.closeSafe()
    }




    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
    }
}
