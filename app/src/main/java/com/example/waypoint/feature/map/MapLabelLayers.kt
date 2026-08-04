package com.example.waypoint.feature.map

import com.example.waypoint.core.database.user.GeographicEntityType

/** IDs read from map/openmaptiles-waypoint-style.json. Only these symbol layers may start place selection. */
object MapLabelLayers {
    val countries = setOf("place-country-1", "place-country-2", "place-country-3", "place-country-other")
    val administrative = setOf("place-state-major", "place-state")
    val settlements = setOf("place-city", "place-city-capital", "place-town", "place-village", "place-small-settlement", "place-settlement-dot")
    val selectable: Array<String> = (countries + administrative + settlements).sorted().toTypedArray()
    fun entityType(layer: String): GeographicEntityType? = when (layer) { in countries -> GeographicEntityType.COUNTRY; in administrative -> GeographicEntityType.ADMIN_REGION; in settlements -> GeographicEntityType.SETTLEMENT; else -> null }
}