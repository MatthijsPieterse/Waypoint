package com.example.waypoint.core.status

import com.example.waypoint.core.database.user.TravelStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusRulesTest {
    @Test fun priorityAndSiblingReductionAreDeterministic() {
        assertEquals(TravelStatus.LIVED_IN, StatusRules.effective(null, null, listOf(TravelStatus.PLANNED, TravelStatus.VISITED, TravelStatus.LIVED_IN)))
        assertEquals(TravelStatus.VISITED, StatusRules.effective(null, null, listOf(TravelStatus.PLANNED, TravelStatus.VISITED)))
        assertEquals(TravelStatus.PLANNED, StatusRules.effective(null, null, listOf(TravelStatus.PLANNED)))
        assertNull(StatusRules.effective(null, null, emptyList()))
    }

    @Test fun fallbackRestoresAfterHigherChildIsCleared() {
        assertEquals(TravelStatus.LIVED_IN, StatusRules.effective(TravelStatus.PLANNED, null, listOf(TravelStatus.LIVED_IN)))
        assertEquals(TravelStatus.PLANNED, StatusRules.effective(TravelStatus.PLANNED, null, emptyList()))
    }

    @Test fun historyFloorsAndMessagesPreventLowering() {
        assertEquals(TravelStatus.VISITED, StatusRules.historyFloor(true, false))
        assertEquals(TravelStatus.LIVED_IN, StatusRules.historyFloor(true, true))
        assertTrue(StatusRules.cannotLowerMessage(TravelStatus.PLANNED, TravelStatus.VISITED)!!.contains("recorded visit"))
        assertTrue(StatusRules.cannotLowerMessage(TravelStatus.VISITED, TravelStatus.LIVED_IN)!!.contains("residence"))
    }

    @Test fun derivedFallbackExplanationRetainsFallback() {
        assertTrue(StatusRules.derivedExplanation(TravelStatus.LIVED_IN, TravelStatus.PLANNED, null, "Amsterdam")!!.contains("fallback"))
    }
}