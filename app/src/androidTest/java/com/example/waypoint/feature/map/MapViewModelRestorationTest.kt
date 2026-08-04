package com.example.waypoint.feature.map

import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.waypoint.core.database.user.EntityReference
import com.example.waypoint.core.database.user.EntitySnapshotEntity
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.TravelStatus
import com.example.waypoint.core.database.user.UserDatabase
import com.example.waypoint.core.database.world.ImportedWorldDatabaseSource
import com.example.waypoint.core.database.world.SemanticEntityRepository
import com.example.waypoint.core.database.world.WorldDatabaseFileManager
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.database.world.WorldDatabaseValidator
import com.example.waypoint.core.status.StatusRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises real SavedStateHandle, real Room user data, and the real map restoration path. */
@RunWith(AndroidJUnit4::class)
class MapViewModelRestorationTest {
    private lateinit var database: UserDatabase
    private lateinit var statuses: StatusRepository
    private lateinit var semantic: SemanticEntityRepository
    private lateinit var world: WorldDatabaseRepository
    private val ref = EntityReference(GeographicEntityType.SETTLEMENT, "cached-unavailable")

    @Before fun setUp() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, UserDatabase::class.java).allowMainThreadQueries().build()
        semantic = SemanticEntityRepository(databaseProvider = { null })
        statuses = StatusRepository(database, semantic)
        val files = WorldDatabaseFileManager(context)
        world = WorldDatabaseRepository(ImportedWorldDatabaseSource(files), files, WorldDatabaseValidator(), context.getSharedPreferences("map-restoration-test", 0))
        statuses.putSnapshot(EntitySnapshotEntity(ref.type, ref.stableId, "Cached local", "Cached English", 12.0, 13.0, GeographicEntityType.COUNTRY, "country", "Country / Region", availableInActivePackage = false))
        statuses.setFallback(ref, TravelStatus.PLANNED)
        statuses.saveNote(ref, "saved Room note")
    }

    @After fun tearDown() = database.close()

    @Test fun restoresSmallStableStateFromCachedSnapshotWithoutRepeatingUserWrites() = runBlocking {
        val handle = SavedStateHandle(mapOf(
            "map.search.query" to "Sao",
            "map.selected.ref" to "SETTLEMENT|cached-unavailable",
            "map.sheet.open" to true,
            "map.note.editor" to true,
            "map.note.draft" to "unsaved draft",
        ))
        val model = MapViewModel(world, semantic, statuses, handle)
        withTimeout(5_000) { while (model.state.value.selected == null) delay(10) }
        val state = model.state.value
        assertEquals("Sao", state.searchQuery)
        assertFalse(state.searching)
        assertNull(state.searchError)
        assertEquals("Cached local", state.selected?.entity?.localName)
        assertEquals("Cached English", state.selected?.entity?.englishName)
        assertEquals("Country / Region", state.selected?.entity?.hierarchy)
        assertFalse(state.selected!!.availableInActivePackage)
        assertEquals(TravelStatus.PLANNED, state.selected?.fallback)
        assertEquals(TravelStatus.PLANNED, state.selected?.effective)
        assertEquals("saved Room note", state.selected?.note)
        assertEquals("unsaved draft", state.noteDraft)
        assertTrueEventually { model.state.value.noteEditorOpen }
        assertEquals(1, database.userDataDao().snapshots().size)
        assertEquals(1, database.userDataDao().statuses().size)
        assertEquals("saved Room note", database.userDataDao().note(ref.type, ref.stableId)?.note)
    }

    @Test fun closedSheetStaysClosedAndMissingRestoredChooserCandidatesCloseSafely() = runBlocking {
        val handle = SavedStateHandle(mapOf(
            "map.selected.ref" to "SETTLEMENT|cached-unavailable",
            "map.sheet.open" to false,
            "map.chooser.open" to true,
            "map.ambiguity.refs" to arrayListOf<String>("SETTLEMENT|missing"),
        ))
        val model = MapViewModel(world, semantic, statuses, handle)
        delay(250)
        assertNull(model.state.value.selected)
        assertTrue(model.state.value.ambiguity.isEmpty())
    }

    @Test fun searchFailureIsNotPersistedAsLoadingOrErrorAcrossReconstruction() = runBlocking {
        val handle = SavedStateHandle()
        val failingSemantic = SemanticEntityRepository(databaseProvider = { throw IllegalStateException("fixture failure") })
        val first = MapViewModel(world, failingSemantic, statuses, handle)
        first.search("will fail")
        withTimeout(5_000) { while (first.state.value.searchError == null) delay(10) }
        val restored = MapViewModel(world, failingSemantic, statuses, handle)
        assertFalse(restored.state.value.searching)
        assertNull(restored.state.value.searchError)
    }

    private suspend fun assertTrueEventually(predicate: () -> Boolean) = withTimeout(5_000) { while (!predicate()) delay(10) }
}
