package com.nuvio.tv.core.image

import android.os.SystemClock
import coil3.disk.DiskCache
import coil3.disk.DiskCache.Editor
import coil3.disk.DiskCache.Snapshot
import okio.Path.Companion.toOkioPath
import java.io.File

/** Keep one journal owner. Coil 3.3 fixes maxSize when a cache is created. */
internal class AdaptiveArtworkCache(
    private val root: File,
    private val freeBytes: () -> Long = { root.usableSpace },
    private val now: () -> Long = { SystemClock.elapsedRealtime() }
) : DiskCache {
    override val directory = root.resolve("image_cache").toOkioPath()
    private fun create(limit: Long) = DiskCache.Builder()
        .directory(directory).maxSizeBytes(limit).build()

    private var cache = create(TvImageBudget.diskBytes(freeBytes()))
    override val fileSystem = cache.fileSystem
    private var lastChecked: Long? = null
    private var handles = 0
    private var stopped = false

    override val size get() = synchronized(this) { cache.size }
    override val maxSize get() = synchronized(this) { cache.maxSize }
    override fun remove(key: String) = synchronized(this) { cache.remove(key) }
    override fun clear() = synchronized(this) { cache.clear() }
    override fun shutdown() = synchronized(this) {
        stopped = true
        cache.shutdown()
    }

    // Called on IO only. A busy cache defers the operation until a safe opportunity.
    @Synchronized
    fun maintain(): Boolean {
        val time = now()
        if (stopped || lastChecked?.let { time - it < 30 * 60_000L } == true) return true
        if (handles != 0) return false
        val limit = TvImageBudget.diskBytes(freeBytes())
        if (cache.maxSize != limit) reopen(limit)
        // Opening an existing journal does not itself evict oversized entries.
        // Coil trims on close, preserving the most recently used artwork.
        if (cache.size > limit) reopen(limit)
        lastChecked = time
        return true
    }

    private fun reopen(limit: Long) {
        cache.shutdown()
        cache = create(limit)
    }

    @Synchronized
    override fun openSnapshot(key: String): Snapshot? =
        cache.openSnapshot(key)?.let { handles++; Reader(it) }

    @Synchronized
    override fun openEditor(key: String): Editor? =
        cache.openEditor(key)?.let { handles++; Writer(it) }

    // A snapshot can turn into an editor and back without going through open*.
    private abstract inner class Handle {
        private var finished = false
        fun <T> finish(operation: () -> T): T = synchronized(this@AdaptiveArtworkCache) {
            try {
                operation()
            } finally {
                if (!finished) handles--
                finished = true
            }
        }
    }

    private inner class Reader(private val source: Snapshot) : Handle(), Snapshot by source {
        override fun close() = finish { source.close() }
        override fun closeAndOpenEditor(): Editor? = finish {
            source.closeAndOpenEditor()?.let { handles++; Writer(it) }
        }
    }

    private inner class Writer(private val source: Editor) : Handle(), Editor by source {
        override fun abort() = finish { source.abort() }
        override fun commit() = finish { source.commit() }
        override fun commitAndOpenSnapshot(): Snapshot? = finish {
            source.commitAndOpenSnapshot()?.let { handles++; Reader(it) }
        }
    }
}
