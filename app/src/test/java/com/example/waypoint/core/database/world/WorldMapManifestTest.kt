package com.example.waypoint.core.database.world

import org.junit.Assert.*
import org.junit.Test

class WorldMapManifestTest {
    private val layers = "\"boundary\",\"landcover\",\"park\",\"place\",\"transportation\",\"transportation_name\",\"water\",\"water_name\",\"waterway\""
    private fun v4(format: Int = 4, consumer: Int = 4) = """{"format_version":$format,"validation_status":"validated","runtime_sqlite":{"filename":"any.sqlite","bytes":4096,"sha256":"db","database_version":"0.4.0","schema_version":4,"application_id":1415404098},"basemap_pmtiles":{"filename":"any.pmtiles","bytes":8,"sha256":"map","pmtiles_version":3},"basemap_schema":{"schema_name":"OpenMapTiles","emitted_layers":[$layers]},"attribution":{"OpenStreetMap":"x","OpenMapTiles":"x"},"database_schema":{"consumer_compatibility_version":$consumer},"package":{"min_zoom":0,"max_zoom":14},"bounds":[-180,-90,180,90]}"""
    @Test fun validFormat4ManifestParsesWithoutLocalData() {
        val manifest = WorldMapManifest.parse(v4()) as WorldMapManifest.V4
        assertEquals("any.sqlite", manifest.runtimeSqlite.filename)
        assertEquals(WorldMapSetValidator.openMapTilesLayers, manifest.layers)
        assertEquals(4, manifest.consumerCompatibilityVersion)
        assertEquals("0.4.0", manifest.semanticArtifactVersion)
        assertEquals(4, manifest.semanticSchemaVersion)
        assertEquals(1415404098, manifest.semanticApplicationId)
        assertEquals(3, manifest.pmtilesVersion)
    }
    @Test fun unsupportedFormatIsRejected() {
        assertThrows(WorldDatabaseException::class.java) { WorldMapManifest.parse(v4(format = 5)) }
    }
    @Test fun format3RemainsAnExplicitTransitionModel() {
        val text="""{"format_version":3,"validation_status":"validated","pmtiles_filename":"map.pmtiles","pmtiles_bytes":1,"pmtiles_sha256":"x","source_sqlite_filename":"world.sqlite","source_sqlite_bytes":2,"source_sqlite_sha256":"y","layers":["nations","admin_regions","settlements"]}"""
        assertTrue(WorldMapManifest.parse(text) is WorldMapManifest.V3)
    }
}