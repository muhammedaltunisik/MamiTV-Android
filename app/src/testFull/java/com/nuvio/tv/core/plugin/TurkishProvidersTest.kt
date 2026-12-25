package com.nuvio.tv.core.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurkishProvidersTest {
    @Test fun twoProvidersPerContentType() {
        val all = TurkishProviders.providers
        for (type in listOf("movie", "series", "tv")) {
            assertEquals(2, all.keys.count { it.supportsType(type) })
        }
        assertTrue(all.values.all { it.matches(Regex("[a-f0-9]{64}")) })
    }

    @Test fun hundredProvidersRemainAvailableAfterPrioritization() {
        val ids = (1..100).map { "source$it" }
        for (prefer in listOf(true, false)) {
            val plan = ids.planPluginRun({ it }, null, pluginProviderPlayStats(listOf("source99")), prefer)
            val selected = listOfNotNull(plan.preferred) + plan.others
            assertEquals(100, selected.size)
            assertEquals("source99", selected.first())
            assertEquals(selected.distinct(), selected)
        }
    }
}
