package com.example.waypoint.core.database.user

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UserDatabaseMigrationTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), UserDatabase::class.java.canonicalName)

    @Test fun v2ToV3PreservesRecordsDefaultsAndNormalizesParents() {
        val name = "migration-v2-v3.sqlite"
        helper.createDatabase(name, 2).apply {
            execSQL("INSERT INTO entity_snapshots(entityType,entityId,localName,parentEntityType,parentEntityId,lastResolvedEpochMs) VALUES('COUNTRY','country','Country',NULL,NULL,1)")
            execSQL("INSERT INTO entity_snapshots(entityType,entityId,localName,parentEntityType,parentEntityId,lastResolvedEpochMs) VALUES('SETTLEMENT','city','City','COUNTRY','country',2)")
            execSQL("INSERT INTO status_history(id,entityType,entityId,kind,occurredAtEpochMs) VALUES(7,'SETTLEMENT','city','VISIT',123)")
            close()
        }
        helper.runMigrationsAndValidate(name, 3, true, UserDatabase.MIGRATION_2_3).use { db ->
            assertEquals(1L, count(db, "SELECT COUNT(*) FROM entity_parents"))
            assertEquals(1L, value(db, "SELECT availableInActivePackage FROM entity_snapshots WHERE entityId='city'"))
            assertEquals(123L, value(db, "SELECT arrivalEpochMs FROM status_history WHERE id=7"))
            assertTrue(indexes(db, "entity_parents").contains("index_entity_parents_parentType_parentId"))
            assertEquals(4, foreignKeyCount(db, "entity_parents"))
        }
        val room = open(name)
        runBlocking {
            room.userDataDao().putSnapshot(EntitySnapshotEntity(GeographicEntityType.SETTLEMENT, "other", "Other"))
            room.userDataDao().putParent(EntityParentEntity(GeographicEntityType.SETTLEMENT, "other", GeographicEntityType.COUNTRY, "country"))
        }
        room.close()
    }

    @Test fun v1ToV2ToV3PreservesOriginalTablesAndRoomCanReopen() {
        val name = "migration-v1-v3.sqlite"
        helper.createDatabase(name, 1).apply {
            execSQL("INSERT INTO trips(id,name,description,createdAtEpochMs,updatedAtEpochMs) VALUES(1,'Trip','existing',10,11)")
            execSQL("INSERT INTO stops(id,tripId,orderValue,displayName,category) VALUES(2,1,0,'Bogota','place')")
            execSQL("INSERT INTO connections(id,tripId,fromStopId,toStopId,transportType) VALUES(3,1,2,2,'BUS')")
            execSQL("INSERT INTO links(id,stopId,connectionId,url) VALUES(4,2,3,'https://example.test')")
            execSQL("INSERT INTO visited_entities(id,entityType,entityId,createdAtEpochMs) VALUES(5,'settlement',99,12)")
            close()
        }
        helper.runMigrationsAndValidate(name, 3, true, UserDatabase.MIGRATION_1_2, UserDatabase.MIGRATION_2_3).use { db ->
            assertEquals(1L, count(db, "SELECT COUNT(*) FROM trips")); assertEquals(1L, count(db, "SELECT COUNT(*) FROM links"))
            assertTrue(indexes(db, "stops").containsAll(setOf("index_stops_tripId", "index_stops_tripId_orderValue")))
            assertEquals(1, foreignKeyCount(db, "stops")); assertEquals(3, foreignKeyCount(db, "connections")); assertEquals(2, foreignKeyCount(db, "links"))
        }
        open(name).also { it.openHelper.writableDatabase; it.close() }
    }

    @Test fun freshV3ValidatesAndSupportsStatusHistoryNoteAndReopen() {
        val name = "fresh-v3.sqlite"
        val room = open(name)
        runBlocking {
            val dao = room.userDataDao()
            dao.putSnapshot(EntitySnapshotEntity(GeographicEntityType.COUNTRY, "country", "Country"))
            dao.putStatus(EntityStatusEntity(GeographicEntityType.COUNTRY, "country", TravelStatus.PLANNED, TravelStatus.PLANNED))
            dao.addHistory(StatusHistoryEntity(entityType = GeographicEntityType.COUNTRY, entityId = "country", kind = HistoryKind.VISIT))
            dao.putNote(EntityNoteEntity(GeographicEntityType.COUNTRY, "country", "kept"))
        }
        room.close()
        val reopened = open(name)
        runBlocking { assertEquals("kept", reopened.userDataDao().note(GeographicEntityType.COUNTRY, "country")?.note) }
        reopened.close()
    }

    private fun open(name: String) = Room.databaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext, UserDatabase::class.java, name).addMigrations(UserDatabase.MIGRATION_1_2, UserDatabase.MIGRATION_2_3).allowMainThreadQueries().build()
    private fun count(db: SupportSQLiteDatabase, sql: String) = value(db, sql)
    private fun value(db: SupportSQLiteDatabase, sql: String): Long = db.query(sql).use { it.moveToFirst(); it.getLong(0) }
    private fun indexes(db: SupportSQLiteDatabase, table: String): Set<String> = db.query("PRAGMA index_list('$table')").use { c -> buildSet { while (c.moveToNext()) add(c.getString(1)) } }
    private fun foreignKeyCount(db: SupportSQLiteDatabase, table: String): Int = db.query("PRAGMA foreign_key_list('$table')").use { c -> generateSequence { if (c.moveToNext()) 1 else null }.count() }
}
