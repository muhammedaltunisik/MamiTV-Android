package com.nuvio.tv.quick

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nuvio.tv.MainActivity
import com.nuvio.tv.launcher.Section
import com.nuvio.tv.launcher.SectionColors
import com.nuvio.tv.live.LiveTvActivity

internal object QuickBridge {
    const val SYNC = "com.nuvio.tv.quick.SYNC"
    const val COLORS = "com.nuvio.tv.quick.COLORS"
    const val MENU = "com.nuvio.tv.quick.MENU"
    const val TARGET = "com.nuvio.tv.quick.TARGET"

    private fun Context.message(action: String, section: Section?): Intent {
        val c = SectionColors.read(this)
        return Intent(action).setPackage(packageName)
            .putExtra("colors", intArrayOf(c.background, c.panel, c.card, c.accent, c.focus, c.ring, c.muted, c.logo))
            .putExtra("section", section?.name)
    }

    fun colors(request: Intent): SectionColors? {
        val v = request.getIntArrayExtra("colors")?.takeIf { it.size == 8 } ?: return null
        return SectionColors(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])
    }

    fun settings(context: Context) {
        context.startActivity(context.message(SYNC, null).setClass(context, QuickSwitchSettings::class.java))
    }

    fun themeChanged(context: Context) {
        context.sendBroadcast(context.message(COLORS, null))
    }

    fun sync(host: Activity) {
        val section = when (host) {
            is MainActivity -> Section.MOVIES
            is LiveTvActivity -> Section.LIVE
            else -> null
        }
        host.sendBroadcast(host.message(SYNC, section))
    }

    // Only a running service receives this. No service process is started for the fallback.
    fun show(host: Activity, active: Section, fallback: () -> Unit) {
        host.sendOrderedBroadcast(host.message(MENU, active), null, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (resultCode != Activity.RESULT_OK && !host.isFinishing && !host.isDestroyed &&
                    host.hasWindowFocus()) fallback()
            }
        }, null, Activity.RESULT_CANCELED, null, null)
    }
}
