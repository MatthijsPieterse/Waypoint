package com.example.waypoint.core.database.world

import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import java.io.File

object SemanticSchemaContracts {
    /** Semantic artifact version, distinct from SQLite PRAGMA user_version. */
    const val ARTIFACT_VERSION = "0.4.0"
    const val SQLITE_SCHEMA_VERSION = 4
    const val SQLITE_APPLICATION_ID = 1_415_404_098 // TWDB

    val requiredColumns = mapOf(
        "metadata" to setOf("key", "value"),
        "world_region" to setOf(
            "id",
            "name",
            "normalized_name",
        ),
        "nation" to setOf(
            "id",
            "source_key",
            "name",
            "normalized_name",
            "english_name",
            "world_region_id",
            "geometry_wkb",
        ),
        "admin_regions" to setOf(
            "id",
            "source_key",
            "name",
            "normalized_name",
            "english_name",
            "world_region_id",
            "nation_id",
            "geometry_wkb",
        ),
        "settlements" to setOf(
            "id",
            "source_key",
            "name",
            "normalized_name",
            "english_name",
            "world_region_id",
            "nation_id",
            "admin_region_id",
            "lat",
            "lon",
        ),
        "search_entities" to setOf(
            "entity_type",
            "entity_id",
            "source_key",
            "name",
            "normalized_name",
            "search_text",
            "world_region_id",
            "nation_id",
            "admin_region_id",
            "lat",
            "lon",
        ),
    )

    val requiredIndexes = mapOf(
        "search_entities" to setOf(
            "idx_search_entities_name",
            "idx_search_entities_type",
        ),
    )
}

class WorldDatabaseValidator {
    fun validate(
        file: File,
        fullIntegrity: Boolean = false,
    ): WorldDatabaseDiagnostics {
        if (file.length() < 4_096L) {
            throw WorldDatabaseException(
                "Wrong file selected: it is too small to be a semantic SQLite database.",
            )
        }

        file.inputStream().use {
            if (String(it.readHeader(16)) != "SQLite format 3\u0000") {
                throw WorldDatabaseException(
                    "Wrong file selected: it is not a SQLite database.",
                )
            }
        }

        val started = System.nanoTime()

        try {
            SQLiteDatabase.openDatabase(
                file.path,
                null,
                SQLiteDatabase.OPEN_READONLY,
            ).use { db ->
                val tables = db.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type IN ('table','view')",
                    null,
                ).use { cursor ->
                    buildSet {
                        while (cursor.moveToNext()) {
                            add(cursor.getString(0))
                        }
                    }
                }

                if ("metadata" !in tables) {
                    throw WorldDatabaseException(
                        "Missing required semantic table: metadata.",
                    )
                }

                val metadata = db.rawQuery(
                    "SELECT key,value FROM metadata",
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

                val version = metadata["database_version"]
                    ?: throw WorldDatabaseException(
                        "Missing required semantic metadata: database_version.",
                    )

                if (version != SemanticSchemaContracts.ARTIFACT_VERSION) {
                    throw WorldDatabaseException(
                        "Unsupported semantic database_version '$version'. " +
                                "Expected ${SemanticSchemaContracts.ARTIFACT_VERSION}.",
                    )
                }

                val applicationId = pragmaLong(db, "application_id")
                if (applicationId != SemanticSchemaContracts.SQLITE_APPLICATION_ID.toLong()) throw WorldDatabaseException("Unsupported SQLite application_id $applicationId. Expected ${SemanticSchemaContracts.SQLITE_APPLICATION_ID} (TWDB).")
                val userVersion = pragmaLong(db, "user_version")
                if (userVersion != SemanticSchemaContracts.SQLITE_SCHEMA_VERSION.toLong()) throw WorldDatabaseException("Unsupported SQLite user_version $userVersion. Expected ${SemanticSchemaContracts.SQLITE_SCHEMA_VERSION}.")

                SemanticSchemaContracts.requiredColumns.forEach { (table, required) ->
                    if (table !in tables) {
                        throw WorldDatabaseException(
                            "Missing required semantic table: $table.",
                        )
                    }

                    val found = db.rawQuery(
                        "PRAGMA table_info($table)",
                        null,
                    ).use { cursor ->
                        buildSet {
                            while (cursor.moveToNext()) {
                                add(
                                    cursor.getString(
                                        cursor.getColumnIndexOrThrow("name"),
                                    ),
                                )
                            }
                        }
                    }

                    val missing = required - found
                    if (missing.isNotEmpty()) {
                        throw WorldDatabaseException(
                            "Missing required column in semantic table $table: " +
                                    missing.joinToString() +
                                    ".",
                        )
                    }
                }

                SemanticSchemaContracts.requiredIndexes.forEach { (table, required) ->
                    val found = db.rawQuery(
                        "PRAGMA index_list($table)",
                        null,
                    ).use { cursor ->
                        buildSet {
                            while (cursor.moveToNext()) {
                                add(
                                    cursor.getString(
                                        cursor.getColumnIndexOrThrow("name"),
                                    ),
                                )
                            }
                        }
                    }

                    val missing = required - found
                    if (missing.isNotEmpty()) {
                        throw WorldDatabaseException(
                            "Missing required semantic index on $table: " +
                                    missing.joinToString() +
                                    ".",
                        )
                    }
                }

                if (fullIntegrity) {
                    integrity(db)
                }

                // Count only the semantic tables that are part of schema-v4.
                // Do not query v_geography_summary because older copies of that
                // view may still reference removed PMTiles-only feature tables.
                val counts = buildMap {
                    put("world_region", countRows(db, "world_region"))
                    put("nation", countRows(db, "nation"))
                    put("admin_regions", countRows(db, "admin_regions"))
                    put("settlements", countRows(db, "settlements"))
                    put("search_entities", countRows(db, "search_entities"))
                }

                return WorldDatabaseDiagnostics(
                    version,
                    file.length(),
                    counts,
                    (System.nanoTime() - started) / 1_000_000,
                    "semantic-$version",
                    metadata["pipeline_version"],
                )
            }
        } catch (e: WorldDatabaseException) {
            throw e
        } catch (e: SQLException) {
            throw WorldDatabaseException(
                "Corrupt SQLite database: ${e.message}",
                e,
            )
        }
    }

    private fun countRows(
        db: SQLiteDatabase,
        table: String,
    ): Long {
        return db.rawQuery(
            "SELECT COUNT(*) FROM $table",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }

    private fun pragmaLong(db: SQLiteDatabase, pragma: String): Long = db.rawQuery("PRAGMA $pragma", null).use { cursor ->
        if (!cursor.moveToFirst()) throw WorldDatabaseException("SQLite PRAGMA $pragma returned no value.")
        cursor.getLong(0)
    }

    private fun integrity(db: SQLiteDatabase) {
        fun check(name: String) {
            db.rawQuery(
                "PRAGMA $name",
                null,
            ).use { cursor ->
                if (!cursor.moveToFirst() || cursor.getString(0) != "ok") {
                    throw WorldDatabaseException(
                        "Corrupt SQLite database: PRAGMA $name failed.",
                    )
                }
            }
        }

        check("integrity_check")
        check("quick_check")

        db.rawQuery(
            "PRAGMA foreign_key_check",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                throw WorldDatabaseException(
                    "Corrupt SQLite database: foreign-key check failed.",
                )
            }
        }
    }
}