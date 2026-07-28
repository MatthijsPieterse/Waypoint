package com.example.waypoint.core.database.world

import android.database.sqlite.SQLiteDatabase
import java.io.File

class WorldDatabaseValidator {
    fun validate(file: File, format4: Boolean = false, fullIntegrity: Boolean = false): WorldDatabaseDiagnostics {
        if (file.length() < 4_096L) throw WorldDatabaseException("Selected file is too small to be a world database.")
        file.inputStream().use { input -> if (String(input.readNBytes(16)) != "SQLite format 3\u0000") throw WorldDatabaseException("Selected file is not a SQLite database.") }
        val started = System.nanoTime()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val required = if (format4) setOf("metadata", "nation", "admin_regions", "settlements", "search_entities", "search_entities_fts", "world_region") else setOf("metadata", "nation", "admin_regions", "settlements", "water_features", "river_features", "landcover_features", "search_entities", "search_entities_fts", "v_geography_summary")
            val found = db.rawQuery("SELECT name FROM sqlite_master WHERE type IN ('table','view')", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
            if (!found.containsAll(required)) throw WorldDatabaseException("Database is missing required objects: ${(required - found).joinToString()}")
            if (format4 && setOf("water_features", "river_features", "landcover_features").any(found::contains)) throw WorldDatabaseException("Mobile runtime database unexpectedly contains visual WKB tables.")
            if (fullIntegrity) {
                fun check(pragma: String) = db.rawQuery("PRAGMA $pragma", null).use { c -> if (!c.moveToFirst() || c.getString(0) != "ok") throw WorldDatabaseException("SQLite $pragma failed.") }
                check("integrity_check"); check("quick_check")
                db.rawQuery("PRAGMA foreign_key_check", null).use { c -> if (c.moveToFirst()) throw WorldDatabaseException("SQLite foreign_key_check failed.") }
            }
            val metadata = db.rawQuery("SELECT key,value FROM metadata", null).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
            val version = metadata["database_version"] ?: throw WorldDatabaseException("Database metadata has no database_version.")
            val counts = if (format4) emptyMap() else db.rawQuery("SELECT entity_type,entity_count FROM v_geography_summary", null).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0),c.getLong(1)) } }
            return WorldDatabaseDiagnostics(version, file.length(), counts, (System.nanoTime()-started)/1_000_000, "imported", metadata["pipeline_version"])
        }
    }
}
