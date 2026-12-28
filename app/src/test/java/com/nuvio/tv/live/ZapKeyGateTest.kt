package com.nuvio.tv.live

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZapKeyGateTest {
    private val keys = ZapKeyGate()

    @Test fun shortPressAdvancesOnlyOnce() {
        assertTrue(keys.accept(1, 0, false))
        assertFalse(keys.accept(1, 140, true))
        assertFalse(keys.accept(1, 270, true))
        keys.release(1, 285)
        assertFalse(keys.accept(1, 300, true))
    }

    @Test fun filtersBounceButAllowsDistinctTaps() {
        assertTrue(keys.accept(1, 0, false))
        keys.release(1, 70)
        assertFalse(keys.accept(1, 145, false))
        keys.release(1, 175)
        assertTrue(keys.accept(1, 310, false))
        assertTrue(keys.accept(-1, 325, false))
    }

    @Test fun holdRepeatsAfterDelayWithoutBurst() {
        assertTrue(keys.accept(-1, 0, false))
        assertFalse(keys.accept(-1, 499, true))
        assertTrue(keys.accept(-1, 500, true))
        assertFalse(keys.accept(-1, 550, true))
        assertTrue(keys.accept(-1, 620, true))
        keys.reset()
        assertFalse(keys.accept(-1, 750, true))
        assertTrue(keys.accept(-1, 800, false))
    }
}
