package com.headphonealarm.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadphoneRouteTest {
    private val connectedHeadphones = setOf("wired", "bluetooth")

    @Test fun mixedRouteStaysSilentRegardlessOfDeviceOrder() {
        assertFalse(allRoutesConnected(listOf("wired", "speaker"), connectedHeadphones::contains))
        assertFalse(allRoutesConnected(listOf("speaker", "wired"), connectedHeadphones::contains))
    }

    @Test fun missingAndStaleRoutesStaySilent() {
        assertFalse(allRoutesConnected(emptyList(), connectedHeadphones::contains))
        assertFalse(allRoutesConnected(listOf("wired", "disconnected"), connectedHeadphones::contains))
    }

    @Test fun connectedHeadphoneRoutesPermitPlayback() {
        assertTrue(allRoutesConnected(listOf("wired"), connectedHeadphones::contains))
        assertTrue(allRoutesConnected(listOf("bluetooth", "wired"), connectedHeadphones::contains))
    }
}
