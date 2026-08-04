package com.example.waypoint.core.database.world

import com.example.waypoint.core.database.user.GeographicEntityType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticSearchRankingTest {
    private fun e(name: String, english: String? = null, type: GeographicEntityType = GeographicEntityType.SETTLEMENT, id: String = name, lat: Double? = 0.0, lon: Double? = 0.0, importance: Long = 0) = SemanticEntity(type, id, name, english, null, "Country", lat, lon, importance)

    @Test fun matchingClassesAreOrderedAndAccentInsensitive() {
        assertEquals(SemanticSearchRanking.TextQuality.EXACT_LOCAL, SemanticSearchRanking.quality(e("Bogot\u00E1"), "Bogot\u00E1"))
        assertEquals(SemanticSearchRanking.TextQuality.EXACT_ENGLISH, SemanticSearchRanking.quality(e("Bogot\u00E1", "Bogota"), "Bogota"))
        assertEquals(SemanticSearchRanking.TextQuality.EXACT_ACCENT, SemanticSearchRanking.quality(e("S\u00E3o Paulo"), "sao paulo"))
        assertEquals(SemanticSearchRanking.TextQuality.PREFIX, SemanticSearchRanking.quality(e("Buenos Aires"), "buen"))
        assertEquals(SemanticSearchRanking.TextQuality.WHOLE_WORD, SemanticSearchRanking.quality(e("San Jos\u00E9"), "jose"))
        assertEquals(SemanticSearchRanking.TextQuality.PARTIAL, SemanticSearchRanking.quality(e("Medell\u00EDn"), "dell"))
    }

    @Test fun comparatorKeepsTextDominantThenUsesViewportDistanceImportanceAndIdentity() {
        val exact = e("Bogota", id = "exact", lat = 40.0, lon = 40.0)
        val partial = e("New Bogota", id = "partial", lat = 0.0, lon = 0.0)
        assertEquals(exact, listOf(partial, exact).sortedWith(SemanticSearchRanking.comparator("bogota", 0.0, 0.0)).first())

        val colombia = e("Bogot\u00E1", "Bogota", id = "co", lat = 4.711, lon = -74.072, importance = 8_000_000)
        val elsewhere = e("Bogota", id = "elsewhere", lat = 52.0, lon = 5.0, importance = 99_000_000)
        val context = SemanticSearchRanking.Context(4.7, -74.1, SemanticSearchRanking.Viewport(3.0, -76.0, 6.0, -72.0))
        assertEquals(colombia, listOf(elsewhere, colombia).sortedWith(SemanticSearchRanking.comparator("bogota", context)).first())

        val nearby = e("Buenos", id = "near", lat = 0.0, importance = 0)
        val distant = e("Buenos", id = "far", lat = 30.0, importance = 999)
        assertEquals(nearby, listOf(distant, nearby).sortedWith(SemanticSearchRanking.comparator("buen", 0.0, 0.0)).first())
        val a = e("Same", id = "a", lat = null, lon = null); val b = e("Same", id = "b", lat = null, lon = null)
        assertEquals(setOf(listOf("a", "b")), (1..10).map { listOf(b, a).sortedWith(SemanticSearchRanking.comparator("same", null, null)).map { x -> x.id } }.toSet())
    }

    @Test fun viewportIsDateLineSafeAndFtsPolicyIsBounded() {
        val dateLine = SemanticSearchRanking.Viewport(-10.0, 170.0, 10.0, -170.0)
        assertTrue(dateLine.contains(0.0, 179.0))
        assertTrue(dateLine.contains(0.0, -179.0))
        assertFalse(dateLine.contains(0.0, 0.0))
        assertEquals("cairo*", SemanticSearchFts.prefixMatchQuery("cairo"))
        assertEquals("the* hague*", SemanticSearchFts.prefixMatchQuery("the hague"))
        assertEquals("sao* paulo*", SemanticSearchFts.prefixMatchQuery("sao paulo"))
        assertEquals(null, SemanticSearchFts.prefixMatchQuery("   "))
        assertEquals(120, SemanticSearchFts.MAXIMUM_CANDIDATES)
    }

    @Test fun literalLikeEscapingAndNormalizationAreSafe() {
        assertEquals("a b", SemanticEntityRepository.normalize(" a\n b "))
        assertEquals("a\\%\\_\\\\", SemanticEntityRepository.likeLiteralPattern("a%_\\"))
        assertTrue(SemanticEntityRepository.likePrefixPattern("and").endsWith("%"))
    }
}