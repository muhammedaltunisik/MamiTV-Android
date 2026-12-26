package com.nuvio.tv.core.plugin

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

internal data class ScanOptions(
    val parallel: Int = 0,
    val timeout: Int = 15,
    val total: Int = 40,
    val prioritize: Boolean = true
) {
    val limit get() = (if (parallel == 0) 4 else parallel).coerceIn(1, if (TvBudget.low) 2 else 4)
    fun slots(elapsedMs: Long): Int {
        if (parallel != 0) return limit
        return minOf(limit, when {
            elapsedMs >= 6000 -> 4
            elapsedMs >= 3000 -> 3
            else -> 2
        })
    }
}

internal object ScanSettings {
    @Volatile var current = ScanOptions()
        private set
    private fun prefs(context: Context) = context.getSharedPreferences("stream_scan", Context.MODE_PRIVATE)
    fun load(context: Context) {
        val p = prefs(context)
        current = ScanOptions(
            p.getInt("parallel", 0).coerceIn(0, 4),
            p.getInt("timeout", 15).coerceIn(10, 30),
            p.getInt("total", 40).coerceIn(15, 60),
            p.getBoolean("prioritize", true)
        )
    }
    fun save(context: Context, options: ScanOptions) {
        prefs(context).edit().putInt("parallel", options.parallel).putInt("timeout", options.timeout)
            .putInt("total", options.total)
            .putBoolean("prioritize", options.prioritize).apply()
        current = options
    }
}

// All provider types and simultaneous foreground/prefetch searches share the same counter.
internal class SourceScan(
    val options: ScanOptions = ScanSettings.current
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SourceScan> {
        private val active = MutableStateFlow(0)
    }
    private val start = System.nanoTime()
    val pending = ConcurrentHashMap.newKeySet<String>()
    val finished get() = elapsed() >= options.total * 1000L
    private fun elapsed() = (System.nanoTime() - start) / 1_000_000L
    // Waiting for a slot counts against the overall deadline, never the per-provider timeout.
    suspend fun <T> run(id: String, action: suspend () -> T): T? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val now = elapsed()
            val left = options.total * 1000L - now
            if (left <= 0) return null
            val limit = options.slots(now)
            val count = active.value
            if (count >= limit) {
                val next = when {
                    options.parallel != 0 || limit == options.limit -> left
                    now < 3000 -> 3000 - now
                    else -> 6000 - now
                }
                withTimeoutOrNull(minOf(left, next)) { active.first { it < limit } }
                continue
            }
            if (!active.compareAndSet(count, count + 1)) continue
            try {
                if (finished) return null
                pending.remove(id)
                return withTimeoutOrNull(minOf(left, options.timeout * 1000L)) { action() }
            } finally {
                active.update { it - 1 }
            }
        }
    }
}
