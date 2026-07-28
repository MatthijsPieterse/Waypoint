package com.example.waypoint.core.database.world

import android.database.Cursor
import com.example.waypoint.core.geometry.GeoJsonGeometry
import com.example.waypoint.core.geometry.GeometryDecodeResult
import com.example.waypoint.core.geometry.WkbGeometryDecoder
import com.example.waypoint.core.geometry.GeographicBounds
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

class WorldMapRepository(private val worldDatabaseRepository: WorldDatabaseRepository) {
    suspend fun loadNations(): LayerLoadResult = load(
        "nation",
        "SELECT id,name,english_name,territory_type,source_key,geometry_wkb FROM nation ORDER BY id",
        maximumWkbBytes = MapSourcePayloadBudget.maximumWkbBytes("nation"),
    )
    suspend fun loadAdminRegions(): LayerLoadResult = load(
        "admin_regions",
        "SELECT id,name,english_name,CAST(admin_level AS TEXT),source_key,geometry_wkb FROM admin_regions ORDER BY id",
        maximumWkbBytes = MapSourcePayloadBudget.maximumWkbBytes("admin_regions"),
    )

    suspend fun loadBounded(layer: String, bounds: GeographicBounds, limit: Int): LayerLoadResult {
        val index=worldDatabaseRepository.spatialIndexOrNull() ?: return LayerLoadResult(emptyList(),0,0,"Spatial index unavailable")
        val key=when(layer){"water"->"water";"rivers"->"river";"land_cover"->"landcover";else->error("Unsupported")}; val ids=index.query(key,bounds,limit).map{it.id}; if(ids.isEmpty())return LayerLoadResult(emptyList(),0,0)
        val table=when(key){"water"->"water_features";"river"->"river_features";else->"landcover_features"}
        return loadByIds(
            layer = layer,
            table = table,
            ids = ids,
            maximumWkbBytes = MapSourcePayloadBudget.maximumWkbBytes(layer),
        )
    }

    suspend fun loadSettlements(bounds: GeographicBounds, limit: Int): SettlementLoadResult = withContext(Dispatchers.Default) {
        val database = worldDatabaseRepository.databaseOrNull() ?: return@withContext SettlementLoadResult(emptyList(), 0, 0); val index=worldDatabaseRepository.spatialIndexOrNull()?:return@withContext SettlementLoadResult(emptyList(),0,0)
        val start = TimeSource.Monotonic.markNow()
        val ids=index.query("settlement",bounds,limit).map{it.id}; if(ids.isEmpty())return@withContext SettlementLoadResult(emptyList(),0,start.elapsedNow().inWholeMilliseconds); val args=ids.map(Long::toString).toTypedArray(); val sql = "SELECT s.id,s.name,s.english_name,s.settlement_type,s.lat,s.lon,s.population,n.name,a.name FROM settlements s LEFT JOIN nation n ON n.id=s.nation_id LEFT JOIN admin_regions a ON a.id=s.admin_region_id WHERE s.id IN (${ids.joinToString(","){ "?" }})"
        val rows = mutableListOf<SettlementMapFeature>()
        database.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                coroutineContext.ensureActive()
                rows += SettlementMapFeature(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getDouble(4), cursor.getDouble(5), cursor.getLongOrNull(6), cursor.getString(7), cursor.getString(8))
            }
        }
        SettlementLoadResult(rows, 0, start.elapsedNow().inWholeMilliseconds)
    }

    private suspend fun load(
        layer: String,
        sql: String,
        args: Array<String> = emptyArray(),
        maximumWkbBytes: Int = Int.MAX_VALUE,
    ): LayerLoadResult = withContext(Dispatchers.Default) {
        val database = worldDatabaseRepository.databaseOrNull() ?: return@withContext LayerLoadResult(emptyList(), 0, 0, "World database is not ready")
        val start = TimeSource.Monotonic.markNow()
        val features = mutableListOf<WorldMapFeature>()
        var skipped = 0
        var omitted = 0
        var wkbBytes = 0
        database.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                coroutineContext.ensureActive()
                val blob = cursor.getBlob(5)
                if (blob.size > maximumWkbBytes || wkbBytes + blob.size > maximumWkbBytes) {
                    omitted++
                    continue
                }
                wkbBytes += blob.size
                when (val decoded = WkbGeometryDecoder.decode(blob)) {
                    is GeometryDecodeResult.Success -> features += WorldMapFeature(cursor.getLong(0), layer, cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4), decoded.geometry)
                    is GeometryDecodeResult.Failure -> skipped++
                }
            }
        }
        LayerLoadResult(features, skipped, start.elapsedNow().inWholeMilliseconds, omittedForPayloadBudget = omitted)
    }

    /**
     * MapLibre's GeoJSON source API requires one in-memory payload. Keep the input WKB bounded
     * before decoding so one unusually detailed layer cannot allocate hundreds of MiB on device.
     */
    private suspend fun loadByIds(
        layer: String,
        table: String,
        ids: List<Long>,
        maximumWkbBytes: Int,
    ): LayerLoadResult = withContext(Dispatchers.Default) {
        val database = worldDatabaseRepository.databaseOrNull()
            ?: return@withContext LayerLoadResult(emptyList(), 0, 0, "World database is not ready")
        val start = TimeSource.Monotonic.markNow()
        val features = ArrayList<WorldMapFeature>()
        var skipped = 0
        var omitted = 0
        var wkbBytes = 0
        ids.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            coroutineContext.ensureActive()
            val placeholders = chunk.joinToString(",") { "?" }
            val sql = "SELECT id,name,NULL,feature_type,source_key,geometry_wkb FROM $table WHERE id IN ($placeholders)"
            database.rawQuery(sql, chunk.map(Long::toString).toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) {
                    coroutineContext.ensureActive()
                    val blob = cursor.getBlob(5)
                    if (blob.size > maximumWkbBytes || wkbBytes + blob.size > maximumWkbBytes) {
                        omitted++
                        continue
                    }
                    wkbBytes += blob.size
                    when (val decoded = WkbGeometryDecoder.decode(blob)) {
                        is GeometryDecodeResult.Success -> features += WorldMapFeature(
                            cursor.getLong(0), layer, cursor.getString(1), cursor.getString(2),
                            cursor.getString(3), cursor.getString(4), decoded.geometry,
                        )
                        is GeometryDecodeResult.Failure -> skipped++
                    }
                }
            }
        }
        LayerLoadResult(features, skipped, start.elapsedNow().inWholeMilliseconds, omittedForPayloadBudget = omitted)
    }
}

/** Conservative payload ceilings for the initial GeoJSON-based renderer. */
private object MapSourcePayloadBudget {
    fun maximumWkbBytes(layer: String): Int = when (layer) {
        "nation" -> 3 * 1024 * 1024
        "admin_regions" -> 4 * 1024 * 1024
        "rivers" -> 3 * 1024 * 1024
        "water", "land_cover" -> 2 * 1024 * 1024
        else -> 4 * 1024 * 1024
    }
}

private const val SQLITE_BIND_CHUNK_SIZE = 400

data class SettlementMapFeature(val id: Long, val name: String, val englishName: String?, val type: String, val latitude: Double, val longitude: Double, val population: Long?, val nation: String?, val adminRegion: String?)
data class SettlementLoadResult(val features: List<SettlementMapFeature>, val skipped: Int, val durationMs: Long)
private fun Cursor.getLongOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)
