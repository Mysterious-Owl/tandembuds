package com.tandembuds.app

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class MicTest {
    private fun frame(vararg pieces: ByteArray, kind: Int = 1) =
        byteArrayOf(4, 0, 4, 0, 0x58, 0, kind.toByte()) + ByteArray(15) + pieces.fold(byteArrayOf()) { all, p -> all + ByteArray(4) + p.size.toByte() + p }

    @Test fun splitsFrames() {
        val a = byteArrayOf(1, 2, 3)
        val b = ByteArray(200) { 7 }
        val out = MicStream.pieces(frame(a, b))
        assertArrayEquals(a, out[0])
        assertArrayEquals("length over 127", b, out[1])
        assertEquals(1, MicStream.pieces(frame(a, b).copyOf(60)).size)
        assertTrue("a reply, not sound", MicStream.pieces(frame(a, kind = 0)).isEmpty())
        assertFalse(MicStream.isFrame(byteArrayOf(4, 0, 4, 0, 9, 0, 0x0D, 3)))
    }

    /** Loudness of a tone after resampling, compared with before. */
    private fun kept(hz: Double): Double {
        val r = Resampler()
        val input = ShortArray(64_000) { (10_000 * sin(2 * PI * hz * it / 64_000)).toInt().toShort() }
        val out = input.toList().chunked(480).flatMap { r.add(it.toShortArray()).toList() }
        assertTrue("one second stays one second: ${out.size}", abs(out.size - 48_000) < 32)
        // Compared with a perfect tone, allowing for the delay.
        val part = out.subList(1000, 47_000)
        return sqrt(part.sumOf { it.toDouble() * it } / part.size) / (10_000 / sqrt(2.0))
    }

    @Test fun resamples() {
        assertEquals(1.0, kept(1_000.0), 0.02)
        assertEquals(1.0, kept(12_000.0), 0.05)
        assertTrue("above 24 kHz would fold back", kept(28_000.0) < 0.05)
    }

    @Test fun resamplesWithoutClicks() {
        val r = Resampler()
        val out = ShortArray(64_000) { (10_000 * sin(2 * PI * 500 * it / 64_000)).toInt().toShort() }.toList()
            .chunked(480).flatMap { r.add(it.toShortArray()).toList() }.drop(100)
        // A 500 Hz tone at 48 kHz moves at most 655 per sample.
        assertTrue(out.zipWithNext().all { (a, b) -> abs(a - b) < 700 })
    }
}
