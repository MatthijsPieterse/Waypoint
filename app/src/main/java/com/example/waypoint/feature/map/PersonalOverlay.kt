package com.example.waypoint.feature.map

import android.content.Context
import android.content.SharedPreferences
import com.example.waypoint.core.database.user.EffectiveStatusSnapshot
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.TravelStatus
import com.example.waypoint.core.database.user.UserDatabase
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.geometry.GeoJsonFeature
import com.example.waypoint.core.geometry.GeoJsonFeatureCollectionWriter
import com.example.waypoint.core.geometry.GeoJsonGeometry
import com.example.waypoint.core.geometry.GeometryDecodeResult
import com.example.waypoint.core.geometry.WkbGeometryDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext

/** One visual vocabulary for fills, pins, clusters, legend, and accessibility text. */
data class StatusVisual(val status: TravelStatus, val label: String, val color: String, val cue: String, val priority: Int)
object StatusVisuals {
    val planned = StatusVisual(TravelStatus.PLANNED, "Planned", "#2563EB", "map pin", 1)
    val visited = StatusVisual(TravelStatus.VISITED, "Visited", "#7C3AED", "map pin", 2)
    val livedIn = StatusVisual(TravelStatus.LIVED_IN, "Lived in", "#EA580C", "map pin", 3)
    val ordered = listOf(livedIn, visited, planned)
    fun of(status: TravelStatus?): StatusVisual? = when (status) {
        TravelStatus.PLANNED -> planned
        TravelStatus.VISITED -> visited
        TravelStatus.LIVED_IN -> livedIn
        null -> null
    }
    fun color(status: TravelStatus?): String = of(status)?.color ?: "#00000000"
}

/**
 * Personal symbols share one size curve so they are already recognizable beside the earliest
 * settlement labels, yet remain compact once the map becomes dense.
 */
object PersonalPinStyle {
    fun imageId(status: TravelStatus) = "personal-pin-${status.name.lowercase()}"

    fun sizeAtZoom(zoom: Double): Float = when {
        zoom < 3.0 -> 0.42f
        zoom < 6.0 -> 0.52f
        zoom < 9.0 -> 0.64f
        zoom < 13.0 -> 0.72f
        else -> 0.78f
    }
}
/** Semantic SQLite exposes only type and population for settlement importance. */
data class SettlementPinMetadata(val type: String?, val population: Long?)

/**
 * Keep the semantic band for diagnostics and future styling, but give every marked place the
 * same intentionally early map presence. Clustering controls broad-view density.
 */
enum class SettlementPinBand(val key: String, val firstVisibleZoom: Double) {
    METRO("metro", 3.0),
    CITY("city", 3.0),
    TOWN("town", 3.0),
    VILLAGE("village", 3.0),
    SMALL("small", 3.0),
}

/** Closest deterministic approximation of the PMTiles hierarchy from semantic SQLite metadata. */
object SettlementPinVisibility {
    const val BAND_PROPERTY = "pin_band"
    const val FIRST_VISIBLE_ZOOM_PROPERTY = "first_visible_zoom"
    private const val METRO_POPULATION = 500_000L
    private const val CITY_POPULATION = 100_000L
    private const val TOWN_POPULATION = 10_000L
    private const val VILLAGE_POPULATION = 1_000L

    fun band(metadata: SettlementPinMetadata?): SettlementPinBand {
        val type = metadata?.type?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')
        val population = metadata?.population ?: 0L
        return when (type) {
            "city" -> if (population >= METRO_POPULATION) SettlementPinBand.METRO else SettlementPinBand.CITY
            "town", "suburb" -> SettlementPinBand.TOWN
            "village", "neighbourhood", "neighborhood" -> SettlementPinBand.VILLAGE
            "hamlet", "isolated_dwelling" -> SettlementPinBand.SMALL
            else -> when {
                population >= METRO_POPULATION -> SettlementPinBand.METRO
                population >= CITY_POPULATION -> SettlementPinBand.CITY
                population >= TOWN_POPULATION -> SettlementPinBand.TOWN
                population >= VILLAGE_POPULATION -> SettlementPinBand.VILLAGE
                else -> SettlementPinBand.SMALL
            }
        }
    }

    fun visibleAt(band: SettlementPinBand, zoom: Double): Boolean = zoom >= band.firstVisibleZoom
}
data class PersonalOverlayPreferences(
    val worldRegions: Boolean = false,
    val countries: Boolean = true,
    val adminRegions: Boolean = true,
    val settlementPins: Boolean = true,
    val clustering: Boolean = true,
)

