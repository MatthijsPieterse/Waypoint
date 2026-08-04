package com.example.waypoint.core.database.user

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** A compact Room projection for map overlays; geometry always remains in semantic SQLite. */
data class EffectiveStatusSnapshot(
    val entityType: GeographicEntityType,
    val entityId: String,
    val effectiveStatus: TravelStatus?,
    val availableInActivePackage: Boolean,
    val latitude: Double?,
    val longitude: Double?,
    val snapshotAvailable: Boolean?,
)

@Dao
interface UserDataDao {
    @Query("SELECT * FROM entity_statuses") suspend fun statuses(): List<EntityStatusEntity>
    @Query("SELECT * FROM entity_statuses WHERE entityType=:type AND entityId=:id") suspend fun status(type: GeographicEntityType, id: String): EntityStatusEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putStatus(value: EntityStatusEntity)
    @Query("DELETE FROM entity_statuses WHERE entityType=:type AND entityId=:id") suspend fun deleteStatus(type: GeographicEntityType, id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putSnapshot(value: EntitySnapshotEntity)
    @Query("SELECT * FROM entity_snapshots WHERE entityType=:type AND entityId=:id") suspend fun snapshot(type: GeographicEntityType, id: String): EntitySnapshotEntity?
    @Query("SELECT * FROM entity_snapshots") suspend fun snapshots(): List<EntitySnapshotEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putParent(value: EntityParentEntity)
    @Query("SELECT * FROM entity_parents WHERE childType=:type AND childId=:id") suspend fun parent(type: GeographicEntityType, id: String): EntityParentEntity?
    @Query("SELECT * FROM entity_parents WHERE parentType=:type AND parentId=:id") suspend fun children(type: GeographicEntityType, id: String): List<EntityParentEntity>
    @Query("SELECT * FROM entity_parents") suspend fun parents(): List<EntityParentEntity>
    @Query("DELETE FROM entity_parents WHERE childType=:type AND childId=:id") suspend fun deleteParent(type: GeographicEntityType, id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putNote(value: EntityNoteEntity)
    @Query("SELECT * FROM entity_notes WHERE entityType=:type AND entityId=:id") suspend fun note(type: GeographicEntityType, id: String): EntityNoteEntity?
    @Query("DELETE FROM entity_notes WHERE entityType=:type AND entityId=:id") suspend fun deleteNote(type: GeographicEntityType, id: String)
    @Query("SELECT * FROM entity_notes") suspend fun notes(): List<EntityNoteEntity>

    @Insert suspend fun addHistory(value: StatusHistoryEntity): Long
    @Update suspend fun updateHistory(value: StatusHistoryEntity)
    @Query("SELECT * FROM status_history WHERE id=:id") suspend fun history(id: Long): StatusHistoryEntity?
    @Query("SELECT * FROM status_history WHERE entityType=:type AND entityId=:id") suspend fun histories(type: GeographicEntityType, id: String): List<StatusHistoryEntity>
    @Query("SELECT * FROM status_history") suspend fun allHistory(): List<StatusHistoryEntity>
    @Query("DELETE FROM status_history WHERE id=:id") suspend fun deleteHistory(id: Long)

    @Query("SELECT * FROM entity_statuses ORDER BY updatedAtEpochMs DESC") fun observeMarked(): Flow<List<EntityStatusEntity>>
    @Query("""
        SELECT s.entityType AS entityType, s.entityId AS entityId,
               s.effectiveStatus AS effectiveStatus,
               s.availableInActivePackage AS availableInActivePackage,
               p.latitude AS latitude, p.longitude AS longitude,
               p.availableInActivePackage AS snapshotAvailable
        FROM entity_statuses AS s
        LEFT JOIN entity_snapshots AS p
          ON p.entityType=s.entityType AND p.entityId=s.entityId
        WHERE s.effectiveStatus IS NOT NULL
        ORDER BY s.updatedAtEpochMs DESC
    """) fun observeEffectiveStatusSnapshots(): Flow<List<EffectiveStatusSnapshot>>
    @Query("SELECT * FROM entity_notes") fun observeNotes(): Flow<List<EntityNoteEntity>>
}

@Dao interface TripDao { @Query("SELECT * FROM trips ORDER BY updatedAtEpochMs DESC") fun observeTrips(): Flow<List<TripEntity>> }
@Dao interface VisitedEntityDao { @Query("SELECT * FROM visited_entities ORDER BY createdAtEpochMs DESC") fun observeAll(): Flow<List<VisitedEntity>> }
