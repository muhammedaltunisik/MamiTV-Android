package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.data.mapper.toDomain
import com.nuvio.tv.data.remote.dto.AddonManifestDto
import com.nuvio.tv.data.remote.dto.CatalogDescriptorDto
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.catalogRowLegacyKey
import org.junit.Assert.assertEquals
import org.junit.Test

class BigBullCatalogTest {
    private val addon = AddonManifestDto(
        id = "org.bigbull.trcatalog",
        name = "BigBull",
        version = "1",
        catalogs = (1..20).map {
            CatalogDescriptorDto(if (it <= 13) "movie" else "tv", "new-$it", "Kategori $it")
        } + listOf("movie", "series", "tv").map {
            CatalogDescriptorDto(it, "search-$it", "Ara", extraRequired = listOf("search"))
        }
    ).toDomain("https://catalog.example")

    @Test fun futureCategoriesAndSearchDefinitionsSurviveMapping() {
        assertEquals(23, addon.catalogs.size)
        assertEquals(20, addon.catalogs.count { it.shouldShowOnHome() })
    }

    @Test fun disabledHeroDoesNotTriggerARequest() {
        val key = catalogRowLegacyKey(addon.id, "movie", "new-1")
        val (rows, hero) = collectHomeCatalogsToLoad(listOf(addon), setOf(key), setOf(key))
        assertEquals(19, rows.size)
        assertEquals(0, hero.size)
        for (layout in HomeLayout.values()) {
            val (first, rest) = splitEagerHomeCatalogs(rows, setOf(key), layout)
            assertEquals(listOf("new-2", "new-3", "new-4"), first.map { it.second.id })
            assertEquals(16, rest.size)
        }
    }
}
