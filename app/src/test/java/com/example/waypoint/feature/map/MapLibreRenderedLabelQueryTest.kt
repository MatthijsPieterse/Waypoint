package com.example.waypoint.feature.map

import android.graphics.PointF
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.android.geometry.LatLng

class MapLibreRenderedLabelQueryTest {
    @Test fun queriesOnlyConfiguredReadyLayersAndPreservesFeatureContext() {
        val native = RecordingNative().apply {
            availableLayers = MapLabelLayers.selectable.toSet() - "place-town"
            results["place-city"] = listOf(MapLibreRenderedFeature(mapOf("source_key" to "city-a", "population" to 42), 1.5, 2.5))
        }
        val result = MapLibreRenderedLabelQuery(native).query(PointF(100f, 50f))

        val ready = result as RenderedLabelQueryResult.Ready
        assertEquals(MapLabelLayers.selectable.toSet() - "place-town", native.queried.toSet())
        assertTrue(native.queried.none { it == "road-label" || it == "waterway-label" })
        val candidate = ready.candidates.single()
        assertEquals("place-city", candidate.layerId)
        assertEquals("place", candidate.sourceLayer)
        assertEquals("city-a", candidate.properties["source_key"])
        assertEquals(42, candidate.properties["population"])
        assertEquals(1.5, candidate.latitude)
        assertEquals(2.5, candidate.longitude)
        assertEquals(10.0, candidate.tapLatitude, 0.0)
        assertEquals(20.0, candidate.tapLongitude, 0.0)
        assertEquals(30.0, candidate.cameraLatitude, 0.0)
        assertEquals(40.0, candidate.cameraLongitude, 0.0)
    }

    @Test fun unavailableStyleAndNativeExceptionsAreNonfatal() {
        val notReady = RecordingNative().apply { ready = false }
        assertEquals(RenderedLabelQueryResult.NotReady, MapLibreRenderedLabelQuery(notReady).query(PointF()))
        val throwing = RecordingNative().apply { throwOnQuery = true }
        assertEquals(RenderedLabelQueryResult.NotReady, MapLibreRenderedLabelQuery(throwing).query(PointF()))
    }

    private class RecordingNative : MapLibreLabelNative {
        var ready = true
        var throwOnQuery = false
        var availableLayers = MapLabelLayers.selectable.toSet()
        val queried = mutableListOf<String>()
        val results = mutableMapOf<String, List<MapLibreRenderedFeature>>()
        override fun isReady() = ready
        override fun tap(screen: PointF) = LatLng(10.0, 20.0)
        override fun camera() = LatLngCamera(30.0, 40.0, 6.0)
        override fun sourceLayer(layerId: String) = layerId.takeIf(availableLayers::contains)?.let { "place" }
        override fun query(rect: RectF, layerId: String): List<MapLibreRenderedFeature> {
            if (throwOnQuery) throw IllegalStateException("native failure")
            queried += layerId
            return results[layerId].orEmpty()
        }
    }
}
