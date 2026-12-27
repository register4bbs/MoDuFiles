/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Socket factory with FTP PASV intranet-address fallback (modeled after MoDuFTP): when the
 * server replies to PASV with a private/intranet address that is not reachable from the client,
 * the data connection is made to the control connection's peer address instead.
 *
 * All sockets created through this factory (the control connection and the data connections)
 * also get TCP keep-alive enabled, acting as a connection keep-alive for pooled FTP clients.
 */
internal class PasvFallbackSocketFactory : SocketFactory() {

    /** Set to the control connection's peer address after the control socket is established. */
    @Volatile
    var controlPeerAddress: InetAddress? = null

    private fun create(address: InetAddress, port: Int): Socket {
        val peer = controlPeerAddress
        val target = if (peer != null && address != peer && isIntranetAddress(address)) {
            peer
        } else {
            address
        }
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.keepAlive = true
        socket.connect(InetSocketAddress(target, port), CONNECT_TIMEOUT_MILLIS)
        return socket
    }

    override fun createSocket(): Socket = Socket()

    override fun createSocket(host: String, port: Int): Socket =
        create(InetAddress.getByName(host), port)

    override fun createSocket(host: InetAddress, port: Int): Socket = create(host, port)

    override fun createSocket(
        host: String,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket = create(InetAddress.getByName(host), port)

    override fun createSocket(
        host: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket = create(host, port)

    companion object {
        private const val CONNECT_TIMEOUT_MILLIS = 10_000

        /** Matches MoDuFTP's private-address check: loopback, link-local and site-local ranges. */
        fun isIntranetAddress(address: InetAddress): Boolean =
            address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress
    }
}
