package com.example.waypoint.core.geometry

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewportTest {
    @Test fun antimeridianProducesTwoLongitudeRanges() {
        val bounds = GeographicBounds(170.0, -10.0, -170.0, 10.0)
        assertEquals(2, bounds.longitudeClauses().size)
    }
}
