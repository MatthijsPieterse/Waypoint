package com.example.waypoint.core.database.world

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import com.example.waypoint.core.geometry.GeographicBounds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

data class SpatialIndexProgress(
    val layer: String,
    val processed: Long,
    val total: Long,
)

data class SpatialCandidate(
    val id: Long,
    val importance: Double,
    val type: String? = null,
    val population: Long? = null,
)

/**
 * Rebuildable app-owned spatial index.
 *
 * The imported semantic database remains read-only.
 *
 * Water, rivers, and landcover are rendered from PMTiles and are intentionally
 * not read from or duplicated from the semantic SQLite database.
 */
class WorldMapSpatialIndex(
    directory: File,
) {
    private val file = File(directory, INDEX_FILE_NAME)
    private val part = File(directory, "$INDEX_FILE_NAME.part")

    fun isValid(identity: String): Boolean = runCatching {
        SQLiteDatabase.openDatabase(
            file.path,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { database ->
            val metadata = database.rawQuery(
                """
                SELECT key, value
                FROM metadata
                WHERE key IN (
                    'source_identity',
                    'schema_version',
                    'complete'
                )
                """.trimIndent(),
                null,
            ).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        put(
                            cursor.getString(0),
                            cursor.getString(1),
                        )
                    }
                }
            }

            metadata["source_identity"] == identity &&
                    metadata["schema_version"] == INDEX_SCHEMA_VERSION &&
                    metadata["complete"] == "true"
        }
    }.getOrDefault(false)

    /**
     * Queries the app-owned settlement index.
     *
     * Other visual feature classes are supplied by PMTiles and therefore have
     * no semantic SQLite spatial-index table.
     */
    fun query(
        layer: String,
        bounds: GeographicBounds,
        max: Int,
    ): List<SpatialCandidate> {
        if (layer != SETTLEMENT_LAYER || max <= 0) {
            return emptyList()
        }

        val results = linkedMapOf<Long, SpatialCandidate>()
        val epsilon = 0.0001

        SQLiteDatabase.openDatabase(
            file.path,
            null,
            SQLiteDatabase.OPEN_READONLY,
        ).use { database ->
            bounds.longitudeClauses().forEach { longitudeRange ->
                val sql = """
                    SELECT
                        r.id,
                        m.importance,
                        m.type,
                        m.population
                    FROM settlement_rtree AS r
                    JOIN settlement_meta AS m
                        ON m.id = r.id
                    WHERE r.min_lon <= ?
                      AND r.max_lon >= ?
                      AND r.min_lat <= ?
                      AND r.max_lat >= ?
                    ORDER BY
                        m.importance DESC,
                        r.id
                    LIMIT ?
                """.trimIndent()

                val arguments = arrayOf(
                    (longitudeRange.endInclusive + epsilon).toString(),
                    (longitudeRange.start - epsilon).toString(),
                    (bounds.north + epsilon).toString(),
                    (bounds.south - epsilon).toString(),
                    max.toString(),
                )

                database.rawQuery(sql, arguments).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)

                        if (id !in results) {
                            results[id] = SpatialCandidate(
                                id = id,
                                importance = cursor.getDouble(1),
                                type = cursor.getStringOrNull(2),
                                population = cursor.getLongOrNull(3),
                            )
                        }
                    }
                }
            }
        }

        return results.values.take(max)
    }

    suspend fun build(
        source: File,
        identity: String,
        progress: (SpatialIndexProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (part.exists() && !part.delete()) {
            throw WorldDatabaseException(
                "Could not remove the unfinished map spatial index.",
            )
        }

        val index = SQLiteDatabase.openOrCreateDatabase(part, null)

        try {
            // journal_mode returns a row on Android SQLite, so use rawQuery.
            index.rawQuery(
                "PRAGMA journal_mode=OFF",
                null,
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                }
            }

            index.execSQL("PRAGMA synchronous=OFF")

            index.execSQL(
                """
                CREATE TABLE metadata(
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                )
                """.trimIndent(),
            )

            val indexType = createSettlementIndexTables(index)

            SQLiteDatabase.openDatabase(
                source.path,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { sourceDatabase ->
                populateSettlements(
                    source = sourceDatabase,
                    index = index,
                    progress = progress,
                )
            }

            index.execSQL(
                "INSERT INTO metadata(key, value) VALUES(?, ?)",
                arrayOf("schema_version", INDEX_SCHEMA_VERSION),
            )
            index.execSQL(
                "INSERT INTO metadata(key, value) VALUES(?, ?)",
                arrayOf("source_identity", identity),
            )
            index.execSQL(
                "INSERT INTO metadata(key, value) VALUES(?, ?)",
                arrayOf("index_type", indexType),
            )
            index.execSQL(
                "INSERT INTO metadata(key, value) VALUES(?, ?)",
                arrayOf("complete", "true"),
            )
        } catch (error: Exception) {
            part.delete()
            throw error
        } finally {
            index.close()
        }

        if (file.exists() && !file.delete()) {
            part.delete()
            throw WorldDatabaseException(
                "Could not replace the previous map spatial index.",
            )
        }

        if (!part.renameTo(file)) {
            part.delete()
            throw WorldDatabaseException(
                "Could not finalize map spatial index.",
            )
        }
    }

    private fun createSettlementIndexTables(
        index: SQLiteDatabase,
    ): String {
        val rtreeCreated = runCatching {
            index.execSQL(
                """
                CREATE VIRTUAL TABLE settlement_rtree
                USING rtree(
                    id,
                    min_lon,
                    max_lon,
                    min_lat,
                    max_lat
                )
                """.trimIndent(),
            )
        }.isSuccess

        val indexType = if (rtreeCreated) {
            "rtree"
        } else {
            index.execSQL(
                """
                CREATE TABLE settlement_rtree(
                    id INTEGER PRIMARY KEY,
                    min_lon REAL NOT NULL,
                    max_lon REAL NOT NULL,
                    min_lat REAL NOT NULL,
                    max_lat REAL NOT NULL
                )
                """.trimIndent(),
            )

            index.execSQL(
                """
                CREATE INDEX settlement_bbox_lookup
                ON settlement_rtree(
                    min_lon,
                    max_lon,
                    min_lat,
                    max_lat
                )
                """.trimIndent(),
            )

            "bbox-btree"
        }

        index.execSQL(
            """
            CREATE TABLE settlement_meta(
                id INTEGER PRIMARY KEY,
                importance REAL NOT NULL,
                type TEXT,
                population INTEGER
            )
            """.trimIndent(),
        )

        return indexType
    }

    private suspend fun populateSettlements(
        source: SQLiteDatabase,
        index: SQLiteDatabase,
        progress: (SpatialIndexProgress) -> Unit,
    ) {
        val total = source.rawQuery(
            "SELECT COUNT(*) FROM settlements",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getLong(0)
            } else {
                0L
            }
        }

        val spatialInsert = index.compileStatement(
            """
            INSERT INTO settlement_rtree(
                id,
                min_lon,
                max_lon,
                min_lat,
                max_lat
            )
            VALUES(?, ?, ?, ?, ?)
            """.trimIndent(),
        )

        val metadataInsert = index.compileStatement(
            """
            INSERT INTO settlement_meta(
                id,
                importance,
                type,
                population
            )
            VALUES(?, ?, ?, ?)
            """.trimIndent(),
        )

        var processed = 0L

        index.beginTransaction()

        try {
            source.rawQuery(
                """
                SELECT
                    id,
                    lon,
                    lon,
                    lat,
                    lat,
                    settlement_type,
                    population
                FROM settlements
                """.trimIndent(),
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    coroutineContext.ensureActive()

                    val id = cursor.getLong(0)
                    val west = cursor.getDouble(1)
                    val east = cursor.getDouble(2)
                    val south = cursor.getDouble(3)
                    val north = cursor.getDouble(4)
                    val type = cursor.getStringOrNull(5)
                    val population = cursor.getLongOrNull(6)
                    val importance = (population ?: 0L).toDouble()

                    bindSpatialRow(
                        statement = spatialInsert,
                        id = id,
                        west = west,
                        east = east,
                        south = south,
                        north = north,
                    )
                    spatialInsert.executeInsert()

                    metadataInsert.clearBindings()
                    metadataInsert.bindLong(1, id)
                    metadataInsert.bindDouble(2, importance)

                    if (type == null) {
                        metadataInsert.bindNull(3)
                    } else {
                        metadataInsert.bindString(3, type)
                    }

                    if (population == null) {
                        metadataInsert.bindNull(4)
                    } else {
                        metadataInsert.bindLong(4, population)
                    }

                    metadataInsert.executeInsert()

                    processed += 1L

                    if (processed % PROGRESS_INTERVAL == 0L) {
                        progress(
                            SpatialIndexProgress(
                                layer = SETTLEMENT_LAYER,
                                processed = processed,
                                total = total,
                            ),
                        )

                        index.setTransactionSuccessful()
                        index.endTransaction()
                        index.beginTransaction()
                    }
                }
            }

            index.setTransactionSuccessful()
        } finally {
            index.endTransaction()
            spatialInsert.close()
            metadataInsert.close()
        }

        progress(
            SpatialIndexProgress(
                layer = SETTLEMENT_LAYER,
                processed = processed,
                total = total,
            ),
        )
    }

    private fun bindSpatialRow(
        statement: SQLiteStatement,
        id: Long,
        west: Double,
        east: Double,
        south: Double,
        north: Double,
    ) {
        statement.clearBindings()
        statement.bindLong(1, id)
        statement.bindDouble(2, west)
        statement.bindDouble(3, east)
        statement.bindDouble(4, south)
        statement.bindDouble(5, north)
    }

    private companion object {
        const val INDEX_FILE_NAME = "world-map-index.sqlite"
        const val INDEX_SCHEMA_VERSION = "3"
        const val SETTLEMENT_LAYER = "settlement"
        const val PROGRESS_INTERVAL = 10_000L
    }
}

private fun Cursor.getStringOrNull(index: Int): String? =
    if (isNull(index)) null else getString(index)

private fun Cursor.getLongOrNull(index: Int): Long? =
    if (isNull(index)) null else getLong(index)