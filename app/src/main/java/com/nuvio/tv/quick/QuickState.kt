package com.nuvio.tv.quick

import android.view.KeyEvent

internal fun isQuickSwitchKey(code: Int, debug: Boolean, editing: Boolean = false) =
    code == KeyEvent.KEYCODE_PROG_BLUE || (debug && (code == KeyEvent.KEYCODE_F8 ||
        (code == KeyEvent.KEYCODE_Q && !editing)))

/** Only the current and previous eligible package are kept, never persisted. */
internal class RecentApps {
    var current: String? = null
        private set
    var previous: String? = null
        private set

    fun observe(name: String) {
        if (name == current) return
        previous = current
        current = name
    }

    fun forgetPrevious() { previous = null }

    fun clear() {
        current = null
        previous = null
    }
}

internal class BluePress {
    var downAt: Long? = null
        private set
    private var fired = false

    fun begin(time: Long): Boolean {
        if (downAt != null) return false
        downAt = time
        fired = false
        return true
    }

    fun hold(): Boolean {
        if (downAt == null || fired) return false
        fired = true
        return true
    }

    enum class Result { MENU, SWITCH, NONE }
    fun release(time: Long, limit: Long, canceled: Boolean): Result {
        val start = downAt ?: return Result.NONE
        downAt = null
        return when {
            canceled || fired -> Result.NONE
            time - start >= limit -> Result.SWITCH
            else -> Result.MENU
        }
    }

    fun reset() { downAt = null }
}
