package com.nuvio.tv.core.image

internal object TvImageBudget {
    const val MIB = 1024L * 1024

    fun diskBytes(usableBytes: Long): Long = when {
        usableBytes < 500 * MIB -> 32L
        usableBytes < 1024 * MIB -> 64L
        usableBytes < 3072 * MIB -> 100L
        else -> 200L
    } * MIB

    fun compactMemoryBytes(low: Boolean, available: Long, heap: Long): Long {
        val cap = when {
            low -> 12L
            available < 512 * MIB -> 16L
            available < 768 * MIB -> 20L
            else -> 24L
        }
        return minOf(cap * MIB, heap / 8)
    }
}
