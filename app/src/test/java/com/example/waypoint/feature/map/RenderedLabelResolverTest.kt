package com.example.waypoint.feature.map

import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.world.SemanticEntity
import com.example.waypoint.core.database.world.SemanticEntityLookup
import com.example.waypoint.core.database.world.SemanticEntityRepository
import com.example.waypoint.core.database.world.SemanticRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderedLabelResolverTest {
    private val country = entity(GeographicEntityType.COUNTRY, "country-ar", "Argentina", "Argentine Republic", -34.0, -64.0)
    private val admin = entity(GeographicEntityType.ADMIN_REGION, "admin-buenos-aires", "Buenos Aires", null, -36.0, -60.0)
    private val buenosAires = entity(GeographicEntityType.SETTLEMENT, "settlement-buenos-aires", "Buenos Aires", "Buenos Aires", -34.6037, -58.3816, 2_000_000)
    private val otherBuenosAires = entity(GeographicEntityType.SETTLEMENT, "settlement-buenos-aires-2", "Buenos Aires", "Buenos Aires", -30.0, -57.0)
    private val accent = entity(GeographicEntityType.SETTLEMENT, "settlement-sao-paulo", "Sao Paulo", "Saint Paul", -23.55, -46.63)
    private val fixture = listOf(country, admin, buenosAires, otherBuenosAires, accent)
    private val resolver = RenderedLabelResolver(Lookup(fixture))

    private fun entity(type: GeographicEntityType, id: String, name: String, english: String?, lat: Double, lon: Double, importance: Long = 0) =
        SemanticEntity(type, id, name, english, SemanticRef(GeographicEntityType.COUNTRY, "country-ar"), "Argentina", lat, lon, importance)

    private fun candidate(layer: String, properties: Map<String, Any?>, lat: Double? = -34.6037, lon: Double? = -58.3816, source: String? = "place") =
        RenderedLabelCandidate(layer, source, properties, lat, lon, -34.6, -58.4, -34.6, -58.4, 7.0)

    @Test fun typedIdentityRequiresLayerTypeAndNeverUsesNumericIds() = runBlocking {
        val direct = resolver.resolve(listOf(candidate("place-country-1", mapOf("entity_type" to "country", "entity_id" to "country-ar", "class" to "country"))))
        assertEquals(RenderedLabelResolution.Unique(country), direct)
        assertEquals(RenderedLabelResolution.Unsupported, resolver.resolve(listOf(candidate("place-country-1", mapOf("entity_type" to "settlement", "entity_id" to "country-ar")))))
        assertEquals(RenderedLabelResolution.Unsupported, resolver.resolve(listOf(candidate("place-country-1", mapOf("entity_type" to "country", "entity_id" to 9007199254740993L)))))
    }

    @Test fun sourceKeysAreTypedAndUnsupportedLayersOrSourcesCannotSelect() = runBlocking {
        assertEquals(RenderedLabelResolution.Unique(admin), resolver.resolve(listOf(candidate("place-state", mapOf("source_key" to "admin-buenos-aires", "class" to "state")))))
        assertEquals(RenderedLabelResolution.NoMatch, resolver.resolve(listOf(candidate("place-city", mapOf("source_key" to "admin-buenos-aires", "class" to "city")))))
        assertEquals(RenderedLabelResolution.Unsupported, resolver.resolve(listOf(candidate("road-label", mapOf("source_key" to "country-ar")))))
        assertEquals(RenderedLabelResolution.Unsupported, resolver.resolve(listOf(candidate("place-country-1", mapOf("source_key" to "country-ar"), source = "transportation"))))
    }

    @Test fun contextualFallbackNeedsExactNameClassPointAndClearDistance() = runBlocking {
        assertEquals(RenderedLabelResolution.Unique(buenosAires), resolver.resolve(listOf(candidate("place-city", mapOf("name" to "Buenos Aires", "name_en" to "Buenos Aires", "class" to "city")))))
        assertEquals(RenderedLabelResolution.Unique(accent), resolver.resolve(listOf(candidate("place-city", mapOf("name" to "Sao Paulo", "name_en" to "Saint Paul", "class" to "city"), -23.55, -46.63))))
        assertEquals(RenderedLabelResolution.NoMatch, resolver.resolve(listOf(candidate("place-city", mapOf("name" to "Buenos Aires", "class" to "city"), null, null))))
        assertEquals(RenderedLabelResolution.NoMatch, resolver.resolve(listOf(candidate("place-city", mapOf("name" to "Buenos", "class" to "city")))))
    }

    @Test fun closeCredibleCandidatesAreAmbiguousAndDuplicatesCollapse() = runBlocking {
        val ambiguous = resolver.resolve(listOf(candidate("place-city", mapOf("name" to "Buenos Aires", "class" to "city"), -32.3, -57.7)))
        assertTrue(ambiguous is RenderedLabelResolution.Ambiguous)
        val duplicate = resolver.resolve(listOf(
            candidate("place-city", mapOf("entity_type" to "settlement", "entity_id" to "settlement-buenos-aires", "class" to "city")),
            candidate("place-town", mapOf("source_key" to "settlement-buenos-aires", "class" to "town")),
        ))
        assertEquals(RenderedLabelResolution.Unique(buenosAires), duplicate)
    }

    @Test fun multipleFeaturesReturnTheOnlyUniqueEntityOrChooserCandidates() = runBlocking {
        val only = resolver.resolve(listOf(candidate("road-label", emptyMap()), candidate("place-country-1", mapOf("source_key" to "country-ar", "class" to "country"))))
        assertEquals(RenderedLabelResolution.Unique(country), only)
        val many = resolver.resolve(listOf(
            candidate("place-country-1", mapOf("source_key" to "country-ar", "class" to "country")),
            candidate("place-state", mapOf("source_key" to "admin-buenos-aires", "class" to "state")),
        ))
        assertTrue(many is RenderedLabelResolution.Ambiguous)
    }

    private class Lookup(private val values: List<SemanticEntity>) : SemanticEntityLookup {
        override suspend fun find(type: GeographicEntityType, id: String) = values.singleOrNull { it.type == type && it.id == id }
        override suspend fun search(query: String, centerLat: Double?, centerLon: Double?, limit: Int): List<SemanticEntity> {
            val normalized = SemanticEntityRepository.normalize(query)
            return values.filter { SemanticEntityRepository.normalize(it.localName).contains(normalized) || SemanticEntityRepository.normalize(it.englishName.orEmpty()).contains(normalized) }.take(limit)
        }
    }
}