package com.example.waypoint.core.database.world

import android.database.Cursor
import com.example.waypoint.core.geometry.GeoJsonGeometry
import com.example.waypoint.core.geometry.GeographicBounds
import com.example.waypoint.core.geometry.GeometryDecodeResult
import com.example.waypoint.core.geometry.WkbGeometryDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.time.TimeSource

data class WorldMapFeature(
    val id: Long,
    val layer: String,
    val name: String?,
    val englishName: String?,
    val type: String?,
    val sourceKey: String,
    val geometry: GeoJsonGeometry,
)

data class LayerLoadResult(
    val features: List<WorldMapFeature>,
    val skipped: Int,
    val durationMs: Long,
    val error: String? = null,
    val omittedForPayloadBudget: Int = 0,
)

/**
 * Loads semantic entities that are intentionally stored in the semantic
 * SQLite database.
 *
 * Water, rivers, and landcover are rendered directly from PMTiles and must
 * never be queried from semantic SQLite.
 */
class WorldMapRepository(
    private val worldDatabaseRepository: WorldDatabaseRepository,
) {
    suspend fun loadNations(): LayerLoadResult = loadGeometryLayer(
        layer = "nation",
        sql = """
            SELECT
                id,
                name,
                english_name,
                territory_type,
                source_key,
                geometry_wkb
            FROM nation
            ORDER BY id
        """.trimIndent(),
        maximumWkbBytes = MapSourcePayloadBudget.maximumWkbBytes("nation"),
    )

    suspend fun loadAdminRegions(): LayerLoadResult = loadGeometryLayer(
        layer = "admin_regions",
        sql = """
            SELECT
                id,
                name,
                english_name,
                CAST(admin_level AS TEXT),
                source_key,
                geometry_wkb
            FROM admin_regions
            ORDER BY id
        """.trimIndent(),
        maximumWkbBytes = MapSourcePayloadBudget.maximumWkbBytes(
            "admin_regions",
        ),
    )

    /**
     * Kept temporarily for source compatibility with older map-screen code.
     *
     * These visual layers are now supplied by PMTiles, so this method must not
     * query water_features, river_features, or landcover_features.
     *
     * Remove this method after all obsolete callers have been deleted.
     */
    @Deprecated(
        message = "Water, rivers, and landcover are rendered from PMTiles.",
    )
    @Suppress("UNUSED_PARAMETER")
    suspend fun loadBounded(
        layer: String,
        bounds: GeographicBounds,
        limit: Int,
    ): LayerLoadResult {
        return when (layer) {
            "water",
            "rivers",
            "land_cover",
                -> LayerLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = 0,
            )

            else -> LayerLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = 0,
                error = "Unsupported bounded semantic layer: $layer",
            )
        }
    }

    suspend fun loadSettlements(
        bounds: GeographicBounds,
        limit: Int,
    ): SettlementLoadResult = withContext(Dispatchers.IO) {
        if (limit <= 0) {
            return@withContext SettlementLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = 0,
            )
        }

        val database = worldDatabaseRepository.databaseOrNull()
            ?: return@withContext SettlementLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = 0,
            )

        val index = worldDatabaseRepository.spatialIndexOrNull()
            ?: return@withContext SettlementLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = 0,
            )

        val started = TimeSource.Monotonic.markNow()

        val ids = index.query(
            layer = "settlement",
            bounds = bounds,
            max = limit,
        ).map { candidate ->
            candidate.id
        }

        if (ids.isEmpty()) {
            return@withContext SettlementLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = started.elapsedNow().inWholeMilliseconds,
            )
        }

        val placeholders = ids.joinToString(",") { "?" }

        val sql = """
            SELECT
                s.id,
                s.name,
                s.english_name,
                s.settlement_type,
                s.lat,
                s.lon,
                s.population,
                n.name,
                a.name
            FROM settlements AS s
            LEFT JOIN nation AS n
                ON n.id = s.nation_id
            LEFT JOIN admin_regions AS a
                ON a.id = s.admin_region_id
            WHERE s.id IN ($placeholders)
        """.trimIndent()

        val arguments = ids
            .map(Long::toString)
            .toTypedArray()

        val rows = mutableListOf<SettlementMapFeature>()

        database.rawQuery(
            sql,
            arguments,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                coroutineContext.ensureActive()

                rows += SettlementMapFeature(
                    id = cursor.getLong(0),
                    name = cursor.getString(1),
                    englishName = cursor.getStringOrNull(2),
                    type = cursor.getString(3),
                    latitude = cursor.getDouble(4),
                    longitude = cursor.getDouble(5),
                    population = cursor.getLongOrNull(6),
                    nation = cursor.getStringOrNull(7),
                    adminRegion = cursor.getStringOrNull(8),
                )
            }
        }

        SettlementLoadResult(
            features = rows,
            skipped = 0,
            durationMs = started.elapsedNow().inWholeMilliseconds,
        )
    }

    private suspend fun loadGeometryLayer(
        layer: String,
        sql: String,
        arguments: Array<String> = emptyArray(),
        maximumWkbBytes: Int = Int.MAX_VALUE,
    ): LayerLoadResult = withContext(Dispatchers.IO) {
        val database = worldDatabaseRepository.databaseOrNull()
            ?: return@withContext LayerLoadResult(
                features = emptyList(),
                skipped = 0,
                durationMs = 0,
                error = "World database is not ready",
            )

        val started = TimeSource.Monotonic.markNow()
        val features = mutableListOf<WorldMapFeature>()

        var skipped = 0
        var omitted = 0
        var acceptedWkbBytes = 0

        database.rawQuery(
            sql,
            arguments,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                coroutineContext.ensureActive()

                val geometryWkb = cursor.getBlob(5)

                val exceedsIndividualLimit =
                    geometryWkb.size > maximumWkbBytes

                val exceedsCombinedLimit =
                    acceptedWkbBytes + geometryWkb.size > maximumWkbBytes

                if (exceedsIndividualLimit || exceedsCombinedLimit) {
                    omitted += 1
                    continue
                }

                acceptedWkbBytes += geometryWkb.size

                when (
                    val decoded = WkbGeometryDecoder.decode(geometryWkb)
                ) {
                    is GeometryDecodeResult.Success -> {
                        features += WorldMapFeature(
                            id = cursor.getLong(0),
                            layer = layer,
                            name = cursor.getStringOrNull(1),
                            englishName = cursor.getStringOrNull(2),
                            type = cursor.getStringOrNull(3),
                            sourceKey = cursor.getString(4),
                            geometry = decoded.geometry,
                        )
                    }

                    is GeometryDecodeResult.Failure -> {
                        skipped += 1
                    }
                }
            }
        }

        LayerLoadResult(
            features = features,
            skipped = skipped,
            durationMs = started.elapsedNow().inWholeMilliseconds,
            omittedForPayloadBudget = omitted,
        )
    }
}

/**
 * Conservative payload ceilings for semantic geometry loaded into GeoJSON
 * sources. PMTiles-only visual layers are intentionally absent.
 */
private object MapSourcePayloadBudget {
    fun maximumWkbBytes(layer: String): Int = when (layer) {
        "nation" -> 3 * 1024 * 1024
        "admin_regions" -> 4 * 1024 * 1024
        else -> 4 * 1024 * 1024
    }
}

data class SettlementMapFeature(
    val id: Long,
    val name: String,
    val englishName: String?,
    val type: String,
    val latitude: Double,
    val longitude: Double,
    val population: Long?,
    val nation: String?,
    val adminRegion: String?,
)

data class SettlementLoadResult(
    val features: List<SettlementMapFeature>,
    val skipped: Int,
    val durationMs: Long,
)

private fun Cursor.getStringOrNull(index: Int): String? =
    if (isNull(index)) null else getString(index)

private fun Cursor.getLongOrNull(index: Int): Long? =
    if (isNull(index)) null else getLong(index)