package com.tandembuds.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class Gesture { NOD, SHAKE }

/**
 * The AirPods' head motion stream: message type 0x17, then 00 00 10 00, a two-byte length and a protobuf body.
 * Layout from CAPod and LibrePods (both GPL-3.0).
 */
object Motion {
    private const val BODY = 12
    private val HEADER = byteArrayOf(4, 0, 4, 0, 0x17, 0, 0, 0, 0x10, 0)
    private val KEY = "AccessoryService".toByteArray()
    private val NAME = "devmotion".toByteArray()

    /** Asks for the list of services. AirPods 5 do not send it on their own. */
    val askServices = HEADER + byteArrayOf(4, 0, 0x08, 0, 0x22, 0)

    /** The number of the motion service, if [f] is a service list that names it. */
    fun service(f: ByteArray): Int? = body(f)?.firstNotNullOfOrNull { record ->
        val r = record.takeIf { it.isBytes }?.let { fields(f, it.start, it.end) } ?: return@firstNotNullOfOrNull null
        val id = r.number(1) ?: return@firstNotNullOfOrNull null
        id.takeIf { r.any { it.id == 2 && it.isBytes && namesMotion(f, it) } }
    }

    /** Horizontal and vertical rotation speed, if [f] is a sample from [service]. */
    fun sample(f: ByteArray, service: Int?): Pair<Int, Int>? {
        if (service == null) return null
        val record = body(f)?.singleOrNull { it.id == 7 && it.isBytes } ?: return null
        val r = fields(f, record.start, record.end) ?: return null
        val data = r.singleOrNull { it.id == 3 && it.isBytes } ?: return null
        if (r.number(1) != service || data.end - data.start != 58 || f[data.start].toInt() != 1) return null
        fun at(i: Int) = (f[data.start + i].toInt() and 0xFF) or (f[data.start + i + 1].toInt() shl 8)
        return at(28) to at(30)
    }

    /** Starts the stream at 25 samples a second, or stops it. */
    fun control(service: Int, sequence: Int, start: Boolean): ByteArray {
        val micros = if (start) 40_000 else 0
        val setting = byteArrayOf(1, micros.toByte(), (micros shr 8).toByte(), 0, 0)
        val command = byteArrayOf(0x08) + varint(service) + byteArrayOf(0x10, 2, 0x1A, setting.size.toByte()) + setting
        val body = byteArrayOf(0x08) + varint(sequence) + byteArrayOf(0x42, command.size.toByte()) + command
        return HEADER + byteArrayOf(body.size.toByte(), 0) + body
    }

    /** The value after an "AccessoryService" entry must start with "devmotion"; each entry has a 4-byte header. */
    private fun namesMotion(f: ByteArray, x: Field) = (x.start..x.end - KEY.size - 4 - NAME.size).any { i ->
        KEY.indices.all { f[i + it] == KEY[it] } && NAME.indices.all { f[i + KEY.size + 4 + it] == NAME[it] }
    }

    private class Field(val id: Int, val isBytes: Boolean, val value: Long, val start: Int, val end: Int)

    private fun List<Field>.number(id: Int) = firstOrNull { it.id == id && !it.isBytes }?.value?.takeIf { it in 1..4096 }?.toInt()

    private fun body(f: ByteArray): List<Field>? {
        if (f.size < BODY || HEADER.indices.any { f[it] != HEADER[it] }) return null
        val end = BODY + ((f[10].toInt() and 0xFF) or ((f[11].toInt() and 0xFF) shl 8))
        return if (end > f.size) null else fields(f, BODY, end)
    }

    /** Null if the bytes are not a well-formed protobuf message. */
    private fun fields(d: ByteArray, start: Int, end: Int): List<Field>? {
        var i = start
        fun varint(): Long? {
            var v = 0L
            var shift = 0
            while (i < end && shift < 64) {
                val b = d[i++].toInt()
                v = v or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return v
                shift += 7
            }
            return null
        }
        val out = mutableListOf<Field>()
        while (i < end) {
            val key = varint() ?: return null
            val id = (key ushr 3).toInt()
            val value = if (key and 7 == 0L || key and 7 == 2L) varint() ?: return null else 0
            val size = when ((key and 7).toInt()) { 0 -> 0; 1 -> 8; 2 -> value; 5 -> 4; else -> return null }
            if (size < 0 || size > end - i) return null
            out += Field(id, key and 7 == 2L, value, i, i + size.toInt())
            i += size.toInt()
        }
        return out
    }

