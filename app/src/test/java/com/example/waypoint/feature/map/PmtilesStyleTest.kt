package com.example.waypoint.feature.map

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PmtilesStyleTest {
    private val asset = File("src/main/assets/${PmtilesStyle.ASSET}")
    private val style get() = JsonParser.parseString(asset.readText()).asJsonObject
    private val supported = listOf("boundary", "landcover", "park", "place", "transportation", "transportation_name", "water", "water_name", "waterway")
    private val unsupported = listOf("building", "landuse", "aeroway", "poi", "aerodrome_label", "mountain_peak", "housenumber")
    private fun layers() = style.getAsJsonArray("layers").map { it.asJsonObject }
    private fun layer(id: String): JsonObject = layers().single { it.get("id").asString == id }

    @Test fun activeStyleIsBundledAndOffline() {
        assertTrue(asset.isFile)
        assertEquals(PmtilesStyle.URI_TOKEN, style.getAsJsonObject("sources").getAsJsonObject(PmtilesStyle.SOURCE).get("url").asString)
        assertFalse(asset.readText().contains("http://"))
        assertFalse(asset.readText().contains("https://"))
    }
    @Test fun activeStyleUsesEveryFormat4VectorSourceLayer() {
        val used = layers().mapNotNull { it.get("source-layer")?.asString }.toSet()
        assertTrue(used.containsAll(supported))
    }
    @Test fun activeStyleDoesNotRequireUnsupportedFormat4VectorSourceLayers() {
        val used = layers().mapNotNull { it.get("source-layer")?.asString }.toSet()
        assertTrue(unsupported.none(used::contains))
    }
    @Test fun settlementDotsUseOnlyPmtilesPlaceFeaturesAndAreSelectable() {
        val dot = layer("place-settlement-dot")
        assertEquals("circle", dot.get("type").asString)
        assertEquals("place", dot.get("source-layer").asString)
        assertTrue(dot.get("filter").toString().contains("isolated_dwelling"))
        assertTrue(MapLabelLayers.settlements.contains("place-settlement-dot"))
    }
    @Test fun countryAndAdminHierarchyMatchesInspectedPlaceContract() {
        fun filter(id: String) = layer(id).get("filter").toString()
        assertEquals(1, layer("place-country-1").get("minzoom").asInt)
        assertEquals(1, layer("place-continent").get("maxzoom").asInt)
        assertTrue(filter("place-country-1").contains("country"))
        assertTrue(filter("place-country-1").contains("rank"))
        assertFalse(filter("place-country-1").contains("iso_a2"))
        assertTrue(filter("place-country-2").contains("rank"))
        assertTrue(filter("place-country-3").contains("rank"))
        assertTrue(filter("place-state-major").contains("state"))
        assertEquals("place", layer("place-country-1").get("source-layer").asString)
        assertEquals("place", layer("place-state-major").get("source-layer").asString)
        assertEquals(100, layer("place-country-1").getAsJsonObject("layout").get("symbol-sort-key").asInt)
        assertEquals(20, layer("place-state-major").getAsJsonObject("layout").get("symbol-sort-key").asInt)
        assertFalse(layer("place-state-major").getAsJsonObject("layout").get("text-allow-overlap").asBoolean)
        assertTrue(MapLabelLayers.countries.contains("place-country-1"))
        assertTrue(MapLabelLayers.administrative.containsAll(setOf("place-state-major", "place-state")))
        assertTrue(setOf("place-city", "place-town", "place-village", "place-settlement-dot").all { id -> layers().any { it.get("id").asString == id } })
    }
    @Test fun styleKeepsRequiredMapOrdering() {
        val ordered = layers().mapNotNull { it.get("source-layer")?.asString }
        assertTrue(ordered.indexOf("water") < ordered.indexOf("transportation"))
        assertTrue(ordered.indexOf("landcover") < ordered.indexOf("transportation"))
    }
}