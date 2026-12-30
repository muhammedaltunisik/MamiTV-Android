package com.nuvio.tv.launcher

import android.content.Context
import androidx.compose.ui.graphics.toArgb
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioColorScheme
import com.nuvio.tv.ui.theme.ThemeColors

// Native TV screens use the last resolved profile palette without starting the catalogue.
internal data class SectionColors(
    val background: Int, val panel: Int, val card: Int, val accent: Int,
    val focus: Int, val ring: Int, val muted: Int, val logo: Int
) {
    fun save(context: Context) {
        val prefs = context.getSharedPreferences("section_theme", Context.MODE_PRIVATE)
        if (read(context) == this) return
        prefs.edit().putInt("bg", background).putInt("panel", panel).putInt("card", card)
            .putInt("accent", accent).putInt("focus", focus).putInt("ring", ring)
            .putInt("muted", muted).putString("logo", context.resources.getResourceEntryName(logo)).apply()
        com.nuvio.tv.quick.QuickBridge.themeChanged(context)
    }

    companion object {
        fun from(c: NuvioColorScheme, logo: Int) = SectionColors(
            c.Background.toArgb(), c.BackgroundElevated.toArgb(), c.BackgroundCard.toArgb(),
            c.Secondary.toArgb(), c.FocusBackground.toArgb(), c.FocusRing.toArgb(),
            c.TextSecondary.toArgb(), logo
        )
        private val fallback by lazy { from(NuvioColorScheme(ThemeColors.White), R.drawable.app_logo_wordmark) }
        fun read(context: Context, defaults: SectionColors? = null): SectionColors {
            val p = context.getSharedPreferences("section_theme", Context.MODE_PRIVATE)
            val d = defaults ?: fallback
            val logo = p.getString("logo", null)?.let {
                context.resources.getIdentifier(it, "drawable", context.packageName)
            }?.takeIf { it != 0 } ?: d.logo
            return SectionColors(p.getInt("bg", d.background), p.getInt("panel", d.panel),
                p.getInt("card", d.card), p.getInt("accent", d.accent), p.getInt("focus", d.focus),
                p.getInt("ring", d.ring), p.getInt("muted", d.muted), logo)
        }
    }
}
