package com.nuvio.tv.core.image

import com.nuvio.tv.core.image.TvImageBudget.MIB
import org.junit.Assert.assertEquals
import org.junit.Test

class TvImageBudgetTest {
    @Test
    fun diskBudgetTracksAvailableSpace() {
        for ((free, expected) in listOf(
            0L to 32L, 330L to 32L, 499L to 32L, 500L to 64L,
            1023L to 64L, 1024L to 100L, 3071L to 100L, 3072L to 200L
        )) {
            assertEquals(expected * MIB, TvImageBudget.diskBytes(free * MIB))
        }
    }

    @Test
    fun memoryBudgetRespectsPressureAndHeap() {
        fun cap(free: Long, heap: Long = 256, low: Boolean = false) =
            TvImageBudget.compactMemoryBytes(low, free * MIB, heap * MIB)
        assertEquals(16 * MIB, cap(511))
        assertEquals(20 * MIB, cap(512))
        assertEquals(20 * MIB, cap(767))
        assertEquals(24 * MIB, cap(768))
        assertEquals(12 * MIB, cap(768, low = true))
        assertEquals(8 * MIB, cap(768, heap = 64))
    }
}
