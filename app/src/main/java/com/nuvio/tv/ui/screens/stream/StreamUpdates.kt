package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

private const val UPDATE_INTERVAL_NS = 160_000_000L
private typealias Snapshot = NetworkResult<List<AddonStreams>>

// Repository successes are cumulative snapshots. Never use this on incremental events.
// Bound the queue, publish the first playable list immediately and flush on completion.
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Snapshot>.batchStreamUpdates(): Flow<Snapshot> = flow<Snapshot> {
    coroutineScope {
        val input = this@batchStreamUpdates.buffer(2).produceIn(this)
        var nextUpdate = 0L
        var pending: Snapshot? = null
        while (true) {
            val remaining = nextUpdate - System.nanoTime()
            val received = when {
                pending == null -> input.receiveCatching()
                remaining <= 0 -> null
                else -> select<ChannelResult<Snapshot>?> {
                    onTimeout((remaining + 999_999L) / 1_000_000L) { null }
                    input.onReceiveCatching { it }
                }
            }
            if (received == null) {
                emit(checkNotNull(pending))
                pending = null
                nextUpdate = System.nanoTime() + UPDATE_INTERVAL_NS
                continue
            }
            if (received.isClosed) {
                pending?.let { emit(it) }
                received.exceptionOrNull()?.let { throw it }
                break
            }
            val update = received.getOrThrow()
            if (update !is NetworkResult.Success) {
                pending?.let { emit(it) }
                pending = null
                nextUpdate = 0L
                emit(update)
            } else if (nextUpdate == 0L || System.nanoTime() >= nextUpdate) {
                pending = null
                emit(update)
                if (update.data.any { it.streams.isNotEmpty() }) {
                    nextUpdate = System.nanoTime() + UPDATE_INTERVAL_NS
                }
            } else {
                pending = update
            }
        }
    }
}.distinctUntilChanged()

// A higher-priority provider can insert rows above the current selection.
// Retain the page containing that selection, including duplicate stream keys.
internal fun streamPageEnd(streams: List<Stream>, shown: Int, pageSize: Int, anchor: String?): Int {
    val end = maxOf(pageSize, shown).coerceAtMost(streams.size)
    if (anchor == null || end == streams.size) return end
    val provider = anchor.substringBefore('\u0000')
    val baseKey = anchor.substringBeforeLast('\u0000') + '\u0000' + "0"
    val target = anchor.substringAfterLast('\u0000').toIntOrNull() ?: return end
    var occurrence = 0
    for ((index, stream) in streams.withIndex()) {
        if (stream.addonName == provider && stream.stableKey() == baseKey && occurrence++ == target) {
            return maxOf(end, index + 1)
        }
    }
    return end
}
