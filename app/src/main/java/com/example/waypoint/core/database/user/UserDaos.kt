package com.example.waypoint.core.database.user

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TripDao {
    @Query("SELECT * FROM trips ORDER BY updatedAtEpochMs DESC") fun observeTrips(): Flow<List<TripEntity>>
    @Insert suspend fun insert(trip: TripEntity): Long
    @Update suspend fun update(trip: TripEntity)
    @Delete suspend fun delete(trip: TripEntity)
    @Query("SELECT * FROM stops WHERE tripId = :tripId ORDER BY orderValue") suspend fun stopsForTrip(tripId: Long): List<StopEntity>
    @Insert suspend fun insertStop(stop: StopEntity): Long
    @Update suspend fun updateStops(stops: List<StopEntity>)
    @Query("DELETE FROM connections WHERE tripId = :tripId") suspend fun deleteConnections(tripId: Long)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertConnections(connections: List<ConnectionEntity>)
}

@Dao
interface VisitedEntityDao {
    @Query("SELECT * FROM visited_entities ORDER BY createdAtEpochMs DESC") fun observeAll(): Flow<List<VisitedEntity>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(entity: VisitedEntity): Long
    @Query("DELETE FROM visited_entities WHERE entityType = :entityType AND entityId = :entityId") suspend fun delete(entityType: String, entityId: Long)
}
