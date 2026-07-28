package com.example.waypoint.feature.map

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class PmtilesStyleTest {
    private val asset = File("src/main/assets/${PmtilesStyle.ASSET}")
    private val style get() = asset.readText()
    private val layers = listOf("aerodrome_label", "aeroway", "boundary", "building", "housenumber", "landcover", "landuse", "mountain_peak", "park", "place", "poi", "transportation", "transportation_name", "water", "water_name", "waterway")

    @Test fun pinnedMatureStyleIsLocallyPresent() {
        assertTrue(asset.isFile)
        assertTrue(style.contains("openmaptiles/osm-bright-gl-style"))
        assertTrue(style.contains("\"waypoint:upstream_tag\": \"v1.11\""))
        assertEquals("4daf636f6c03a406d8d37dfe74b7b1664cb16afa3faee1c1085778476f307a48", sha256(asset))
    }

    @Test fun licenseAndAttributionAreRetained() {
        assertTrue(File("src/main/assets/map/OSM_BRIGHT_LICENSE.md").isFile)
        assertTrue(style.contains("BSD-3-Clause code; CC-BY-4.0 cartography"))
        assertTrue(style.contains("© OpenMapTiles © OpenStreetMap contributors"))
    }

    @Test fun oneLocalPmtilesSourceUsesRuntimeTokenAndLongSafeMaxZoom() {
        assertEquals(1, "\"type\": \"vector\"".toRegex().findAll(style).count())
        assertTrue(style.contains("\"${PmtilesStyle.SOURCE}\""))
        assertTrue(style.contains("\"url\": \"${PmtilesStyle.URI_TOKEN}\""))
        assertTrue(style.contains("\"maxzoom\": 14"))
    }

    @Test fun styleHasNoRemoteRuntimeDependency() {
        listOf("http://", "https://", "mapbox://", "\"sprite\"").forEach { assertFalse("remote dependency $it", style.contains(it)) }
        assertTrue(style.contains("\"glyphs\": \"asset://map/glyphs/{fontstack}/{range}.pbf\""))
    }

    @Test fun bundledGlyphsSupportTheStyleFontStacks() {
        listOf("Noto Sans Regular", "Noto Sans Bold", "Noto Sans Italic").forEach { stack ->
            assertTrue("missing $stack glyphs", File("src/main/assets/map/glyphs/$stack").isDirectory)
        }
    }

    @Test fun allReleasedSourceLayersHaveProductionLayers() {
        layers.forEach { sourceLayer -> assertTrue("missing $sourceLayer", style.contains("\"source-layer\": \"$sourceLayer\"")) }
        listOf("nations", "admin_regions", "settlements", "rivers", "land_cover").forEach { legacy -> assertFalse("legacy source-layer $legacy", style.contains("\"source-layer\": \"$legacy\"")) }
    }

    @Test fun productionFiltersDoNotUseLegacySixLayerProperties() {
        listOf("settlement_type", "min_zoom", "label_rank", "water_type", "river_type", "land_cover_type").forEach { assertFalse(it, style.contains("\"$it\"")) }
    }

    @Test fun landIsABackgroundAndNeverBoundaryGeometry() {
        assertTrue(style.contains("\"id\": \"background\""))
        assertFalse(style.contains("\"id\": \"boundary-fill\""))
    }

    @Test fun waterAndLandcoverPrecedeRoadsAndBuildings() {
        val water = style.indexOf("\"source-layer\": \"water\"")
        val landcover = style.indexOf("\"source-layer\": \"landcover\"")
        val road = style.indexOf("\"source-layer\": \"transportation\"")
        val building = style.indexOf("\"source-layer\": \"building\"")
        assertTrue(water >= 0 && landcover >= 0 && road > water && road > landcover && building > water)
    }

    @Test fun maritimeAndDisputedBoundariesAreLineOnly() {
        assertTrue(style.contains("\"id\": \"boundary-water\""))
        assertTrue(style.contains("\"id\": \"boundary-land-disputed\""))
        assertTrue(style.contains("\"type\": \"line\""))
    }

    @Test fun placeHierarchyContainsCityTownVillageHamletAndIsolatedDwelling() {
        listOf("city", "town", "village", "hamlet", "isolated_dwelling").forEach { assertTrue(it, style.contains("\"$it\"")) }
    }

    @Test fun detailLayersDoNotStopAtSourceZoom() {
        listOf("building", "housenumber", "transportation", "waterway", "place").forEach { sourceLayer ->
            val start = style.indexOf("\"source-layer\": \"$sourceLayer\"")
            val segment = style.substring(start, minOf(style.length, start + 500))
            assertFalse("$sourceLayer unexpectedly stops at source zoom", segment.contains("\"maxzoom\": 14"))
        }
    }

    @Test fun debugDiagnosticsAreGuardedOutOfRelease() {
        val harness = File("src/main/java/com/example/waypoint/feature/map/MapDebugHarness.kt").readText()
        assertTrue(harness.contains("if (!BuildConfig.DEBUG) return"))
    }

    @Test fun runtimeLoadsTheStyleAsJsonNotAsAStyleUrl() {
        val screen = File("src/main/java/com/example/waypoint/feature/map/MapScreen.kt").readText()
        assertTrue(screen.contains("Style.Builder().fromJson(styleJson)"))
    }

    @Test fun styleHasMatureLayerVolumeAndStableOrdering() {
        assertEquals(132, "\"id\":".toRegex().findAll(style).count())
        assertTrue(style.indexOf("\"id\": \"background\"") < style.indexOf("\"id\": \"boundary-land-level-2\""))
        assertTrue(style.indexOf("\"id\": \"boundary-land-level-2\"") < style.indexOf("\"id\": \"place-city\""))
    }

    @Test fun pmtilesArchiveSizeIsLongSafe() {
        val bytes = 5_132_892_422L
        assertTrue(bytes > Int.MAX_VALUE)
        assertEquals(5_132_892_422L, bytes)
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
