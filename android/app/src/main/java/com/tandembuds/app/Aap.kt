package com.tandembuds.app

import kotlin.math.abs

/** Noise control modes, with the values AirPods use for them. */
enum class Mode(val wire: Int, val label: String) {
    OFF(1, "Off"), NOISE_CANCELLATION(2, "Noise cancel"), ADAPTIVE(4, "Adaptive"), TRANSPARENCY(3, "Transparency")
}

enum class Connection { DISCONNECTED, CONNECTING, READY, FAILED }

/** [remembered]: the last known level, because the part is not reporting now. */
data class Battery(val percent: Int, val charging: Boolean, val remembered: Boolean = false)
data class Eq(val on: Boolean, val low: Int, val mid: Int, val high: Int)

/** Settings that are one number on the AirPods. Switches use 1 for on and 2 for off. */
enum class Setting(val id: Int, val allowed: IntRange) {
    /** 0 is the default, 1 and 2 are slower. */
    PRESS_SPEED(0x17, 0..2),
    /** 0 is the default, 1 and 2 are shorter. */
    HOLD_TIME(0x18, 0..2),
    ONE_BUD_NOISE_CANCELLATION(0x1B, 1..2),
    TONE_VOLUME(0x1F, 0..100),
    /** 3: one press mutes and two end the call. 2: the other way round. */
    CALL_PRESSES(0x24, 2..3),
    PERSONALIZED_VOLUME(0x26, 1..2),
    SLEEP_DETECTION(0x35, 1..2),
}

/** Everything known about the AirPods. A null setting has not been reported, so its control stays hidden. */
data class PodState(
    val link: Connection = Connection.DISCONNECTED,
    val name: String = "AirPods",
    val left: Battery? = null,
    val right: Battery? = null,
    val case: Battery? = null,
    val worn: Int? = null,
    val inCase: Int? = null,
    val mode: Mode? = null,
    /** Asked for but not yet confirmed by the AirPods. */
    val pendingMode: Mode? = null,
    val modeRefused: Boolean = false,
    val adaptiveNoise: Int? = null,
    val conversation: Boolean? = null,
    val eq: Eq? = null,
    val settings: Map<Setting, Int> = emptyMap(),
    /** The AirPods' head motion stream, if they offer one. */
    val motionService: Int? = null,
) {
    val shownMode get() = pendingMode ?: mode
}

enum class Speech { START, HOLD, STOP }

/**
 * Apple's private AirPods protocol, as worked out by the LibrePods, MagicPods and CAPod projects.
 * Frames are 04 00 04 00, then a two-byte message type, then the payload.
 */
object Aap {
    const val PSM = 0x1001
    const val SERVICE_UUID = "74ec2172-0bad-4d01-8f77-997b2be0722a"

    private const val BATTERY = 0x04
    private const val EARS = 0x06
    private const val CONTROL = 0x09
    private const val RENAME = 0x1A
    private const val INFO = 0x1D
    private const val SPEECH = 0x4B
    private const val SLEEP = 0x57
    private const val EQ = 0x63

    private const val LISTEN_MODE = 0x0D
    private const val CONVERSATION = 0x28
    private const val ADAPTIVE_NOISE = 0x2E
    private const val ALLOW_OFF = 0x34

    val handshake = bytes(0, 0, 4, 0, 1, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0)
    /** Sent once the handshake is answered (earlier ones are ignored): subscribe to updates, then unlock Adaptive on newer models. */
    val setup = listOf(
        bytes(4, 0, 4, 0, 0x0F, 0, 0xFF, 0xFF, 0xEF, 0xFF),
        bytes(4, 0, 4, 0, 0x0F, 0, 0xFF, 0xFF, 0xFF, 0xFF),
        bytes(4, 0, 4, 0, 0x4D, 0, 0xD7, 0, 0, 0, 0, 0, 0, 0),
    )

    /** AirPods refuse Off unless it has been allowed first. */
    fun setMode(m: Mode) = listOfNotNull(if (m == Mode.OFF) control(ALLOW_OFF, 1) else null, control(LISTEN_MODE, m.wire))
    fun setConversation(on: Boolean) = listOf(control(CONVERSATION, if (on) 1 else 2))
    /** [level] 100 blocks the most noise; AirPods count the other way round. */
    fun setAdaptiveNoise(level: Int) = listOf(control(ADAPTIVE_NOISE, 100 - level.coerceIn(0, 100)))
    fun set(s: Setting, value: Int) = listOf(
        // This one has an extra byte before its value.
        if (s == Setting.CALL_PRESSES) bytes(4, 0, 4, 0, CONTROL, 0, s.id, 0x20, value, 0, 0) else control(s.id, value)
    )
    /** [name] must be 1 to [MAX_NAME] bytes long. */
    fun rename(name: String) = name.toByteArray().let { listOf(bytes(4, 0, 4, 0, RENAME, 0, 1, it.size, 0) + it) }
    const val MAX_NAME = 63
    fun setEq(e: Eq) = listOf(
        bytes(4, 0, 4, 0, EQ, 0, 5, 0, 1, if (e.on) 2 else 1, e.low.coerceIn(0, 100), e.mid.coerceIn(0, 100), e.high.coerceIn(0, 100))
    )

