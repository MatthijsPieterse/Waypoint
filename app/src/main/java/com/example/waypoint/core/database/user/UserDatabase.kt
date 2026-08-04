package com.example.waypoint.core.database.user

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [TripEntity::class, StopEntity::class, ConnectionEntity::class, LinkEntity::class, VisitedEntity::class, EntityStatusEntity::class, EntitySnapshotEntity::class, EntityParentEntity::class, EntityNoteEntity::class, StatusHistoryEntity::class, UserMetadataEntity::class],
    version = 3,
    exportSchema = true,
)
@TypeConverters(UserDatabaseConverters::class)
abstract class UserDatabase : RoomDatabase() {
    abstract fun userDataDao(): UserDataDao
    abstract fun tripDao(): TripDao
    abstract fun visitedEntityDao(): VisitedEntityDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS entity_statuses (entityType TEXT NOT NULL, entityId TEXT NOT NULL, fallbackStatus TEXT, effectiveStatus TEXT, historyMinimumStatus TEXT, availableInActivePackage INTEGER NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, PRIMARY KEY(entityType,entityId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS entity_snapshots (entityType TEXT NOT NULL, entityId TEXT NOT NULL, localName TEXT NOT NULL, englishName TEXT, latitude REAL, longitude REAL, parentEntityType TEXT, parentEntityId TEXT, parentDisplayName TEXT, packageIdentity TEXT, lastResolvedEpochMs INTEGER NOT NULL, PRIMARY KEY(entityType,entityId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS entity_notes (entityType TEXT NOT NULL, entityId TEXT NOT NULL, note TEXT NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL, PRIMARY KEY(entityType,entityId))")
                db.execSQL("CREATE TABLE IF NOT EXISTS status_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, entityType TEXT NOT NULL, entityId TEXT NOT NULL, kind TEXT NOT NULL, occurredAtEpochMs INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS user_metadata (`key` TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_entity_statuses_effectiveStatus ON entity_statuses(effectiveStatus)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_entity_statuses_updatedAtEpochMs ON entity_statuses(updatedAtEpochMs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_entity_notes_updatedAtEpochMs ON entity_notes(updatedAtEpochMs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_status_history_entityType_entityId ON status_history(entityType,entityId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_status_history_kind ON status_history(kind)")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE entity_snapshots ADD COLUMN availableInActivePackage INTEGER NOT NULL DEFAULT 1")
                // Rebuild this table non-destructively because v2's required occurredAtEpochMs no longer belongs to the v3 model.
                db.execSQL("CREATE TABLE status_history_v3 (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, entityType TEXT NOT NULL, entityId TEXT NOT NULL, kind TEXT NOT NULL, arrivalEpochMs INTEGER, departureEpochMs INTEGER, note TEXT, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)")
                db.execSQL("INSERT INTO status_history_v3(id,entityType,entityId,kind,arrivalEpochMs,departureEpochMs,note,createdAtEpochMs,updatedAtEpochMs) SELECT id,entityType,entityId,kind,occurredAtEpochMs,NULL,NULL,occurredAtEpochMs,occurredAtEpochMs FROM status_history")
                db.execSQL("DROP TABLE status_history")
                db.execSQL("ALTER TABLE status_history_v3 RENAME TO status_history")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_status_history_entityType_entityId ON status_history(entityType,entityId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_status_history_kind ON status_history(kind)")
                db.execSQL("CREATE TABLE IF NOT EXISTS entity_parents (childType TEXT NOT NULL, childId TEXT NOT NULL, parentType TEXT NOT NULL, parentId TEXT NOT NULL, PRIMARY KEY(childType,childId), FOREIGN KEY(childType,childId) REFERENCES entity_snapshots(entityType,entityId) ON UPDATE NO ACTION ON DELETE NO ACTION, FOREIGN KEY(parentType,parentId) REFERENCES entity_snapshots(entityType,entityId) ON UPDATE NO ACTION ON DELETE NO ACTION)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_entity_parents_parentType_parentId ON entity_parents(parentType,parentId)")
                db.execSQL("INSERT OR IGNORE INTO entity_parents(childType,childId,parentType,parentId) SELECT child.entityType,child.entityId,child.parentEntityType,child.parentEntityId FROM entity_snapshots child INNER JOIN entity_snapshots parent ON parent.entityType=child.parentEntityType AND parent.entityId=child.parentEntityId WHERE child.parentEntityType IS NOT NULL AND child.parentEntityId IS NOT NULL")
            }
        }
        fun create(context: Context): UserDatabase = Room.databaseBuilder(context, UserDatabase::class.java, "waypoint-user.sqlite").addMigrations(MIGRATION_1_2, MIGRATION_2_3).build()
    }
}
