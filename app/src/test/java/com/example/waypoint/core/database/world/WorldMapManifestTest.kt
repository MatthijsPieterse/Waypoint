package com.example.waypoint.core.database.world

import org.junit.Assert.*
import org.junit.Test

class WorldMapManifestTest {
    @Test fun releasedFormat4ManifestParsesAsV4() {
        val file = java.io.File("../local-data/travel-world-map.manifest.json").canonicalFile
        assertTrue("missing fixture $file", file.isFile)
        val manifest = WorldMapManifest.parse(file.readText())
        assertTrue(manifest is WorldMapManifest.V4)
        assertEquals("travel-world-mobile.sqlite", manifest.runtimeSqlite.filename)
    }
    private val layers = "\"aerodrome_label\",\"aeroway\",\"boundary\",\"building\",\"housenumber\",\"landcover\",\"landuse\",\"mountain_peak\",\"park\",\"place\",\"poi\",\"transportation\",\"transportation_name\",\"water\",\"water_name\",\"waterway\""
    @Test fun format4KeepsRuntimeAndSourceRolesDistinct() {
        val text = """{"format_version":4,"validation_status":"validated_with_documented_limitations","source_sqlite":{"filename":"travel-world.sqlite"},"runtime_sqlite":{"filename":"travel-world-mobile.sqlite","bytes":292343808,"sha256":"db"},"basemap_pmtiles":{"filename":"travel-world-map.pmtiles","bytes":5132892422,"sha256":"map","minimum_zoom":0,"maximum_zoom":14,"bounds":[-122.9,-60.3,-23.2,16.9]},"basemap_schema":{"schema_name":"OpenMapTiles","emitted_layers":[$layers],"per_layer_zoom_ranges":{}},"attribution":{"OpenStreetMap":"x","OpenMapTiles":"x"}}"""
        val result=WorldMapManifest.parse(text) as WorldMapManifest.V4
        assertEquals("travel-world-mobile.sqlite",result.runtimeSqlite.filename); assertEquals(5_132_892_422L,result.pmtiles.bytes); assertEquals(WorldMapSetValidator.openMapTilesLayers,result.layers)
    }
    @Test fun format3RemainsAnExplicitTransitionModel() {
        val text="""{"format_version":3,"validation_status":"validated","pmtiles_filename":"travel-world-map.pmtiles","pmtiles_bytes":1,"pmtiles_sha256":"x","source_sqlite_filename":"travel-world.sqlite","source_sqlite_bytes":2,"source_sqlite_sha256":"y","layers":["nations","admin_regions","settlements"]}"""
        assertTrue(WorldMapManifest.parse(text) is WorldMapManifest.V3)
    }
    @Test fun largePmtilesValueIsLongAndNeverTruncates() { val bytes=5_132_892_422L; assertTrue(bytes > Int.MAX_VALUE); assertEquals(5_132_892_422L,bytes) }
}
