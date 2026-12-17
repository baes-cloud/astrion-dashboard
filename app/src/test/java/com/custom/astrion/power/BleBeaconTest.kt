package com.custom.astrion.power

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class BleBeaconTest {

    @Test
    fun buildIBeaconPayloadMatchesAppleSpec() {
        val payload = BleBeacon.buildIBeaconPayload(
            uuidStr = "a5710400-b001-4a57-b001-000000000001",
            major = 141,
            minor = 1,
            txPowerAt1m = -59,
        )
        assertEquals(23, payload.size)
        // Apple iBeacon header: type 0x02, length 0x15
        assertEquals(0x02.toByte(), payload[0])
        assertEquals(0x15.toByte(), payload[1])
        // UUID bytes (a5 71 04 00 b0 01 4a 57 b0 01 00 00 00 00 00 01)
        val expectedUuid = byteArrayOf(
            0xa5.toByte(), 0x71, 0x04, 0x00,
            0xb0.toByte(), 0x01,
            0x4a, 0x57,
            0xb0.toByte(), 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x01,
        )
        assertArrayEquals(expectedUuid, payload.copyOfRange(2, 18))
        // Major 141 = 0x008D big-endian
        assertEquals(0x00.toByte(), payload[18])
        assertEquals(0x8D.toByte(), payload[19])
        // Minor 1 = 0x0001 big-endian
        assertEquals(0x00.toByte(), payload[20])
        assertEquals(0x01.toByte(), payload[21])
        // Calibrated TX power (-59 = 0xC5)
        assertEquals((-59).toByte(), payload[22])
    }
}
