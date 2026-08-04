package com.example.waypoint.feature.map

import android.graphics.PointF
import android.graphics.RectF
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.world.SemanticEntity
import com.example.waypoint.core.database.world.SemanticEntityRepository
import com.example.waypoint.core.database.world.SemanticEntityLookup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.SymbolLayer

/** A label-only, lossless boundary between MapLibre feature properties and semantic resolution. */
data class RenderedLabelCandidate(
    val layerId: String,
    val sourceLayer: String?,
    val properties: Map<String, Any?>,
    val latitude: Double?,
    val longitude: Double?,
    val tapLatitude: Double,
    val tapLongitude: Double,
    val cameraLatitude: Double,
    val cameraLongitude: Double,
    val zoom: Double,
)
sealed interface RenderedLabelQueryResult { data class Ready(val candidates: List<RenderedLabelCandidate>) : RenderedLabelQueryResult; data object NotReady : RenderedLabelQueryResult }
interface RenderedLabelQuery { fun query(screen: PointF): RenderedLabelQueryResult }

/** Small injectable boundary over MapLibre's native feature query API. */
internal interface MapLibreLabelNative {
    fun isReady(): Boolean
    fun tap(screen: PointF): LatLng
    fun camera(): LatLngCamera
    fun sourceLayer(layerId: String): String?
    fun query(rect: RectF, layerId: String): List<MapLibreRenderedFeature>
}
internal data class LatLngCamera(val latitude: Double?, val longitude: Double?, val zoom: Double)
internal data class MapLibreRenderedFeature(val properties: Map<String, Any?>, val latitude: Double?, val longitude: Double?)

/** Real adapter: only configured symbol layers are queried, one layer at a time so layer identity survives MapLibre's feature API. */
internal class MapLibreRenderedLabelQuery internal constructor(private val native: MapLibreLabelNative) : RenderedLabelQuery {
    constructor(map: () -> MapLibreMap?) : this(ProductionMapLibreLabelNative(map))

    override fun query(screen: PointF): RenderedLabelQueryResult {
        if (!native.isReady()) return RenderedLabelQueryResult.NotReady
        return try {
            val tap = native.tap(screen)
            val camera = native.camera()
            val rect = RectF(screen.x - 12, screen.y - 12, screen.x + 12, screen.y + 12)
            val candidates = MapLabelLayers.selectable.flatMap { layer ->
                val sourceLayer = native.sourceLayer(layer) ?: return@flatMap emptyList()
                native.query(rect, layer).map { feature ->
                    RenderedLabelCandidate(layer, sourceLayer, feature.properties, feature.latitude, feature.longitude, tap.latitude, tap.longitude, camera.latitude ?: tap.latitude, camera.longitude ?: tap.longitude, camera.zoom)
                }
            }
            RenderedLabelQueryResult.Ready(candidates)
        } catch (_: Exception) { RenderedLabelQueryResult.NotReady }
    }
}
private class ProductionMapLibreLabelNative(private val map: () -> MapLibreMap?) : MapLibreLabelNative {
    private fun current(): MapLibreMap = map() ?: throw IllegalStateException("Map is not ready")
    override fun isReady() = map()?.style != null
    override fun tap(screen: PointF) = current().projection.fromScreenLocation(screen)
    override fun camera() = current().cameraPosition.let { LatLngCamera(it.target?.latitude, it.target?.longitude, it.zoom) }
    override fun sourceLayer(layerId: String): String? = when (val layer = current().style?.getLayer(layerId)) {
        is SymbolLayer -> layer.sourceLayer
        is CircleLayer -> layer.sourceLayer
        else -> null
    }
    override fun query(rect: RectF, layerId: String): List<MapLibreRenderedFeature> = current().queryRenderedFeatures(rect, layerId).map { feature ->
        val properties = feature.properties()?.entrySet()?.associate { (key, value) ->
            key to when {
                value == null || value.isJsonNull -> null
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> value.asString
                value.isJsonPrimitive && value.asJsonPrimitive.isBoolean -> value.asBoolean
                value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> value.asNumber
                else -> value.toString()
            }
        }.orEmpty()
        val geometry = feature.geometry() as? org.maplibre.geojson.Point
        MapLibreRenderedFeature(properties, geometry?.latitude(), geometry?.longitude())
    }
}class FakeRenderedLabelQuery(var result: RenderedLabelQueryResult = RenderedLabelQueryResult.Ready(emptyList())) : RenderedLabelQuery { override fun query(screen: PointF) = result }

sealed interface RenderedLabelResolution {
    data class Unique(val entity: SemanticEntity) : RenderedLabelResolution
    data class Ambiguous(val candidates: List<SemanticEntity>) : RenderedLabelResolution
    data object NoMatch : RenderedLabelResolution
    data object Unsupported : RenderedLabelResolution
}

