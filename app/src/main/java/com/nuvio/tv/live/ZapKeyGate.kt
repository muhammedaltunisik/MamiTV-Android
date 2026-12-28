package com.nuvio.tv.live

/** Use input timestamps so a busy player cannot turn queued repeats into separate taps. */
internal class ZapKeyGate {
    private var direction = 0
    private var held = false
    private var releasedAt = 0L
    private var nextRepeatAt = 0L

    fun reset() {
        direction = 0
        held = false
    }

    fun release(delta: Int, time: Long) {
        if (direction == delta && held) {
            held = false
            releasedAt = time
        }
    }

    fun accept(delta: Int, time: Long, repeat: Boolean): Boolean {
        // Some remotes send full down/up pairs instead of increasing repeatCount.
        val samePress = direction == delta && (held || time - releasedAt in 0L until 110L)
        if (!samePress) {
            if (repeat) return false
            direction = delta
            held = true
            nextRepeatAt = time + 500L
            return true
        }
        if (!held && repeat) return false
        held = true
        if (time < nextRepeatAt) return false
        nextRepeatAt = time + 120L
        return true
    }
}
