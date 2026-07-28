package com.example.waypoint.feature.map

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The cartography lives in the versioned JSON asset, not in Kotlin.  Kotlin is deliberately
 * limited to replacing the one runtime PMTiles URI after the installed manifest has resolved it.
 */
object PmtilesStyle {
    const val SOURCE = "waypoint-openmaptiles-source"
    const val ASSET = "map/openmaptiles-waypoint-style.json"
    const val URI_TOKEN = "__WAYPOINT_PMTILES_URI__"

    suspend fun load(context: Context, uri: String): String = withContext(Dispatchers.IO) {
        context.assets.open(ASSET).bufferedReader().use { reader ->
            reader.readText().replace(URI_TOKEN, uri)
        }
    }
}
