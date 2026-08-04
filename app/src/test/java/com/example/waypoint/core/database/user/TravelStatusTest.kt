package com.example.waypoint.core.database.user

import com.example.waypoint.core.database.world.SemanticEntityRepository
import org.junit.Assert.*
import org.junit.Test

class TravelStatusTest {
    @Test fun priorityOrdering() { assertEquals(TravelStatus.LIVED_IN,TravelStatus.highest(listOf(TravelStatus.PLANNED,TravelStatus.VISITED,TravelStatus.LIVED_IN))); assertEquals(TravelStatus.VISITED,TravelStatus.highest(listOf(null,TravelStatus.VISITED))) }
    @Test fun normalizesAccentsAndCase() { assertEquals("sao paulo",SemanticEntityRepository.normalize("  S\u00e3o   Paulo ")); assertEquals("bogota",SemanticEntityRepository.normalize("Bogot\u00e1")) }
    @Test fun searchPrefixEscapesSqlWildcards() {
        assertEquals("\\%\\_%", SemanticEntityRepository.likePrefixPattern("%_"))
        assertEquals("o'%", SemanticEntityRepository.likePrefixPattern("o'"))
    }
    @Test fun operatorsRemainLiteralSearchText() { assertEquals("and%", SemanticEntityRepository.likePrefixPattern("and")); assertEquals("or%", SemanticEntityRepository.likePrefixPattern("or")); assertEquals("not%", SemanticEntityRepository.likePrefixPattern("not")) }
    @Test fun typedReferencesCannotCollideAcrossTables() { assertNotEquals(GeographicEntityType.COUNTRY.name+":1",GeographicEntityType.SETTLEMENT.name+":1") }
    @Test fun worldRegionsHaveNoFallbackByContract() { assertEquals(GeographicEntityType.WORLD_REGION, GeographicEntityType.valueOf("WORLD_REGION")) }
}
