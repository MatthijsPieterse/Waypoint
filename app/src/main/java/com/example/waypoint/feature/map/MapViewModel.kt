package com.example.waypoint.feature.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.waypoint.core.database.world.LayerLoadResult
import com.example.waypoint.core.database.world.SettlementMapFeature
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.database.world.WorldMapFeature
import com.example.waypoint.core.database.world.WorldMapRepository
import com.example.waypoint.core.geometry.GeographicBounds
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.example.waypoint.core.geometry.GeoJsonFeature
import com.example.waypoint.core.geometry.GeoJsonFeatureCollectionWriter
import com.example.waypoint.core.geometry.GeoJsonGeometry
import com.example.waypoint.core.geometry.GeoCoordinate

data class MapUiState(
    // Large vector layers start disabled. This is an explicit device-safe inspection mode.
    val layers: Map<MapLayer, LayerStatus> = MapLayer.entries.associateWith { layer ->
        LayerStatus(visible = layer in setOf(MapLayer.NATIONS, MapLayer.ADMIN_REGIONS, MapLayer.SETTLEMENTS))
    },
    val nationGeoJson: String = EMPTY_FEATURE_COLLECTION,
    val adminGeoJson: String = EMPTY_FEATURE_COLLECTION,
    val waterGeoJson: String = EMPTY_FEATURE_COLLECTION,
    val riverGeoJson: String = EMPTY_FEATURE_COLLECTION,
    val landcoverGeoJson: String = EMPTY_FEATURE_COLLECTION,
    val settlementGeoJson: String = EMPTY_FEATURE_COLLECTION,
    val currentBounds: GeographicBounds = GeographicBounds(-86.0, -57.0, -30.0, 14.0),
    val selectedDescription: String? = null,
)

class MapViewModel(private val worldDatabaseRepository: WorldDatabaseRepository) : ViewModel() {
    private val mapRepository = WorldMapRepository(worldDatabaseRepository)
    private val _state = MutableStateFlow(MapUiState())
    val state: StateFlow<MapUiState> = _state.asStateFlow()
    private var viewportJob: Job? = null

    fun loadInitial() {
        // Nations, administrative regions and settlements are supplied by the PMTiles vector
        // source in MapScreen. Do not decode static SQLite WKB or build GeoJSON on startup.
    }
    fun toggle(layer: MapLayer) {
        val status = _state.value.layers.getValue(layer)
        _state.value = _state.value.copy(layers = _state.value.layers + (layer to status.copy(visible = !status.visible)))
        reloadViewport()
    }
    fun reloadViewport(bounds: GeographicBounds = _state.value.currentBounds) {
        // The static basemap is entirely tile-driven. Camera motion must never start WKB
        // decoding, sidecar queries, or GeoJSON serialization.
        _state.value = _state.value.copy(currentBounds = bounds)
        return
        @Suppress("UNREACHABLE_CODE")
        viewportJob?.cancel()
        viewportJob = viewModelScope.launch {
            delay(250)
            _state.value = _state.value.copy(currentBounds = bounds)
            val enabled = _state.value.layers
            if (enabled.getValue(MapLayer.WATER).visible) loadBounded(MapLayer.WATER, "water", bounds, MapLoadPolicy.budget(MapLayer.WATER))
            if (enabled.getValue(MapLayer.RIVERS).visible) loadBounded(MapLayer.RIVERS, "rivers", bounds, MapLoadPolicy.budget(MapLayer.RIVERS))
            if (enabled.getValue(MapLayer.LAND_COVER).visible) loadBounded(MapLayer.LAND_COVER, "land_cover", bounds, MapLoadPolicy.budget(MapLayer.LAND_COVER))
            if (enabled.getValue(MapLayer.SETTLEMENTS).visible) {
                val settlements = mapRepository.loadSettlements(bounds, MapLoadPolicy.budget(MapLayer.SETTLEMENTS))
                updateLayer(MapLayer.SETTLEMENTS, settlements.features.size, settlements.skipped, settlements.durationMs, null)
                val payload = withContext(Dispatchers.Default) { settlements.features.toSettlementGeoJson() }
                _state.value = _state.value.copy(settlementGeoJson = payload)
            }
        }
    }
    fun select(text: String) { _state.value = _state.value.copy(selectedDescription = text) }
    fun clearSelection() { _state.value = _state.value.copy(selectedDescription = null) }
    private suspend fun loadStatic(layer: MapLayer, loader: suspend () -> LayerLoadResult) { applyLayerResult(layer, loader()) }
    private suspend fun loadBounded(layer: MapLayer, source: String, bounds: GeographicBounds, limit: Int) { applyLayerResult(layer, mapRepository.loadBounded(source, bounds, limit)) }
    private suspend fun applyLayerResult(layer: MapLayer, result: LayerLoadResult) {
        updateLayer(layer, result.features.size, result.skipped, result.durationMs, result.error, result.omittedForPayloadBudget)
        _state.value = when (layer) {
            MapLayer.NATIONS -> _state.value.copy(nationGeoJson = withContext(Dispatchers.Default) { result.features.toWorldGeoJson() })
            MapLayer.ADMIN_REGIONS -> _state.value.copy(adminGeoJson = withContext(Dispatchers.Default) { result.features.toWorldGeoJson() })
            MapLayer.WATER -> _state.value.copy(waterGeoJson = withContext(Dispatchers.Default) { result.features.toWorldGeoJson() })
            MapLayer.RIVERS -> _state.value.copy(riverGeoJson = withContext(Dispatchers.Default) { result.features.toWorldGeoJson() })
            MapLayer.LAND_COVER -> _state.value.copy(landcoverGeoJson = withContext(Dispatchers.Default) { result.features.toWorldGeoJson() })
            MapLayer.SETTLEMENTS -> _state.value
        }
    }
    private fun updateLayer(layer: MapLayer, loaded: Int, skipped: Int, duration: Long, error: String?, omitted: Int = 0) {
        val prior = _state.value.layers.getValue(layer)
        _state.value = _state.value.copy(layers = _state.value.layers + (layer to prior.copy(loading = false, loadedFeatures = loaded, skippedFeatures = skipped, loadDurationMs = duration, error = error, omittedForPayloadBudget = omitted)))
    }
}
private const val EMPTY_FEATURE_COLLECTION = "{\"type\":\"FeatureCollection\",\"features\":[]}"
private fun List<WorldMapFeature>.toWorldGeoJson() = GeoJsonFeatureCollectionWriter.write(map { GeoJsonFeature(it.geometry, mapOf("id" to it.id.toString(), "name" to it.name, "type" to it.type)) })
private fun List<SettlementMapFeature>.toSettlementGeoJson() = GeoJsonFeatureCollectionWriter.write(map { GeoJsonFeature(GeoJsonGeometry.PointGeometry(GeoCoordinate(it.longitude,it.latitude)), mapOf("id" to it.id.toString(), "name" to it.name, "type" to it.type)) })
