package com.konpaku.autoapp.ui

import com.konpaku.autoapp.data.Region

/** The editor may propose wider bounds. The player never silently widens a saved rule. */
internal fun widerAreas(r: Region, width: Int, height: Int): List<Region> =
    listOf(64, maxOf(width,height) / 4, maxOf(width,height)).map { margin ->
        Region(maxOf(0,r.left-margin),maxOf(0,r.top-margin),
            minOf(width,r.right+margin),minOf(height,r.bottom+margin))
    }.distinct().filterNot { it == r }
