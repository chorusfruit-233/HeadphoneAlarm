package com.headphonealarm.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaVolumeOverrideTest {
    private fun MediaVolumeOverride.restore(current: Int?, route: Int?): Int? {
        var restored: Int? = null
        restoreIfOwned({ route }, { current }) { restored = it }
        return restored
    }

    @Test fun successfulIncreaseRestoresOriginalOnlyOnSameRoute() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 10, route = 2)
        assertEquals(4, override.restore(current = 10, route = 2))
        override.restoreIfOwned(
            currentRoute = { error("No active boost") },
            readVolume = { error("No active boost") },
            restore = { error("Restored twice") }
        )
    }

    @Test fun failedOrClampedIncreaseDoesNotOverwriteVolume() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 4, route = 2)
        assertNull(override.restore(current = 4, route = 2))
        override.recordIncrease(before = 4, after = 7, route = 2)
        assertEquals(4, override.restore(current = 7, route = 2))
    }

    @Test fun manualVolumeChangeCancelsRestoration() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 10, route = 2)
        assertNull(override.restore(current = 6, route = 2))
    }

    @Test fun volumeBoostAfterManualChangeTracksNewOriginal() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 10, route = 2)
        override.recordIncrease(before = 6, after = 10, route = 2)
        assertEquals(6, override.restore(current = 10, route = 2))
    }

    @Test fun repeatedBoostRetainsFirstOriginal() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 7, route = 2)
        override.observe(current = 7, route = 2)
        override.recordIncrease(before = 7, after = 10, route = 2)
        assertEquals(4, override.restore(current = 10, route = 2))
    }

    @Test fun routeSwitchCancelsRestorationBeforeReadingVolume() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 10, route = 2)
        override.restoreIfOwned(
            currentRoute = { 3 },
            readVolume = { error("Read from a different output") },
            restore = { error("Wrote to a different output") }
        )
        assertNull(override.restore(current = 10, route = 2))
        override.recordIncrease(before = 3, after = 10, route = 3)
        assertEquals(3, override.restore(current = 10, route = 3))
    }

    @Test fun disconnectDuringReadCancelsRestoration() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 4, after = 10, route = 2)
        var route: Int? = 2
        override.restoreIfOwned(
            currentRoute = { route },
            readVolume = {
                route = null
                10
            },
            restore = { error("Output disconnected before the write") }
        )
        assertNull(override.restore(current = 10, route = 2))
    }

    @Test fun systemVolumeReductionDiscardsEarlierBoostEvenIfLevelReturns() {
        val override = MediaVolumeOverride()
        override.recordIncrease(before = 3, after = 8, route = 2)
        override.recordIncrease(before = 8, after = 5, route = 2)
        assertNull(override.restore(current = 8, route = 2))
    }
}
