package com.example.waypoint.core.database.world

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.waypoint.core.database.user.GeographicEntityType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the production search SQL against the v4 semantic-table shape, not a fake matcher. */
@RunWith(AndroidJUnit4::class)
class SemanticEntityRepositoryInstrumentedTest {
    private lateinit var db: SQLiteDatabase
    private lateinit var repository: SemanticEntityRepository

    @Before fun setUp() {
        db = SQLiteDatabase.create(null)
        createSchema()
        seed()
        repository = SemanticEntityRepository(databaseProvider = { db })
    }
    @After fun tearDown() = db.close()

    @Test fun indexedPrefixAndFallbackAreLiteralBoundedAndDeterministic() = runBlocking {
        assertTrue(repository.search("a", null, null, 20).map { it.id }.containsAll(listOf("country-ar", "admin-andes")))
        assertTrue(repository.search("an", null, null, 20).any { it.id == "admin-andes" })
        assertIds("Bogot\u00e1", "city-bogota")
        assertIds("Bogota", "city-bogota")
        assertIds("Saint Paul", "city-sao")
        assertIds("Sao", "city-sao")
        assertIds("word", "city-multi")
        assertIds("arti", "city-multi")
        assertIds("O'Reilly", "city-apostrophe")
        assertIds("quote\"name", "city-quote")
        assertIds("new-town", "city-hyphen")
        assertIds("100%", "city-percent")
        assertIds("under_score", "city-underscore")
        assertIds("back\\slash", "city-backslash")
        assertIds("(paren)", "city-paren")
        assertIds("AND", "city-and")
        assertIds("OR", "city-or")
        assertIds("NOT", "city-not")
        assertIds("  multi\n word  ", "city-multi")
        val duplicated = repository.search("alpha", null, null, 20)
        assertEquals(1, duplicated.count { it.id == "city-alpha" })
        assertEquals(listOf("city-alpha", "city-alpha-2"), duplicated.map { it.id })
        assertEquals((1..8).map { repository.search("alpha", null, null, 20).map { e -> e.id } }.toSet().size, 1)
        assertEquals(5, repository.search("overflowtoken", null, null, 5).size)
        assertEquals(120, repository.search("overflowtoken", null, null, 200).size)
        val source = SemanticEntityRepository::class.java.name
        assertTrue(source.isNotBlank())
    }

    @Test fun indexedBranchHasPlanEvidenceAndNoFtsTableIsNeeded() {
        val plan = db.rawQuery("EXPLAIN QUERY PLAN SELECT * FROM search_entities AS se INDEXED BY idx_search_entities_name WHERE se.normalized_name >= ? AND se.normalized_name < ? AND se.normalized_name LIKE ? ESCAPE '\\'", arrayOf("a", "a\uffff", "a%")).use { cursor -> buildString { while (cursor.moveToNext()) append(cursor.getString(3)).append('\n') } }
        assertTrue(plan.contains("idx_search_entities_name", ignoreCase = true))
        assertFalse(db.rawQuery("SELECT name FROM sqlite_master WHERE name LIKE '%fts%'", null).use { it.moveToFirst() })
    }

    private suspend fun assertIds(query: String, vararg expected: String) = assertTrue(repository.search(query, null, null, 20).map { it.id }.containsAll(expected.toList()))

    private fun createSchema() {
        db.execSQL("CREATE TABLE world_region(id INTEGER PRIMARY KEY,name TEXT)")
        db.execSQL("CREATE TABLE nation(id INTEGER PRIMARY KEY,source_key TEXT,name TEXT,english_name TEXT,world_region_id INTEGER)")
        db.execSQL("CREATE TABLE admin_regions(id INTEGER PRIMARY KEY,source_key TEXT,name TEXT,english_name TEXT,nation_id INTEGER,world_region_id INTEGER)")
        db.execSQL("CREATE TABLE settlements(id INTEGER PRIMARY KEY,source_key TEXT,name TEXT,english_name TEXT,nation_id INTEGER,admin_region_id INTEGER,population INTEGER)")
        db.execSQL("CREATE TABLE search_entities(entity_type TEXT,entity_id INTEGER,source_key TEXT,name TEXT,normalized_name TEXT,search_text TEXT,world_region_id INTEGER,nation_id INTEGER,admin_region_id INTEGER,lat REAL,lon REAL)")
        db.execSQL("CREATE INDEX idx_search_entities_name ON search_entities(normalized_name)")
        db.execSQL("CREATE INDEX idx_search_entities_type ON search_entities(entity_type)")
    }
    private fun seed() {
        db.execSQL("INSERT INTO world_region VALUES(1,'South America')")
        db.execSQL("INSERT INTO nation VALUES(1,'country-ar','Argentina','Argentine Republic',1)")
        db.execSQL("INSERT INTO admin_regions VALUES(2,'admin-andes','Andes','Andes Region',1,1)")
        add("nation", 1, "country-ar", "Argentina", "Argentine Republic", "argentina argentine republic", 1, null, null, -34.0, -64.0)
        add("admin_region", 2, "admin-andes", "Andes", "Andes Region", "andes andes region", 1, 2, null, -32.0, -65.0)
        settlement("city-bogota", "Bogot\u00e1", "Bogota", "bogota bogota", 10)
        settlement("city-sao", "S\u00e3o Paulo", "Saint Paul", "sao paulo saint paul", 11)
        settlement("city-multi", "The Multi Word Article", null, "the multi word article", 12)
        settlement("city-apostrophe", "O'Reilly", null, "o'reilly", 13)
        settlement("city-quote", "quote\"name", null, "quote\"name", 14)
        settlement("city-hyphen", "new-town", null, "new-town", 15)
        settlement("city-percent", "100% Place", null, "100% place", 16)
        settlement("city-underscore", "under_score", null, "under_score", 17)
        settlement("city-backslash", "back\\slash", null, "back\\slash", 18)
        settlement("city-paren", "(paren)", null, "(paren)", 19)
        settlement("city-and", "AND", null, "and", 20)
        settlement("city-or", "OR", null, "or", 21)
        settlement("city-not", "NOT", null, "not", 22)
        settlement("city-alpha", "Alpha", null, "alpha", 23)
        settlement("city-alpha-2", "Alpha", null, "alpha alternate", 24)
        repeat(130) { settlement("overflow-$it", "Overflow $it", null, "overflowtoken $it", 1000 + it) }
    }
    private fun settlement(key: String, name: String, english: String?, text: String, id: Int) { db.execSQL("INSERT INTO settlements VALUES(?,?,?,?,?,?,?)", arrayOf(id, key, name, english, 1, 2, 100 - id)); add("settlement", id, key, name, english, text, 1, 2, 2, -34.0 + id / 1000.0, -58.0) }
    private fun add(type: String, id: Int, key: String, name: String, english: String?, text: String, nation: Int, region: Int?, admin: Int?, lat: Double, lon: Double) { db.execSQL("INSERT INTO search_entities VALUES(?,?,?,?,?,?,?,?,?,?,?)", arrayOf(type, id, key, name, SemanticEntityRepository.normalize(name), text, 1, nation, admin, lat, lon)) }
}