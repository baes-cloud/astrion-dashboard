package com.custom.astrion.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BeaconWatchdogTest {

    private val dog = BeaconWatchdog(healAfterMs = 180_000, minIntervalMs = 1_800_000)

    @Test
    fun healsOnlyAfterTheBeaconStaysUnheard() {
        assertFalse(dog.check(0, eligible = true, watchState = "unknown"))
        assertFalse(dog.check(179_000, eligible = true, watchState = "unknown"))
        assertTrue(dog.check(180_000, eligible = true, watchState = "unknown"))
    }

    @Test
    fun anyHeardReadingRestartsTheWait() {
        dog.check(0, true, "unknown")
        dog.check(100_000, true, "Club")
        assertFalse(dog.check(200_000, true, "not_home"))
        assertTrue(dog.check(380_000, true, "not_home"))
    }

    @Test
    fun ineligibleOrUnavailableNeverHeals() {
        dog.check(0, eligible = false, watchState = "unknown")
        assertFalse(dog.check(500_000, eligible = false, watchState = "unknown"))
        dog.check(600_000, true, "unavailable")
        assertFalse(dog.check(900_000, true, "unavailable"))
        assertFalse(dog.check(1_000_000, true, null))
    }

    @Test
    fun healsAreRateLimited() {
        dog.check(0, true, "unknown")
        assertTrue(dog.check(180_000, true, "unknown"))
        assertFalse(dog.check(400_000, true, "unknown"))
        assertFalse(dog.check(1_900_000, true, "unknown"))
        assertTrue(dog.check(1_980_000, true, "unknown"))
    }

    @Test
    fun retryDelayDoublesAndCaps() {
        assertEquals(30_000L, BleBeacon.retryDelayMs(1))
        assertEquals(60_000L, BleBeacon.retryDelayMs(2))
        assertEquals(480_000L, BleBeacon.retryDelayMs(5))
        assertEquals(600_000L, BleBeacon.retryDelayMs(6))
        assertEquals(600_000L, BleBeacon.retryDelayMs(40))
    }
}
