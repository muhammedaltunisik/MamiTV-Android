package com.nuvio.tv.quick

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

internal data class TvApp(val id: String, val label: String)

internal fun Context.tvApps(labelsFor: Set<String>? = null): List<TvApp> {
    val pm = packageManager
    val home = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
        PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val request = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    val seen = HashSet<String>()
    val result = pm.queryIntentActivities(request, 0).mapNotNull {
        val info = it.activityInfo ?: return@mapNotNull null
        val id = info.packageName
        if (!info.exported || id == packageName || id == home || !seen.add(id)) return@mapNotNull null
        val label = if (labelsFor == null || id in labelsFor) {
            runCatching { it.loadLabel(pm).toString() }.getOrDefault(id)
        } else ""
        TvApp(id, label)
    }
    return if (labelsFor == null) result.sortedBy { it.label.lowercase() } else result
}

// Only the :quick_switch process reads and writes these settings.
internal class QuickPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("quick_switch", Context.MODE_PRIVATE)
    // The system service is opt-in. Preserve its original first-connection behavior.
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }
    val hold get() = prefs.getInt("hold", 650).coerceIn(400, 1200)
    val timeout get() = prefs.getInt("timeout", 8).coerceIn(3, 30)
    var selected = prefs.getString("apps", "com.google.android.youtube.tv").orEmpty()
        .split(',').filter { it.isNotEmpty() }.distinct()
        private set
    fun saveApps(ids: List<String>) {
        selected = ids.distinct()
        prefs.edit().putString("apps", selected.joinToString(",")).apply()
    }
    fun saveHold(ms: Int) = prefs.edit().putInt("hold", ms).apply()
    fun saveTimeout(seconds: Int) = prefs.edit().putInt("timeout", seconds).apply()
}
