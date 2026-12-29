package com.nuvio.tv

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchIntentReplayTest {

    @Test
    fun plainLaunchUsesPreferencesAndSectionSelectionDoesNotLoop() {
        assertEquals(LaunchTarget.STARTUP, launchTarget(true, false, null, null, null))
        assertEquals(LaunchTarget.STARTUP, launchTarget(true, false, " ", "tt123", null))
        assertEquals(LaunchTarget.MOVIES, launchTarget(true, true, null, null, null))
    }

    @Test
    fun externalRequestsBypassStartupAndRestoreNeverReplaysThem() {
        for (url in listOf("nuvio://detail/movie/tt123", "stremio://example.org/manifest.json")) {
            assertEquals(LaunchTarget.LINK, launchTarget(true, false, url, null, null))
            assertEquals(LaunchTarget.RESTORE, launchTarget(false, false, url, null, null))
        }
        assertEquals(LaunchTarget.CONTENT, launchTarget(true, false, null, "tt123", "series"))
        assertEquals(LaunchTarget.RESTORE, launchTarget(false, false, null, "tt123", "series"))
    }

    @Test
    fun `fresh launch from the Continue Watching row is handled`() {
        assertTrue(isFreshLaunchIntent(hasSavedInstanceState = false, intentFlags = 0))
    }

    @Test
    fun `activity recreated after process death does not replay the launch`() {
        assertFalse(isFreshLaunchIntent(hasSavedInstanceState = true, intentFlags = 0))
    }

    @Test
    fun `relaunch from Recents does not replay the launch`() {
        assertFalse(
            isFreshLaunchIntent(
                hasSavedInstanceState = false,
                intentFlags = Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or Intent.FLAG_ACTIVITY_NEW_TASK
            )
        )
    }
}
