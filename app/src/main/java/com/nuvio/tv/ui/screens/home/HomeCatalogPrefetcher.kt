package com.nuvio.tv.ui.screens.home

import android.util.Log
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.requiredExtraDefaults
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

internal const val HOME_EAGER_CATALOG_COUNT = 3
private const val PREFETCH_ADDONS_TIMEOUT_MS = 1_500L

internal fun selectEagerHomeCatalogs(
    addons: List<Addon>,
    disabledHomeCatalogKeys: Set<String>,
    heroCatalogKeys: Set<String>,
    homeLayout: HomeLayout,
    eagerCount: Int = HOME_EAGER_CATALOG_COUNT
): List<Pair<Addon, CatalogDescriptor>> {
    val (catalogsToLoad, heroOnlyCatalogs) = collectHomeCatalogsToLoad(
        addons = addons,
        disabledHomeCatalogKeys = disabledHomeCatalogKeys,
        heroCatalogKeys = heroCatalogKeys
    )
    val (eagerHomeCatalogs, _) = splitEagerHomeCatalogs(
        catalogsToLoad = catalogsToLoad,
        heroCatalogKeys = heroCatalogKeys,
        homeLayout = homeLayout,
        eagerCount = eagerCount
    )
    return (eagerHomeCatalogs + heroOnlyCatalogs).take(eagerCount)
}

@Singleton
class HomeCatalogPrefetcher @Inject constructor(
    private val profileManager: ProfileManager,
    private val addonRepository: AddonRepository,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val catalogRepository: CatalogRepository
) {
    private val started = AtomicBoolean(false)

    suspend fun startIfNeeded() {
        if (!started.compareAndSet(false, true)) return
        try {
            runCatching {
                profileManager.activeProfileReady.first { it }
                val activeProfileAtStart = profileManager.activeProfileId.value
                val addonsLoaded = withTimeoutOrNull(PREFETCH_ADDONS_TIMEOUT_MS) {
                    addonRepository.installedAddonsLoaded.first { it }
                } ?: return
                if (!addonsLoaded) return
                val addons = addonRepository.getInstalledAddons().first().enabledAddons()
                if (addons.isEmpty()) return

                val (layout, disabledKeys, heroKeys) = coroutineScope {
                    val layoutDeferred = async { layoutPreferenceDataStore.selectedLayout.first() }
                    val disabledDeferred = async { layoutPreferenceDataStore.disabledHomeCatalogKeys.first().toSet() }
                    val heroDeferred = async { layoutPreferenceDataStore.heroCatalogSelections.first().toSet() }
                    Triple(layoutDeferred.await(), disabledDeferred.await(), heroDeferred.await())
                }
                if (profileManager.activeProfileId.value != activeProfileAtStart) return

                // Custom order is resolved in the ViewModel. Never prefetch the wrong rows.
                if (!layoutPreferenceDataStore.followAddonsOrder.first() &&
                    layoutPreferenceDataStore.homeCatalogOrderKeys.first().isNotEmpty()) return
                val eagerCatalogs = selectEagerHomeCatalogs(
                    addons = addons,
                    disabledHomeCatalogKeys = disabledKeys,
                    heroCatalogKeys = heroKeys,
                    homeLayout = layout
                )
                eagerCatalogs.forEach { (addon, catalog) ->
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (ServerCatalog.isServerAddon(addon.baseUrl)) return@forEach
                    // The prefetch cache only serves requests without extras.
                    if (catalog.requiredExtraDefaults().isNotEmpty()) return@forEach
                    if (profileManager.activeProfileId.value != activeProfileAtStart) return
                    catalogRepository.prefetchCatalog(
                        addonBaseUrl = addon.baseUrl,
                        addonId = addon.id,
                        addonName = addon.displayName,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        type = catalog.apiType,
                        skipStep = catalog.skipStep(),
                        supportsSkip = catalog.supportsExtra("skip"),
                        profileId = activeProfileAtStart
                    )
                }
                Log.d(HomeViewModel.TAG, "Prefetched ${eagerCatalogs.size} eager home catalogs")
            }.onFailure { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w(HomeViewModel.TAG, "Home catalog prefetcher failed", error)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            started.set(false)
            throw cancelled
        }
    }
}
