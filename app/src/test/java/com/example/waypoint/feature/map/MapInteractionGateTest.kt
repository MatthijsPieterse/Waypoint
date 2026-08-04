package com.example.waypoint.feature.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapInteractionGateTest {
    @Test fun delayedTapCannotSurviveNewTapSearchOrDismissal() {
        val gate = MapInteractionGate()
        val first = gate.beginTap()
        val second = gate.beginTap()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
        gate.supersede() // search selection or sheet dismissal
        assertFalse(gate.isCurrent(second))
    }
}