    /** The state after [frame], or the same instance when the frame changes nothing we track. */
    fun reduce(s: PodState, frame: ByteArray): PodState {
        val (type, p) = message(frame) ?: return s
        return when (type) {
            BATTERY -> battery(s, p)
            // Two bytes, one per bud: 0 is in the ear, 2 is in the case.
            EARS -> if (p.size < 2) s else s.copy(worn = p.take(2).count { it == 0 }, inCase = p.take(2).count { it == 2 })
            INFO -> name(p)?.let { s.copy(name = it) } ?: s
            CONTROL -> if (p.size < 2) s else when (p[0]) {
                LISTEN_MODE -> Mode.entries.find { it.wire == p[1] }?.let {
                    s.copy(mode = it, pendingMode = s.pendingMode.takeIf { p -> p != it })
                } ?: s
                CONVERSATION -> if (p[1] in 1..2) s.copy(conversation = p[1] == 1) else s
                ADAPTIVE_NOISE -> s.copy(adaptiveNoise = 100 - p[1].coerceIn(0, 100))
                else -> {
                    val setting = Setting.entries.find { it.id == p[0] }
                    val value = if (setting == Setting.CALL_PRESSES) p.getOrNull(2) else p[1]
                    if (setting != null && value != null && value in setting.allowed) s.copy(settings = s.settings + (setting to value)) else s
                }
            }
            // Here 1 means off and 2 means on, unlike the other settings.
            EQ -> if (p.size < 7 || p[3] !in 1..2) s
                else s.copy(eq = Eq(p[3] == 2, p[4].coerceIn(0, 100), p[5].coerceIn(0, 100), p[6].coerceIn(0, 100)))
            else -> s
        }
    }

    /**
     * The case level from the AirPods' Bluetooth broadcast (Apple manufacturer data, 27 bytes from 07 19 01).
     * AirPods 5 do not give it over the connection. Null if unknown or if the broadcast is from other AirPods,
     * which shows as bud levels that differ from ours; the broadcast rounds to 10%.
     */
    fun caseFromBroadcast(d: ByteArray, s: PodState): Battery? {
        if (d.size != 27 || d[0].toInt() != 7 || d[1].toInt() != 25 || d[2].toInt() != 1) return null
        val buds = d[6].toInt() and 0xFF
        val leftSends = d[5].toInt() and 0x20 != 0
        val left = if (leftSends) buds and 15 else buds shr 4
        val right = if (leftSends) buds shr 4 else buds and 15
        fun matches(level: Int, b: Battery?) = b == null || level > 10 || abs(level * 10 - b.percent) <= 10
        if (s.left == null && s.right == null || !matches(left, s.left) || !matches(right, s.right)) return null
        val case = d[7].toInt() and 0xFF
        return if (case and 15 > 10) null else Battery((case and 15) * 10, case and 0x40 != 0)
    }

    /** Conversation Awareness: whether the wearer started or stopped talking. */
    fun speech(frame: ByteArray): Speech? {
        val (type, p) = message(frame) ?: return null
        if (type != SPEECH) return null
        val status = when {
            p.size == 1 -> p[0]
            p.size == 4 && p[0] == 2 && p[1] == 0 && p[2] == 1 -> p[3]
            else -> return null
        }
        return when (status) {
            1, 2, 5 -> Speech.START
            6, 8, 9 -> Speech.STOP
            else -> Speech.HOLD
        }
    }

    /** Whether the AirPods report that the wearer fell asleep. They only send this while the setting is on. */
    fun fellAsleep(frame: ByteArray) = message(frame)?.first == SLEEP

    /** The name in the AirPods' description of themselves: five bytes, then texts that each end with a zero. */
    private fun name(p: List<Int>): String? {
        if (p.size < 7 || p[4] != 0) return null
        val text = p.drop(5).takeWhile { it != 0 }
        if (text.isEmpty() || text.size > 127 || text.any { it < 0x20 }) return null
        return String(text.map { it.toByte() }.toByteArray())
    }

    /** For the log. Only the settings this app uses, so names, serial numbers and keys never end up there. */
    fun describe(frame: ByteArray): String? {
        val (type, _) = message(frame) ?: return null
        return if (type in listOf(BATTERY, EARS, CONTROL, SPEECH, SLEEP, EQ)) "< " + frame.drop(4).joinToString(" ") { "%02X".format(it) } else null
    }

    private fun battery(s: PodState, p: List<Int>): PodState {
        if (p.isEmpty()) return s
        var next = s
        // Five bytes each: which part, unknown, percent, charging state, unknown.
        for (e in p.drop(1).chunked(5).take(p[0])) {
            if (e.size < 5) break
            // Out-of-range values mean "not reachable"; keep the case's last level, clear a bud's.
            val b = if (e[2] <= 100 && e[3] != 4) Battery(e[2], e[3] == 1 || e[3] == 5) else null
            next = when (e[0]) {
                2 -> next.copy(right = b)
                4 -> next.copy(left = b)
                8 -> next.copy(case = b ?: next.case?.copy(charging = false, remembered = true))
                else -> next
            }
        }
        return next
    }

    private fun message(f: ByteArray): Pair<Int, List<Int>>? {
        if (f.size < 6 || f[0].toInt() != 4 || f[1].toInt() != 0) return null
        val u = f.map { it.toInt() and 0xFF }
        return (u[4] or (u[5] shl 8)) to u.drop(6)
    }

    private fun control(id: Int, value: Int) = bytes(4, 0, 4, 0, CONTROL, 0, id, value, 0, 0, 0)
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
}
