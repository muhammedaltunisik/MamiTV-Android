package com.nuvio.tv.quick

import org.junit.Assert.*
import org.junit.Test

class QuickStateTest {
    @Test fun qIsReservedOnlyOutsideDebugEditors() {
        val q = android.view.KeyEvent.KEYCODE_Q
        assertTrue(isQuickSwitchKey(q, true))
        assertFalse(isQuickSwitchKey(q, true, true))
        assertFalse(isQuickSwitchKey(q, false))
        assertTrue(isQuickSwitchKey(android.view.KeyEvent.KEYCODE_PROG_BLUE, false, true))
    }

    @Test fun f8OnlyInDebugAndBlueInBoth() {
        assertTrue(isQuickSwitchKey(android.view.KeyEvent.KEYCODE_F8, true))
        assertFalse(isQuickSwitchKey(android.view.KeyEvent.KEYCODE_F8, false))
        for (debug in listOf(true, false)) {
            assertTrue(isQuickSwitchKey(android.view.KeyEvent.KEYCODE_PROG_BLUE, debug))
            assertFalse(isQuickSwitchKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER, debug))
        }
    }

    @Test fun pauseClearsBothAppsBeforeTrackingResumes() {
        val apps = RecentApps()
        apps.observe("tv")
        apps.observe("youtube")
        apps.clear()
        assertNull(apps.current)
        assertNull(apps.previous)
        apps.observe("tv")
        assertNull(apps.previous)
    }

    @Test fun shortPressOpensExactlyOnce() {
        val key = BluePress()
        assertTrue(key.begin(100))
        assertFalse(key.begin(150))
        assertEquals(BluePress.Result.MENU, key.release(749, 650, false))
        assertEquals(BluePress.Result.NONE, key.release(750, 650, false))
        assertFalse(key.hold())
    }

    @Test fun longPressNeverFiresTheShortAction() {
        val key = BluePress()
        key.begin(100)
        assertTrue(key.hold())
        assertFalse(key.hold())
        assertFalse(key.begin(900))
        assertEquals(BluePress.Result.NONE, key.release(1100, 650, false))
        assertTrue(key.begin(1200))
        assertEquals(BluePress.Result.SWITCH, key.release(1850, 650, false))
    }

    @Test fun canceledPressOrSleepDoesNotTriggerAnAction() {
        val key = BluePress()
        key.begin(0)
        assertEquals(BluePress.Result.NONE, key.release(800, 650, true))
        key.begin(900)
        key.reset()
        assertFalse(key.hold())
        assertEquals(BluePress.Result.NONE, key.release(1800, 650, false))
    }

    @Test fun duplicateWindowsDoNotDisplaceTheOtherApp() {
        val apps = RecentApps()
        apps.observe("tv")
        apps.observe("tv")
        assertNull(apps.previous)
        apps.observe("youtube")
        apps.observe("youtube")
        assertEquals("tv", apps.previous)
        apps.observe("tv")
        assertEquals("youtube", apps.previous)
        apps.observe("other")
        assertEquals("tv", apps.previous)
        apps.forgetPrevious()
        assertNull(apps.previous)
    }
}
