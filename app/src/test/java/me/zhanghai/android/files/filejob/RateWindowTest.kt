/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MoDuFiles: the transfer banner shows speed and an ETA derived from this window, so two properties
 * matter: it must not answer during the warm-up (an ETA computed from the first burst is
 * meaningless), and it must reflect a real rate once samples span the window.
 */
class RateWindowTest {
    @Test
    fun speedIsZeroWhileWarmingUp() {
        val window = RateWindow()
        window.push(0L, 0L)
        window.push(100L, 1_000_000L)
        assertEquals(0L, window.blendedSpeed(200L))
    }

    @Test
    fun speedReflectsTheBytesPerSecondAfterWarmUp() {
        val window = RateWindow()
        window.push(0L, 0L)
        // 4 MiB in the first second, then a steady 2 MiB/s.
        window.push(1000L, 4L * 1024 * 1024)
        window.push(2000L, 6L * 1024 * 1024)
        window.push(3000L, 8L * 1024 * 1024)
        val speed = window.blendedSpeed(3000L)
        assertTrue("expected a rate near 2 MiB/s, got $speed", speed in 1_000_000L..4_000_000L)
    }

    @Test
    fun atEndReportsTheAverageEvenBeforeWarmUp() {
        val window = RateWindow()
        window.push(0L, 0L)
        window.push(500L, 1_000_000L)
        assertTrue(window.blendedSpeed(500L, atEnd = true) > 0L)
    }

    @Test
    fun pauseDiscardsTheSamplesSoTheRateStartsOver() {
        val window = RateWindow()
        window.push(0L, 0L)
        window.push(500L, 1_000_000L)
        window.pause()
        assertEquals(0L, window.blendedSpeed(600L, atEnd = true))
    }

    @Test
    fun denseSamplesInsideTheMinimumGapAreIgnored() {
        val window = RateWindow()
        window.push(0L, 0L)
        window.push(1L, 999L)
        window.push(2L, 999_999L)
        // Only the first sample survived, so nothing can be measured yet.
        assertEquals(0L, window.blendedSpeed(2L))
    }
}
