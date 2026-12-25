package com.tandembuds.app

/** Decides when to pause and resume from changes in how many buds are worn. */
class EarTracker {
    enum class Action { PAUSE, RESUME }

    private var last: Int? = null
    private var wornBeforePause = 0
    private var pausedAt: Long? = null

    /** @param playing whether something is playing now; resuming only follows a pause this class asked for. */
    fun update(worn: Int, playing: Boolean, nowMs: Long): Action? {
        val before = last
        last = worn
        if (before == null || before == worn) return null
        if (worn < before) {
            if (!playing) return null
            wornBeforePause = before
            pausedAt = nowMs
            return Action.PAUSE
        }
        val since = pausedAt ?: return null
        if (worn < wornBeforePause) return null
        pausedAt = null
        return if (!playing && nowMs - since < 5 * 60_000) Action.RESUME else null
    }
}
