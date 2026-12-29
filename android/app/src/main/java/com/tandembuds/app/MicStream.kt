package com.tandembuds.app

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The better microphone sound that AirPods give Apple devices: message type 0x58, AAC-ELD at 64 kHz in 7.5 ms pieces.
 * Format from LibrePods (GPL-3.0). AirPods 5 stop it at once unless a bud is in an ear, and refuse it during a normal Bluetooth call.
 */
object MicStream {
    val start = byteArrayOf(4, 0, 4, 0, 0x58, 0, 0, 0, 9, 0, 0, 1, 0x82.toByte(), 0, 0, 0, 4, 0x96.toByte(), 0)
    val stop = byteArrayOf(4, 0, 4, 0, 0x58, 0, 0, 0, 2, 0, 3, 1)

    fun isFrame(f: ByteArray) = f.size > 7 && f[0].toInt() == 4 && f[4].toInt() == 0x58 && f[5].toInt() == 0

    /**
     * Asks the AirPods for sound until cancelled, or returns after five silent tries. [last] is when a piece last came, in [System.nanoTime].
     * They refuse while a Bluetooth call channel is still closing, and the stream can stall, so this asks again whenever it is silent.
     */
    suspend fun keepRunning(last: () -> Long) {
        var silent = 0
        while (silent < 5) {
            val before = last()
            Pods.send(listOf(start))
            do delay(1_000) while (last() != before && System.nanoTime() - last() < 1_000_000_000)
            silent = if (last() != before) 0 else silent + 1
            Pods.send(listOf(stop))
            delay(100)
        }
    }

    /** The pieces of sound in [f]: after 22 bytes, each has a 4-byte time, its length and its data. */
    fun pieces(f: ByteArray): List<ByteArray> {
        if (!isFrame(f) || f[6].toInt() != 1) return emptyList()
        val out = mutableListOf<ByteArray>()
        var i = 22
        while (i + 5 <= f.size) {
            val end = i + 5 + (f[i + 4].toInt() and 0xFF)
            if (end > f.size) break
            out += f.copyOfRange(i + 5, end)
            i = end
        }
        return out
    }
}

/** Turns pieces of the stream into 48 kHz mono samples. Use from one thread. */
class MicDecoder : AutoCloseable {
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val info = MediaCodec.BufferInfo()
    private val resampler = Resampler()

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 64_000, 1)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectELD)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x30, 0)))
        codec.configure(format, null, null, 0)
        codec.start()
    }

    fun decode(piece: ByteArray, use: (ShortArray) -> Unit) {
        val i = codec.dequeueInputBuffer(10_000)
        if (i >= 0) {
            codec.getInputBuffer(i)!!.put(piece)
            codec.queueInputBuffer(i, 0, piece.size, 0, 0)
        }
        while (true) {
            val o = codec.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (o < 0) return
            val samples = ShortArray(info.size / 2)
            val sound = codec.getOutputBuffer(o)!!
            sound.position(info.offset)
            sound.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
            codec.releaseOutputBuffer(o, false)
            use(resampler.add(samples))
        }
    }

    override fun close() = codec.release()
}

/** 64 kHz to 48 kHz: three samples out for every four in, each a weighted sum of its neighbours. */
class Resampler {
    private var kept = ShortArray(TAPS)
    /** Position of the next output, in thirds of an input sample from the start of [kept]. */
    private var at = 0

    fun add(samples: ShortArray): ShortArray {
        val all = kept + samples
        val out = ArrayList<Short>(samples.size * 3 / 4 + 1)
        while (at / 3 + TAPS <= all.size) {
            val w = WEIGHTS[at % 3]
            var sum = 0f
            for (k in 0 until TAPS) sum += w[k] * all[at / 3 + k]
            out += sum.roundToInt().coerceIn(-32768, 32767).toShort()
            at += 4
        }
        val used = minOf(at / 3, all.size)
        kept = all.copyOfRange(used, all.size)
        at -= used * 3
        return out.toShortArray()
    }

    private companion object {
        const val TAPS = 32
        /** Low-pass at 22 kHz, so nothing folds back below 24 kHz. */
        val WEIGHTS = Array(3) { phase ->
            val w = FloatArray(TAPS) { k ->
                val x = k - (TAPS / 2 - 1) - phase / 3.0
                val cut = 2 * 22.0 / 64
                val sinc = if (x == 0.0) cut else sin(PI * cut * x) / (PI * x)
                (sinc * (0.5 + 0.5 * cos(PI * x / (TAPS / 2 + 1)))).toFloat()
            }
            val total = w.sum()
            FloatArray(TAPS) { w[it] / total }
        }
    }
}