    private fun varint(value: Int): ByteArray {
        var v = value
        var out = byteArrayOf()
        while (v > 0x7F) { out += (v and 0x7F or 0x80).toByte(); v = v ushr 7 }
        return out + v.toByte()
    }
}

/**
 * Recognises a nod or a head shake from rotation speeds. Ported from CAPod's HeadGestureDetector, which builds on
 * LibrePods' (both GPL-3.0): 3 or 4 swings in alternating directions, close together and mostly on one axis.
 */
class GestureDetector {
    private class Swing(val value: Double, val atMs: Long)

    private class Axis {
        val raw = ArrayDeque(listOf(0.0, 0.0, 0.0))
        val smooth = ArrayDeque<Double>()
        val swings = mutableListOf<Swing>()
        var rising: Boolean? = null

        fun add(v: Double) {
            raw.addLast(v); raw.removeFirst()
            smooth.addLast(raw.average())
            if (smooth.size > 100) smooth.removeFirst()
        }
    }

    private var horizontal = Axis()
    private var vertical = Axis()
    private val gaps = ArrayDeque<Long>()
    private var lastSwing = 0L
    private var lastSample = 0L

    fun add(h: Int, v: Int, atMs: Long): Gesture? {
        if (atMs - lastSample > 500) { horizontal = Axis(); vertical = Axis(); gaps.clear(); lastSwing = 0 }
        lastSample = atMs
        if (abs(h) > 6000 || abs(v) > 6000) return null
        horizontal.add(h.toDouble())
        vertical.add(v.toDouble())
        for (a in listOf(horizontal, vertical)) {
            a.swings.removeAll { it.atMs < atMs - 2000 }
            if (a.smooth.size >= 4) track(a, atMs)
        }
        return if (matches(vertical, horizontal)) Gesture.NOD else if (matches(horizontal, vertical)) Gesture.SHAKE else null
    }

    private fun track(a: Axis, atMs: Long) {
        val now = a.smooth.last()
        val before = a.smooth[a.smooth.size - 2]
        val rising = a.rising ?: (now > before)
        val recent = a.smooth.takeLast(4)
        val mean = recent.average()
        val threshold = (recent.sumOf { (it - mean).pow(2) } / 4 / 3).coerceIn(50.0, 150.0)
        val turned = if (rising) now < before - threshold else now > before + threshold
        if (turned && abs(before) > 400) {
            a.swings += Swing(before, atMs)
            if (lastSwing > 0) { gaps.addLast(atMs - lastSwing); if (gaps.size > 5) gaps.removeFirst() }
            lastSwing = atMs
        }
        a.rising = rising != turned
    }

    private fun matches(a: Axis, other: Axis): Boolean {
        val needed = if (gaps.isNotEmpty() && gaps.average() < 300) 4 else 3
        if (a.swings.size < needed) return false
        val s = a.swings.takeLast(needed)
        if (s.zipWithNext().any { (x, y) -> x.value > 0 == y.value > 0 } || s.last().atMs - s.first().atMs > 1300) return false
        val size = s.map { abs(it.value) }.average()
        val isolation = size / (other.smooth.takeLast(needed * 2).map { abs(it) }.average() + 0.1)
        if (isolation < 1) return false
        val mean = gaps.average()
        val rhythm = if (gaps.size < 2 || mean == 0.0) 0.0 else max(0.0, 1 - gaps.map { (it / mean - 1).pow(2) }.average() / 0.5)
        return min(1.0, size / 600) * 0.4 + rhythm * 0.2 + 0.2 + min(1.0, isolation * 1.2) * 0.2 >= 0.7
    }
}
