package com.example.waypoint.feature.map

import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.TravelStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalOverlayTest {
    @Test fun visual_contract_uses_priority_color_and_non_color_cues() {
        assertEquals(3, StatusVisuals.of(TravelStatus.LIVED_IN)?.priority)
        assertEquals("#7C3AED", StatusVisuals.color(TravelStatus.VISITED))
        assertEquals("#EA580C", StatusVisuals.color(TravelStatus.LIVED_IN))
        assertEquals(listOf("Lived in", "Visited", "Planned"), StatusVisuals.ordered.map { it.label })
        assertEquals(listOf("map pin", "map pin", "map pin"), StatusVisuals.ordered.map { it.cue })
        assertEquals(3, StatusVisuals.ordered.map { it.color }.distinct().size)
    }

    @Test fun pin_image_identifiers_match_every_status_and_are_offline_stable() {
        assertEquals("personal-pin-planned", PersonalPinStyle.imageId(TravelStatus.PLANNED))
        assertEquals("personal-pin-visited", PersonalPinStyle.imageId(TravelStatus.VISITED))
        assertEquals("personal-pin-lived_in", PersonalPinStyle.imageId(TravelStatus.LIVED_IN))
    }

    @Test fun personal_pins_scale_conservatively_as_zoom_increases() {
        assertTrue(PersonalPinStyle.sizeAtZoom(0.0) < PersonalPinStyle.sizeAtZoom(8.0))
        assertTrue(PersonalPinStyle.sizeAtZoom(8.0) < PersonalPinStyle.sizeAtZoom(14.0))
        assertEquals(0.42f, PersonalPinStyle.sizeAtZoom(0.0))
        assertEquals(0.78f, PersonalPinStyle.sizeAtZoom(14.0))
    }
    @Test fun settlement_pin_bands_follow_type_then_population() {
        assertEquals(SettlementPinBand.METRO, SettlementPinVisibility.band(SettlementPinMetadata("city", 500_000)))
        assertEquals(SettlementPinBand.CITY, SettlementPinVisibility.band(SettlementPinMetadata("city", 499_999)))
        assertEquals(SettlementPinBand.TOWN, SettlementPinVisibility.band(SettlementPinMetadata("town", null)))
        assertEquals(SettlementPinBand.VILLAGE, SettlementPinVisibility.band(SettlementPinMetadata("village", null)))
        assertEquals(SettlementPinBand.SMALL, SettlementPinVisibility.band(SettlementPinMetadata("hamlet", null)))
    }

    @Test fun settlement_pin_band_has_a_deterministic_missing_metadata_fallback() {
        assertEquals(SettlementPinBand.SMALL, SettlementPinVisibility.band(null))
        assertEquals(SettlementPinBand.CITY, SettlementPinVisibility.band(SettlementPinMetadata(null, 100_000)))
    }

    @Test fun settlement_pin_band_visibility_has_exact_boundaries() {
        SettlementPinBand.values().forEach { band ->
            assertEquals(3.0, band.firstVisibleZoom, 0.0)
            assertFalse(SettlementPinVisibility.visibleAt(band, band.firstVisibleZoom - 0.001))
            assertTrue(SettlementPinVisibility.visibleAt(band, band.firstVisibleZoom))
            assertTrue(SettlementPinVisibility.visibleAt(band, band.firstVisibleZoom + 0.001))
        }
    }

    @Test fun pin_layer_contract_has_one_layer_per_band_and_source_mode() {
        assertEquals(SettlementPinBand.values().size, PersonalPinLayerContract.clusteredPinLayers.size)
        assertEquals(SettlementPinBand.values().size, PersonalPinLayerContract.rawPinLayers.size)
        assertEquals(SettlementPinBand.values().size * 2, PersonalPinLayerContract.allPinLayers.size)
        assertTrue(PersonalPinLayerContract.allPinLayers.distinct().size == PersonalPinLayerContract.allPinLayers.size)
        assertEquals("personal-settlements-source", PersonalPinLayerContract.CLUSTER_SOURCE)
        assertEquals("personal-settlements-raw-source", PersonalPinLayerContract.RAW_SOURCE)
        assertEquals(22, PersonalPinLayerContract.CLUSTER_MAX_ZOOM)
        assertEquals(28, PersonalPinLayerContract.CLUSTER_RADIUS_PX)
    }

    @Test fun raw_pins_remain_visible_when_clustering_is_enabled() {
        assertTrue(PersonalPinRenderPolicy.showRawPins(true))
        assertTrue(PersonalPinRenderPolicy.showClusters(true, true))
        assertFalse(PersonalPinRenderPolicy.showClusters(true, false))
        assertFalse(PersonalPinRenderPolicy.showRawPins(false))
    }
    @Test fun country_fill_begins_at_the_continent_to_country_label_transition() {
        assertEquals(1.0, OverlayZoomPolicy.COUNTRY_MIN, 0.0)
        val prefs = PersonalOverlayPreferences()
        assertFalse(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, .999, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, 1.0, prefs))
    }
    @Test fun null_status_is_unmarked() {
        assertNull(StatusVisuals.of(null))
        assertEquals("#00000000", StatusVisuals.color(null))
    }

    @Test fun zoom_ranges_have_handoffs_without_three_level_overlap() {
        val prefs = PersonalOverlayPreferences(worldRegions = true)
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.WORLD_REGION, 3.6, prefs))
        assertFalse(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, 0.99, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, 1.0, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, 3.6, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.ADMIN_REGION, 6.6, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, 6.6, prefs))
        assertFalse(OverlayZoomPolicy.visible(GeographicEntityType.WORLD_REGION, 6.6, prefs))
        assertFalse(OverlayZoomPolicy.visible(GeographicEntityType.ADMIN_REGION, 10.0, prefs))
    }

    @Test fun camera_padding_centres_the_unobstructed_map_below_the_search_card() {
        assertEquals(84, MapCameraViewport.topPaddingPx(1f))
        assertEquals(252, MapCameraViewport.topPaddingPx(3f))
    }
    @Test fun initial_camera_priority_keeps_session_and_explicit_targets_over_location() {
        val explicit = CameraTarget(1.0, 2.0, 3.0)
        val session = CameraTarget(4.0, 5.0, 6.0)
        val restored = CameraTarget(7.0, 8.0, 9.0)
        val location = CameraTarget(10.0, 11.0, 4.5)
        val fallback = CameraTarget(0.0, 0.0, 2.0)
        assertEquals(explicit, InitialCameraPriority.select(explicit, session, restored, location, fallback))
        assertEquals(session, InitialCameraPriority.select(null, session, restored, location, fallback))
        assertEquals(restored, InitialCameraPriority.select(null, null, restored, location, fallback))
        assertEquals(location, InitialCameraPriority.select(null, null, null, location, fallback))
        assertEquals(fallback, InitialCameraPriority.select(null, null, null, null, fallback))
    }
    @Test fun session_camera_retains_exact_user_camera_across_map_recreation() {
        val session = MapSessionCamera()
        val camera = CameraTarget(52.3676, 4.9041, 8.75, bearing = 21.0, tilt = 12.0)
        session.update(camera)
        assertEquals(camera, session.current)
    }
    @Test fun toggles_are_independent_except_pin_visibility() {
        val prefs = PersonalOverlayPreferences(countries = false, adminRegions = true, settlementPins = false, clustering = true)
        assertFalse(OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, 5.0, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.ADMIN_REGION, 7.0, prefs))
        assertFalse(OverlayZoomPolicy.visible(GeographicEntityType.SETTLEMENT, 9.0, prefs))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.SETTLEMENT, -0.01, PersonalOverlayPreferences()))
        assertTrue(OverlayZoomPolicy.visible(GeographicEntityType.SETTLEMENT, 0.0, PersonalOverlayPreferences()))
    }
}
