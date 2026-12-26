package com.nuvio.tv.core.plugin

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SourceScanTest {
    @Test fun rampContinuesUntilLimit() {
        val options = ScanOptions()
        assertEquals(40, options.total)
        assertEquals(2, options.slots(2999))
        assertEquals(3, options.slots(3000))
        assertEquals(4, options.slots(6000))
        assertEquals(4, options.slots(9000))
        assertEquals(4, ScanOptions(parallel = 9).limit)
    }

    @Test fun simultaneousScansShareSlotsAndCancellationReleasesThem() = runBlocking {
        val options = ScanOptions(parallel = 4)
        val entered = mutableListOf<Int>()
        val jobs = List(8) { i ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                SourceScan(options).run("$i") {
                    entered.add(i)
                    awaitCancellation()
                }
            }
        }
        try {
            assertEquals(4, entered.size)
            jobs.first().cancelAndJoin()
            withTimeout(2000) { while (entered.size < 5) yield() }
            assertEquals(5, entered.size)
        } finally {
            jobs.forEach { it.cancel() }
            jobs.joinAll()
        }
    }

    @Test fun successfulProvidersDoNotStopTheQueue() = runBlocking {
        val scan = SourceScan()
        val ids = (1..12).map { it.toString() }
        scan.pending.addAll(ids)
        assertEquals(ids, ids.map { id -> scan.run(id) { id } })
        assertTrue(scan.pending.isEmpty())
    }

    @Test fun timeoutReleasesSlotForNextProvider() = runBlocking {
        val scan = SourceScan(ScanOptions(parallel = 1, timeout = 1))
        assertNull(scan.run<Unit>("slow") { awaitCancellation() })
        withTimeout(2000) { assertEquals(true, scan.run("next") { true }) }
    }

    @Test fun expiredScanNeverStartsWork() = runBlocking {
        val scan = SourceScan(ScanOptions(total = 0))
        assertNull(scan.run("late") { true })
    }
}
