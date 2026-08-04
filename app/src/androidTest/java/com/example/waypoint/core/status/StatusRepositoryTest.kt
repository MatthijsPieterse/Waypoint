package com.example.waypoint.core.status

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.waypoint.core.database.user.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StatusRepositoryTest {
    @Test fun roomOwnedNestedSiblingHistoryRebuildAndNotes() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, UserDatabase::class.java).allowMainThreadQueries().build()
        val repo = StatusRepository(db); fixture(repo)
        val a = ref(GeographicEntityType.SETTLEMENT, "a"); val b = ref(GeographicEntityType.SETTLEMENT, "b"); val c = ref(GeographicEntityType.SETTLEMENT, "c")
        val nested = ref(GeographicEntityType.ADMIN_REGION, "nested"); val country = ref(GeographicEntityType.COUNTRY, "country"); val world = ref(GeographicEntityType.WORLD_REGION, "world")
        repo.setFallback(country, TravelStatus.PLANNED)
        repo.setFallback(a, TravelStatus.LIVED_IN); repo.setFallback(b, TravelStatus.VISITED); repo.setFallback(c, TravelStatus.PLANNED)
        assertStatus(db, nested, TravelStatus.LIVED_IN); assertStatus(db, country, TravelStatus.LIVED_IN); assertStatus(db, world, TravelStatus.LIVED_IN)
        repo.setFallback(a, null); assertStatus(db, nested, TravelStatus.VISITED)
        repo.setFallback(b, null); assertStatus(db, nested, TravelStatus.PLANNED)
        repo.setFallback(c, null); assertNull(db.userDataDao().status(nested.type, nested.stableId)?.effectiveStatus); assertStatus(db, country, TravelStatus.PLANNED)
        val visit = repo.createHistory(StatusHistoryEntity(entityType = a.type, entityId = a.stableId, kind = HistoryKind.VISIT))
        assertStatus(db, a, TravelStatus.VISITED); repo.updateHistory(StatusHistoryEntity(visit, a.type, a.stableId, HistoryKind.RESIDENCE)); assertStatus(db, world, TravelStatus.LIVED_IN)
        repo.deleteHistory(visit); assertStatus(db, country, TravelStatus.PLANNED)
        repo.saveNote(ref(GeographicEntityType.SETTLEMENT, "unavailable"), "note survives")
        repo.rebuild(); val first = db.userDataDao().statuses(); repo.rebuild(); assertEquals(first, db.userDataDao().statuses())
        assertEquals("note survives", db.userDataDao().note(GeographicEntityType.SETTLEMENT, "unavailable")?.note)
        assertFalse(db.userDataDao().snapshot(GeographicEntityType.SETTLEMENT, "unavailable")!!.availableInActivePackage)
        assertNotNull(repo.setFallback(world, TravelStatus.PLANNED).explanation)
        db.close()
    }

    @Test fun typedIdentityCycleRollbackAndConcurrentWritesAreSerialized() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, UserDatabase::class.java).allowMainThreadQueries().build(); val repo = StatusRepository(db)
        val country = ref(GeographicEntityType.COUNTRY, "same"); val city = ref(GeographicEntityType.SETTLEMENT, "same")
        repo.putSnapshot(EntitySnapshotEntity(country.type, country.stableId, "Country")); repo.putSnapshot(EntitySnapshotEntity(city.type, city.stableId, "City"), country)
        assertEquals(country, db.userDataDao().parent(city.type, city.stableId)?.let { ref(it.parentType, it.parentId) })
        try { repo.setParent(country, city); fail("cycle should be rejected") } catch (_: IllegalArgumentException) {}
        assertNull(db.userDataDao().parent(country.type, country.stableId))
        try { repo.putSnapshot(EntitySnapshotEntity(GeographicEntityType.SETTLEMENT, "rollback", "Rollback"), ref(GeographicEntityType.COUNTRY, "missing")); fail("missing parent should rollback") } catch (_: IllegalArgumentException) {}
        assertNull(db.userDataDao().snapshot(GeographicEntityType.SETTLEMENT, "rollback"))
        listOf(TravelStatus.PLANNED, TravelStatus.VISITED, TravelStatus.LIVED_IN).map { async { repo.setFallback(city, it) } }.awaitAll()
        assertStatus(db, country, TravelStatus.LIVED_IN)
        db.close()
    }

    private suspend fun fixture(repo: StatusRepository) {
        val nodes = listOf(ref(GeographicEntityType.WORLD_REGION,"world"), ref(GeographicEntityType.COUNTRY,"country"), ref(GeographicEntityType.COUNTRY,"second"), ref(GeographicEntityType.ADMIN_REGION,"admin"), ref(GeographicEntityType.ADMIN_REGION,"nested"), ref(GeographicEntityType.SETTLEMENT,"a"), ref(GeographicEntityType.SETTLEMENT,"b"), ref(GeographicEntityType.SETTLEMENT,"c"), ref(GeographicEntityType.SETTLEMENT,"unavailable"))
        nodes.forEach { repo.putSnapshot(EntitySnapshotEntity(it.type,it.stableId,it.stableId, availableInActivePackage = it.stableId != "unavailable")) }
        fun r(t: GeographicEntityType, id: String)=ref(t,id)
        repo.setParent(r(GeographicEntityType.COUNTRY,"country"),r(GeographicEntityType.WORLD_REGION,"world")); repo.setParent(r(GeographicEntityType.COUNTRY,"second"),r(GeographicEntityType.WORLD_REGION,"world")); repo.setParent(r(GeographicEntityType.ADMIN_REGION,"admin"),r(GeographicEntityType.COUNTRY,"country")); repo.setParent(r(GeographicEntityType.ADMIN_REGION,"nested"),r(GeographicEntityType.ADMIN_REGION,"admin")); listOf("a","b").forEach { repo.setParent(r(GeographicEntityType.SETTLEMENT,it),r(GeographicEntityType.ADMIN_REGION,"nested")) }; repo.setParent(r(GeographicEntityType.SETTLEMENT,"c"),r(GeographicEntityType.ADMIN_REGION,"nested"))
    }
    private fun ref(type: GeographicEntityType, id: String)=EntityReference(type,id)
    private suspend fun assertStatus(db: UserDatabase, ref: EntityReference, value: TravelStatus?) = assertEquals(value, db.userDataDao().status(ref.type,ref.stableId)?.effectiveStatus)
}