/** Authoritative resolver. A name is never enough: contextual fallback requires place source, exact inferred type, a point, and a uniquely reliable score. */
class RenderedLabelResolver(private val semantic: SemanticEntityLookup) {
    suspend fun resolve(labels: List<RenderedLabelCandidate>): RenderedLabelResolution = withContext(Dispatchers.Default) {
        if (labels.isEmpty()) return@withContext RenderedLabelResolution.NoMatch
        val resolved = labels.map { resolveOne(it) }
        val direct = resolved.filterIsInstance<RenderedLabelResolution.Unique>().map { it.entity }.distinctBy { it.type to it.id }
        if (direct.size == 1) return@withContext RenderedLabelResolution.Unique(direct.single())
        if (direct.size > 1) return@withContext RenderedLabelResolution.Ambiguous(direct)
        val ambiguous = resolved.filterIsInstance<RenderedLabelResolution.Ambiguous>().flatMap { it.candidates }.distinctBy { it.type to it.id }
        when { ambiguous.size == 1 -> RenderedLabelResolution.Unique(ambiguous.single()); ambiguous.isNotEmpty() -> RenderedLabelResolution.Ambiguous(ambiguous); resolved.all { it is RenderedLabelResolution.Unsupported } -> RenderedLabelResolution.Unsupported; else -> RenderedLabelResolution.NoMatch }
    }
    private suspend fun resolveOne(label: RenderedLabelCandidate): RenderedLabelResolution {
        val expected = MapLabelLayers.entityType(label.layerId) ?: return RenderedLabelResolution.Unsupported
        if (label.sourceLayer != "place") return RenderedLabelResolution.Unsupported
        // Numbers are deliberately rejected for IDs/source keys: MapLibre JSON may lose integer precision.
        val directType = label.string("waypoint_entity_type") ?: label.string("entity_type")
        val directId = label.string("waypoint_entity_id") ?: label.string("entity_id")
        if (directType != null || directId != null) {
            if (directType == null || directId == null || parseType(directType) != expected || !isStableId(directId)) return RenderedLabelResolution.Unsupported
            return semantic.find(expected, directId)?.takeIf { compatible(it, label, expected) }?.let(RenderedLabelResolution::Unique) ?: RenderedLabelResolution.NoMatch
        }
        label.string("source_key")?.let { key ->
            if (!isStableId(key)) return RenderedLabelResolution.Unsupported
            return semantic.find(expected, key)?.takeIf { compatible(it, label, expected) }?.let(RenderedLabelResolution::Unique) ?: RenderedLabelResolution.NoMatch
        }
        val name = label.string("name") ?: label.string("name:latin") ?: return RenderedLabelResolution.NoMatch
        val pointLat = label.latitude ?: return RenderedLabelResolution.NoMatch
        val pointLon = label.longitude ?: return RenderedLabelResolution.NoMatch
        val candidates = semantic.search(name, label.cameraLatitude, label.cameraLongitude, 40).filter { it.type == expected && compatible(it, label, expected) }
        val ranked = candidates.map { it to confidence(it, name, label.string("name_en") ?: label.string("name:en"), pointLat, pointLon) }.filter { it.second >= 90 }.sortedWith(compareByDescending<Pair<SemanticEntity, Int>> { it.second }.thenBy { it.first.id })
        if (ranked.isEmpty()) return RenderedLabelResolution.NoMatch
        if (ranked.size == 1 || ranked[0].second - ranked[1].second >= 15) return RenderedLabelResolution.Unique(ranked[0].first)
        return RenderedLabelResolution.Ambiguous(ranked.takeWhile { ranked[0].second - it.second < 15 }.map { it.first })
    }
    private fun confidence(entity: SemanticEntity, local: String, english: String?, lat: Double, lon: Double): Int {
        val localExact = SemanticEntityRepository.normalize(entity.localName) == SemanticEntityRepository.normalize(local)
        val englishExact = english != null && entity.englishName?.let { SemanticEntityRepository.normalize(it) == SemanticEntityRepository.normalize(english) } == true
        if (!localExact && !englishExact) return 0
        val distance = distanceMeters(lat, lon, entity.latitude, entity.longitude)
        return (if (localExact) 100 else 94) + (if (distance < 1_000) 20 else if (distance < 25_000) 8 else 0) + (entity.importance.coerceAtMost(1_000_000).toInt() / 100_000)
    }
    private fun compatible(entity: SemanticEntity, label: RenderedLabelCandidate, expected: GeographicEntityType): Boolean {
        if (entity.type != expected) return false
        val clazz = label.string("class") ?: return true
        return when (expected) { GeographicEntityType.SETTLEMENT -> clazz in setOf("city", "town", "village", "hamlet", "isolated_dwelling"); GeographicEntityType.ADMIN_REGION -> clazz == "state"; GeographicEntityType.COUNTRY -> clazz == "country"; GeographicEntityType.WORLD_REGION -> false }
    }
    private fun RenderedLabelCandidate.string(key: String): String? = properties[key] as? String
    private fun parseType(value: String) = when (value.lowercase()) { "country", "nation" -> GeographicEntityType.COUNTRY; "admin_region", "admin", "state" -> GeographicEntityType.ADMIN_REGION; "settlement", "city", "town", "village" -> GeographicEntityType.SETTLEMENT; "world_region" -> GeographicEntityType.WORLD_REGION; else -> null }
    private fun isStableId(value: String) = value.length in 1..256 && value.all { it.isLetterOrDigit() || it in ":._-/" }
    private fun distanceMeters(a: Double, b: Double, c: Double?, d: Double?): Double { if (c == null || d == null) return Double.POSITIVE_INFINITY; val x = Math.toRadians(c-a); val y = Math.toRadians(d-b); val h = kotlin.math.sin(x/2)*kotlin.math.sin(x/2)+kotlin.math.cos(Math.toRadians(a))*kotlin.math.cos(Math.toRadians(c))*kotlin.math.sin(y/2)*kotlin.math.sin(y/2); return 6_371_000*2*kotlin.math.asin(kotlin.math.sqrt(h)) }
}