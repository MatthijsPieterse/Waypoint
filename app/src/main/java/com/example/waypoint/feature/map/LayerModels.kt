package com.example.waypoint.feature.map

enum class MapLayer(val label: String) { NATIONS("Nations"), ADMIN_REGIONS("Administrative regions"), WATER("Water"), RIVERS("Rivers"), LAND_COVER("Land cover"), SETTLEMENTS("Settlements") }

data class LayerStatus(
    val visible: Boolean = true,
    val loading: Boolean = false,
    val loadedFeatures: Int = 0,
    val skippedFeatures: Int = 0,
    val error: String? = null,
    val loadDurationMs: Long? = null,
    val omittedForPayloadBudget: Int = 0,
)
