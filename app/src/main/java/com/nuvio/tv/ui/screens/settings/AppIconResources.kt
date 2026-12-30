package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.R
import com.nuvio.tv.domain.model.AppIconOption

internal val AppIconOption.iconResource: Int
    get() = when (this) {
        AppIconOption.ORIGINAL -> R.mipmap.ic_launcher
        AppIconOption.ARCTIC_BLUE -> R.mipmap.ic_launcher_arctic_blue
        AppIconOption.EMERALD -> R.mipmap.ic_launcher_emerald
        AppIconOption.ROSE_GOLD -> R.mipmap.ic_launcher_rose_gold
        AppIconOption.COPPER -> R.mipmap.ic_launcher_copper
        AppIconOption.GRAPHITE -> R.mipmap.ic_launcher_graphite
    }
