package com.example.waypoint.feature.map

import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.world.SemanticEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticNavigationTest {
    private fun e(type: GeographicEntityType, lat: Double? = 4.6, lon: Double? = -74.1) = SemanticEntity(type, "id", "Name", null, null, "", lat, lon)
    @Test fun countryAndAdminUseGeometryBounds() {
        val bounds = SemanticBounds(-80.0, -10.0, -60.0, 10.0)
        assertEquals(bounds, SemanticNavigation.target(e(GeographicEntityType.COUNTRY), bounds)!!.bounds)
        assertEquals(bounds, SemanticNavigation.target(e(GeographicEntityType.ADMIN_REGION), bounds)!!.bounds)
    }
    @Test fun datelineBoundsRemainCrossingAndMissingGeometryUsesSemanticCoordinate() {
        val crossing = SemanticBounds.fromCoordinates(listOf(179.0 to -2.0, -179.0 to 2.0))!!
        assertTrue(crossing.crossesDateline)
        val fallback = SemanticNavigation.target(e(GeographicEntityType.COUNTRY), null)!!
        assertEquals(-74.1, fallback.longitude, 0.0)
        assertEquals(11.5, SemanticNavigation.target(e(GeographicEntityType.SETTLEMENT), null)!!.zoom, 0.0)
    }
}