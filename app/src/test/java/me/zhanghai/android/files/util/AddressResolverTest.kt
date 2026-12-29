/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MoDuFiles: address ordering is the one part of the connection setup that the app decides on its
 * own, and a wrong order shows up as slow or failed first connections. Literal addresses are used so
 * that the test needs no DNS and no network.
 */
class AddressResolverTest {
    private val v4a: InetAddress = InetAddress.getByName("192.0.2.1")
    private val v6a: InetAddress = InetAddress.getByName("2001:db8::1")
    private val v4b: InetAddress = InetAddress.getByName("192.0.2.2")
    private val v6b: InetAddress = InetAddress.getByName("2001:db8::2")

    @Test
    fun addressesParseIntoTheExpectedFamilies() {
        assertTrue(v4a is Inet4Address)
        assertTrue(v6a is Inet6Address)
    }

    @Test
    fun ipv4FirstPutsEveryV4BeforeV6AndKeepsRelativeOrder() {
        val ordered = AddressResolver.order(listOf(v6a, v4a, v6b, v4b), IpMode.IPV4_FIRST)
        assertEquals(listOf(v4a, v4b, v6a, v6b), ordered)
    }

    @Test
    fun ipv4OnlyDropsV6() {
        assertEquals(listOf(v4a, v4b), AddressResolver.order(
            listOf(v6a, v4a, v6b, v4b), IpMode.IPV4_ONLY
        ))
    }

    @Test
    fun ipv6OnlyDropsV4() {
        assertEquals(listOf(v6a, v6b), AddressResolver.order(
            listOf(v6a, v4a, v6b, v4b), IpMode.IPV6_ONLY
        ))
    }

    @Test
    fun autoKeepsTheGivenOrder() {
        val given = listOf(v6a, v4a, v6b, v4b)
        assertEquals(given, AddressResolver.order(given, IpMode.AUTO))
    }

    @Test
    fun ipv4FirstWithOnlyOneFamilyIsAFaithfulPassthrough() {
        assertEquals(listOf(v4a, v4b), AddressResolver.order(
            listOf(v4a, v4b), IpMode.IPV4_FIRST
        ))
        assertEquals(listOf(v6a), AddressResolver.order(listOf(v6a), IpMode.IPV4_FIRST))
    }
}
