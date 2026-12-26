package com.nuvio.tv.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nuvio.tv.core.plugin.TvBudget

internal enum class MotionProfile(val title: String) {
    STANDARD("Standart"), BALANCED("Dengeli"), MINIMUM("Minimum")
}

internal object TvMotion {
    var profile by mutableStateOf(MotionProfile.BALANCED)
        private set
    val standard get() = profile == MotionProfile.STANDARD
    val minimum get() = profile == MotionProfile.MINIMUM
    fun ms(normal: Int, balanced: Int = 150) = when (profile) {
        MotionProfile.STANDARD -> normal
        MotionProfile.BALANCED -> balanced
        MotionProfile.MINIMUM -> 0
    }

    // Limit only decoded artwork, never the playback surface.
    fun artwork(width: Int, height: Int): Pair<Int, Int> {
        val cap = if (TvBudget.low || minimum) 1280 else 1920
        if (standard || width <= cap) return width to height
        return cap to (height.toLong() * cap / width).toInt().coerceAtLeast(1)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("tv_motion", Context.MODE_PRIVATE)
    fun load(context: Context) {
        val name = prefs(context).getString("profile", null)
        profile = MotionProfile.values().firstOrNull { it.name == name } ?: MotionProfile.BALANCED
    }
    fun select(context: Context, value: MotionProfile) {
        prefs(context).edit().putString("profile", value.name).apply()
        profile = value
    }
}