/** Central zoom policy. A small handoff avoids a gap without broad three-level overlap. */
object OverlayZoomPolicy {
    const val WORLD_MAX = 3.8
    const val COUNTRY_MIN = 1.0
    const val COUNTRY_MAX = 6.8
    const val ADMIN_MIN = 6.5
    const val ADMIN_MAX = 9.4
    fun visible(type: GeographicEntityType, zoom: Double, preferences: PersonalOverlayPreferences): Boolean = when (type) {
        GeographicEntityType.WORLD_REGION -> preferences.worldRegions && zoom <= WORLD_MAX
        GeographicEntityType.COUNTRY -> preferences.countries && zoom in COUNTRY_MIN..COUNTRY_MAX
        GeographicEntityType.ADMIN_REGION -> preferences.adminRegions && zoom in ADMIN_MIN..ADMIN_MAX
        GeographicEntityType.SETTLEMENT -> preferences.settlementPins
    }
}

class PersonalOverlayPreferenceStore(context: Context) {
    private val prefs = context.getSharedPreferences("personal_map_overlays", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> state.value = read() }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }
    val flow: Flow<PersonalOverlayPreferences> = state
    fun update(transform: (PersonalOverlayPreferences) -> PersonalOverlayPreferences) {
        val next = transform(read())
        prefs.edit().putBoolean(WORLD, next.worldRegions).putBoolean(COUNTRIES, next.countries)
            .putBoolean(ADMINS, next.adminRegions).putBoolean(PINS, next.settlementPins)
            .putBoolean(CLUSTERING, next.clustering).apply()
    }
    private fun read() = PersonalOverlayPreferences(
        worldRegions = prefs.getBoolean(WORLD, false), countries = prefs.getBoolean(COUNTRIES, true),
        adminRegions = prefs.getBoolean(ADMINS, true), settlementPins = prefs.getBoolean(PINS, true),
        clustering = prefs.getBoolean(CLUSTERING, true),
    )
    private companion object { const val WORLD="world"; const val COUNTRIES="countries"; const val ADMINS="admins"; const val PINS="pins"; const val CLUSTERING="clustering" }
}

