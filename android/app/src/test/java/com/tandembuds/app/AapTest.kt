package com.tandembuds.app

import org.junit.Assert.*
import org.junit.Test

class AapTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()
    private fun after(frame: String, s: PodState = PodState()) = Aap.reduce(s, hex(frame))

    @Test fun battery() {
        val s = after("04 00 04 00 04 00 03 02 01 5A 02 01 04 01 58 01 01 08 01 3C 02 01")
        assertEquals(Battery(90, false), s.right)
        assertEquals(Battery(88, true), s.left)
        assertEquals(Battery(60, false), s.case)
    }

    @Test fun unreachableCaseKeepsLastLevelButBudIsCleared() {
        val s = after("04 00 04 00 04 00 02 08 01 FF 04 01 04 01 00 04 01", PodState(left = Battery(50, false), case = Battery(60, true)))
        assertEquals(Battery(60, false, remembered = true), s.case)
        assertNull(s.left)
    }

    @Test fun settings() {
        assertEquals(Mode.TRANSPARENCY, after("04 00 04 00 09 00 0D 03 00 00 00").mode)
        assertEquals(false, after("04 00 04 00 09 00 28 02 00 00 00").conversation)
        assertEquals(70, after("04 00 04 00 09 00 2E 1E 00 00 00").adaptiveNoise)
        assertEquals(Eq(true, 50, 40, 60), after("04 00 04 00 63 00 05 00 01 02 32 28 3C").eq)
        assertEquals(1, after("04 00 04 00 06 00 00 01").worn)
    }

    @Test fun numberSettings() {
        fun value(frame: String, s: Setting) = after(frame).settings[s]
        assertEquals(2, value("04 00 04 00 09 00 17 02 00 00 00", Setting.PRESS_SPEED))
        assertEquals(80, value("04 00 04 00 09 00 1F 50 50 00 00", Setting.TONE_VOLUME))
        assertEquals("value is the third byte", 3, value("04 00 04 00 09 00 24 00 03 00 00", Setting.CALL_PRESSES))
        assertNull("not allowed", value("04 00 04 00 09 00 35 00 00 00 00", Setting.SLEEP_DETECTION))
        assertArrayEquals(hex("04 00 04 00 09 00 24 20 02 00 00"), Aap.set(Setting.CALL_PRESSES, 2).single())
        assertArrayEquals(hex("04 00 04 00 09 00 35 01 00 00 00"), Aap.set(Setting.SLEEP_DETECTION, 1).single())
    }

    @Test fun name() {
        assertEquals("Pods é", after("04 00 04 00 1D 00 02 D5 00 04 00 50 6F 64 73 20 C3 A9 00 41 00").name)
        assertEquals("AirPods", after("04 00 04 00 1D 00 02 D5 00 04 00 00 41 00").name)
        assertArrayEquals(hex("04 00 04 00 1A 00 01 03 00 50 C3 A9"), Aap.rename("Pé").single())
    }

    @Test fun caseAndSleep() {
        val s = after("04 00 04 00 06 00 01 02")
        assertEquals(0 to 1, s.worn to s.inCase)
        assertTrue(Aap.fellAsleep(hex("04 00 04 00 57 00 01")))
        assertFalse(Aap.fellAsleep(hex("04 00 04 00 09 00 35 01")))
    }

    @Test fun badFramesChangeNothing() {
        val s = PodState()
        for (f in listOf("04", "01 00 04 00 00 00 01 00", "04 00 04 00 09 00", "04 00 04 00 09 00 0D 09", "04 00 04 00 04 00 03 02 01", "04 00 04 00 63 00 05"))
            assertEquals(f, s, Aap.reduce(s, hex(f)))
    }

    @Test fun pendingModeEndsWhenConfirmed() {
        val s = PodState(mode = Mode.TRANSPARENCY, pendingMode = Mode.ADAPTIVE)
        assertEquals(Mode.ADAPTIVE, after("04 00 04 00 09 00 0D 02", s).shownMode)
        assertNull(after("04 00 04 00 09 00 0D 04", s).pendingMode)
    }

    @Test fun logLeavesOutPrivateFrames() {
        assertNull(Aap.describe(hex("04 00 04 00 1D 00 41 42")))
        assertEquals("< 09 00 0D 03", Aap.describe(hex("04 00 04 00 09 00 0D 03")))
    }

    @Test fun caseLevelFromBroadcast() {
        fun packet(flags: String, buds: String, case: String) = hex("07 19 01 36 20 $flags $buds $case 10 00 04" + " 00".repeat(16))
        val s = PodState(left = Battery(82, true), right = Battery(100, false))
        assertEquals(Battery(90, false), Aap.caseFromBroadcast(packet("31", "A8", "19"), s))
        assertEquals(Battery(60, true), Aap.caseFromBroadcast(packet("11", "8A", "66"), s))
        assertNull("no case", Aap.caseFromBroadcast(packet("31", "A8", "8F"), s))
        assertNull("someone else's", Aap.caseFromBroadcast(packet("31", "35", "19"), s))
        assertNull("nothing to compare", Aap.caseFromBroadcast(packet("31", "A8", "19"), PodState()))
        assertNull(Aap.caseFromBroadcast(hex("07 19 01"), s))
    }

    @Test fun commands() {
        assertArrayEquals(hex("04 00 04 00 09 00 0D 04 00 00 00"), Aap.setMode(Mode.ADAPTIVE).single())
        assertArrayEquals(hex("04 00 04 00 09 00 34 01 00 00 00"), Aap.setMode(Mode.OFF).first())
        assertArrayEquals(hex("04 00 04 00 63 00 05 00 01 02 0A 14 1E"), Aap.setEq(Eq(true, 10, 20, 30)).single())
    }

    @Test fun speech() {
        assertEquals(Speech.START, Aap.speech(hex("04 00 04 00 4B 00 02 00 01 01")))
        assertEquals(Speech.STOP, Aap.speech(hex("04 00 04 00 4B 00 09")))
        assertEquals(Speech.HOLD, Aap.speech(hex("04 00 04 00 4B 00 02 00 01 03")))
        assertNull(Aap.speech(hex("04 00 04 00 09 00 0D 03")))
    }

    @Test fun pausesAndResumes() {
        val t = EarTracker()
        assertNull(t.update(2, true, 0))
        assertEquals(EarTracker.Action.PAUSE, t.update(1, true, 1))
        assertNull(t.update(0, false, 2))
        assertNull(t.update(1, false, 3))
        assertEquals(EarTracker.Action.RESUME, t.update(2, false, 4))
        assertNull("nothing was playing", t.update(1, false, 5))
        assertNull(t.update(2, false, 6))
    }
}
