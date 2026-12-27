/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Unified domain resolution entry, preferring IPv4.
 *
 * Android's address sorting follows RFC 6724 and prefers IPv6. In scenarios such as "only A
 * records exist", "IPv6 has an address but the route is unreachable" or "the server only listens
 * on IPv4", using the system order directly may fail to connect or take a very long first
 * connection timeout. Here we reorder the resolved addresses with IPv4 first (IPv6 as fallback).
 *
 * Modeled after MoDuFTP's AddressResolver.
 */
object AddressResolver {

    private const val CACHE_TTL_MS = 60_000L

    private data class CacheEntry(val addresses: List<InetAddress>, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    /** Resolves [host] and returns its addresses ordered with IPv4 first (IPv6 as fallback). */
    fun lookup(host: String, forceRefresh: Boolean = false): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cleanHost = normalize(host)
        val cached = if (forceRefresh) {
            null
        } else {
            cache[cleanHost]?.takeIf { it.expiresAt > now }
        }
        val addresses = cached?.addresses ?: run {
            val all = InetAddress.getAllByName(cleanHost).toList()
            if (all.isNotEmpty()) {
                cache[cleanHost] = CacheEntry(all, now + CACHE_TTL_MS)
            }
            all
        }
        val ordered = order(addresses)
        if (ordered.isEmpty() && addresses.isNotEmpty()) {
            throw UnknownHostException("No usable address for $cleanHost")
        }
        return ordered
    }

    /** Orders addresses with IPv4 first, keeping IPv6 addresses as fallback. */
    fun order(addresses: List<InetAddress>): List<InetAddress> =
        addresses.filterIsInstance<Inet4Address>() +
            addresses.filterIsInstance<Inet6Address>()

    /** Resolves [host] and returns the first address, preferring IPv4. */
    fun firstAddress(host: String): InetAddress = lookup(host).first()

    fun clearCache() {
        cache.clear()
    }

    private fun normalize(host: String): String {
        val trimmed = host.trim()
        return if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
    }
}