data class PersonalOverlayState(
    val worldRegions: String = EMPTY_GEOJSON,
    val countries: String = EMPTY_GEOJSON,
    val adminRegions: String = EMPTY_GEOJSON,
    val settlements: String = EMPTY_GEOJSON,
    val preferences: PersonalOverlayPreferences = PersonalOverlayPreferences(),
    val geometryIssue: String? = null,
) { companion object { const val EMPTY_GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}" } }

/**
 * Small, cancellable overlay source builder. It observes Room effective statuses and only asks the
 * immutable semantic database for geometry belonging to currently marked country/admin entities.
 */
class PersonalOverlayRepository(
    private val userDatabase: UserDatabase,
    private val world: WorldDatabaseRepository,
    private val preferences: PersonalOverlayPreferenceStore,
) {
    private var cacheIdentity: String? = null
    private val geometryCache = mutableMapOf<Pair<GeographicEntityType, String>, GeoJsonGeometry>()

    fun updatePreferences(transform: (PersonalOverlayPreferences) -> PersonalOverlayPreferences) = preferences.update(transform)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<PersonalOverlayState> = combine(
        userDatabase.userDataDao().observeEffectiveStatusSnapshots(), preferences.flow,
    ) { statuses, prefs -> statuses to prefs }.mapLatest { (statuses, prefs) -> build(statuses, prefs) }

    private suspend fun build(rows: List<EffectiveStatusSnapshot>, prefs: PersonalOverlayPreferences): PersonalOverlayState = withContext(Dispatchers.IO) {
        val valid = rows.filter { it.effectiveStatus != null }.distinctBy { it.entityType to it.entityId }
        val countries = polygonFeatures(valid.filter { it.entityType == GeographicEntityType.COUNTRY && it.availableInActivePackage })
        val admins = polygonFeatures(valid.filter { it.entityType == GeographicEntityType.ADMIN_REGION && it.availableInActivePackage })
        val settlementRows = valid.filter { it.entityType == GeographicEntityType.SETTLEMENT }
        val settlementMetadata = loadSettlementMetadata(settlementRows.map { it.entityId })

        val pins = settlementRows.asSequence().mapNotNull { row ->
            row.latitude?.takeIf { it in -90.0..90.0 }?.let { lat ->
                row.longitude?.takeIf { it in -180.0..180.0 }?.let { lon ->
                    val visual = StatusVisuals.of(row.effectiveStatus) ?: return@let null
                    val metadata = settlementMetadata[row.entityId]
                    GeoJsonFeature(
                        GeoJsonGeometry.PointGeometry(com.example.waypoint.core.geometry.GeoCoordinate(lon, lat)),
                        props(row, visual, metadata),
                    )
                }
            }
        }.toList()
        PersonalOverlayState(
            countries = GeoJsonFeatureCollectionWriter.write(countries),
            adminRegions = GeoJsonFeatureCollectionWriter.write(admins),
            settlements = GeoJsonFeatureCollectionWriter.write(pins),
            preferences = prefs,
            // The supplied catalogue contains keys and membership only, not authoritative polygon geometry.
            geometryIssue = "World-region fills need an authoritative offline geometry asset; country and administrative overlays remain available.",
        )
    }

    private suspend fun polygonFeatures(rows: List<EffectiveStatusSnapshot>): List<GeoJsonFeature> {
        val loaded = loadGeometries(rows.firstOrNull()?.entityType ?: return emptyList(), rows.map { it.entityId })
        return rows.mapNotNull { row -> loaded[row.entityId]?.let { geometry ->
            StatusVisuals.of(row.effectiveStatus)?.let { GeoJsonFeature(geometry, props(row, it)) }
        } }
    }

    private fun props(row: EffectiveStatusSnapshot, visual: StatusVisual, settlement: SettlementPinMetadata? = null): Map<String, String?> = buildMap {
        put("entity_type", row.entityType.name)
        put("entity_id", row.entityId)
        put("status", visual.status.name)
        put("status_priority", visual.priority.toString())
        put("color", visual.color)
        if (row.entityType == GeographicEntityType.SETTLEMENT) {
            val band = SettlementPinVisibility.band(settlement)
            put(SettlementPinVisibility.BAND_PROPERTY, band.key)
            put(SettlementPinVisibility.FIRST_VISIBLE_ZOOM_PROPERTY, band.firstVisibleZoom.toString())
            put("settlement_type", settlement?.type)
            put("population", settlement?.population?.toString())
        }
    }

    private fun loadSettlementMetadata(ids: List<String>): Map<String, SettlementPinMetadata> {
        if (ids.isEmpty()) return emptyMap()
        val db = world.databaseOrNull() ?: return emptyMap()
        val unique = ids.distinct()
        val placeholders = unique.joinToString(",") { "?" }
        val result = mutableMapOf<String, SettlementPinMetadata>()
        db.rawQuery(
            "SELECT source_key, settlement_type, population FROM settlements WHERE source_key IN ($placeholders)",
            unique.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result[cursor.getString(0)] = SettlementPinMetadata(
                    type = if (cursor.isNull(1)) null else cursor.getString(1),
                    population = if (cursor.isNull(2)) null else cursor.getLong(2),
                )
            }
        }
        return result
    }
    private fun loadGeometries(type: GeographicEntityType, ids: List<String>): Map<String, GeoJsonGeometry> {
        if (ids.isEmpty()) return emptyMap()
        val db = world.databaseOrNull() ?: return emptyMap()
        val identity = db.path
        if (identity != cacheIdentity) { geometryCache.clear(); cacheIdentity = identity }
        val missing = ids.distinct().filter { type to it !in geometryCache }
        if (missing.isNotEmpty()) {
            val table = if (type == GeographicEntityType.COUNTRY) "nation" else "admin_regions"
            val placeholders = missing.joinToString(",") { "?" }
            val roleFilter = if (type == GeographicEntityType.ADMIN_REGION) " AND (region_role IS NULL OR region_role <> 'coverage_helper')" else ""
            db.rawQuery("SELECT source_key, geometry_wkb FROM $table WHERE source_key IN ($placeholders)$roleFilter", missing.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0)
                    when (val decoded = WkbGeometryDecoder.decode(if (cursor.isNull(1)) null else cursor.getBlob(1))) {
                        is GeometryDecodeResult.Success -> geometryCache[type to key] = decoded.geometry
                        is GeometryDecodeResult.Failure -> Unit // nonfatal: the mark and status stay intact in Room
                    }
                }
            }
        }
        return ids.associateWith { geometryCache[type to it] }.filterValues { it != null }.mapValues { it.value!! }
    }
}
