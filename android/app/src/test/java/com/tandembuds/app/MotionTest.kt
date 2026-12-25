package com.tandembuds.app

import org.junit.Assert.*
import org.junit.Test

class MotionTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()
    private fun gesture(samples: List<HeadGestureFixtures.Sample>) =
        GestureDetector().let { d -> samples.firstNotNullOfOrNull { d.add(it.horizontal, it.vertical, it.timeMs + 1000) } }

    // Recorded from AirPods Pro 2 by CAPod.
    private val sample = hex(
        "04 00 04 00 17 00 00 00 10 00 45 00 08 80 01 10 03 3A 3E 08 10 1A 3A 01 A0 C8 A6 66 BB 1E 00 00 03 04 43 4D B5 FD " +
            "01 00 00 00 00 19 9D 23 E5 2C D8 FC FF 05 00 09 00 1C 83 03 0A 2D FB FF FF 01 00 00 00 38 FD A5 02 21 01 EE C2 B8 35 D1 03 00 00")

    private fun directory(service: String): ByteArray {
        fun entry(t: String) = byteArrayOf(t.length.toByte(), 0, 0, 9) + t.toByteArray()
        val names = entry("AccessoryService") + entry(service)
        val record = byteArrayOf(0x08, 16, 0x12, names.size.toByte()) + names
        val body = byteArrayOf(0x08, 1, 0x10, 3, 0x2A, record.size.toByte()) + record
        return hex("04 00 04 00 17 00 00 00 10 00") + byteArrayOf(body.size.toByte(), 0) + body
    }

    @Test fun findsMotionService() {
        assertEquals(16, Motion.service(directory("devmotion6")))
        assertNull(Motion.service(directory("HostLibHID")))
        assertNull(Motion.service(sample))
        assertNull(Motion.service(hex("04 00 04 00 09 00 0D 03 00 00 00")))
    }

    @Test fun readsSamples() {
        assertEquals(5 to 9, Motion.sample(sample, 16))
        assertNull("another service", Motion.sample(sample, 14))
        assertNull("cut short", Motion.sample(sample.copyOf(60), 16))
    }

    @Test fun startAndStop() {
        assertArrayEquals(hex("04 00 04 00 17 00 00 00 10 00 04 00 08 00 22 00"), Motion.askServices)
        assertArrayEquals(hex("04 00 04 00 17 00 00 00 10 00 10 00 08 A1 02 42 0B 08 0E 10 02 1A 05 01 40 9C 00 00"), Motion.control(14, 289, true))
        assertArrayEquals(hex("04 00 04 00 17 00 00 00 10 00 0F 00 08 02 42 0B 08 10 10 02 1A 05 01 00 00 00 00"), Motion.control(16, 2, false))
    }

    @Test fun recordedMovements() {
        assertEquals(Gesture.NOD, gesture(HeadGestureFixtures.NODS))
        assertEquals(Gesture.SHAKE, gesture(HeadGestureFixtures.SHAKES))
        assertEquals(Gesture.NOD, gesture(HeadGestureFixtures.CALL_NOD))
        assertEquals(Gesture.SHAKE, gesture(HeadGestureFixtures.CALL_SHAKE))
        assertNull(gesture(HeadGestureFixtures.STILL))
        assertNull(gesture(HeadGestureFixtures.CALL_ADJUSTING))
    }
}
