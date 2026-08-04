package com.example.waypoint.core.database.user

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import java.time.LocalDate

enum class GeographicEntityType { WORLD_REGION, COUNTRY, ADMIN_REGION, SETTLEMENT }
data class EntityReference(val type: GeographicEntityType, val stableId: String) { init { require(stableId.isNotBlank()) { "A stable semantic identifier is required." } } }
enum class TravelStatus(val priority: Int) { PLANNED(1), VISITED(2), LIVED_IN(3); companion object { fun highest(values: Iterable<TravelStatus?>): TravelStatus? = values.filterNotNull().maxByOrNull { it.priority } } }
enum class HistoryKind { VISIT, RESIDENCE }
enum class TransportType { FLIGHT, TRAIN, BUS, CAR, MOTORCYCLE, BICYCLE, WALKING, FERRY, CRUISE, HITCHHIKING, OTHER }

@Entity(tableName = "entity_statuses", primaryKeys = ["entityType", "entityId"], indices = [Index("effectiveStatus"), Index("updatedAtEpochMs")])
data class EntityStatusEntity(val entityType: GeographicEntityType, val entityId: String, val fallbackStatus: TravelStatus? = null, val effectiveStatus: TravelStatus? = null, val historyMinimumStatus: TravelStatus? = null, val availableInActivePackage: Boolean = true, val createdAtEpochMs: Long = System.currentTimeMillis(), val updatedAtEpochMs: Long = System.currentTimeMillis())

@Entity(tableName = "entity_snapshots", primaryKeys = ["entityType", "entityId"])
data class EntitySnapshotEntity(val entityType: GeographicEntityType, val entityId: String, val localName: String, val englishName: String? = null, val latitude: Double? = null, val longitude: Double? = null, val parentEntityType: GeographicEntityType? = null, val parentEntityId: String? = null, val parentDisplayName: String? = null, val packageIdentity: String? = null, val availableInActivePackage: Boolean = true, val lastResolvedEpochMs: Long = System.currentTimeMillis())

@Entity(tableName = "entity_parents", primaryKeys = ["childType", "childId"], foreignKeys = [ForeignKey(entity = EntitySnapshotEntity::class, parentColumns = ["entityType", "entityId"], childColumns = ["childType", "childId"], onDelete = ForeignKey.NO_ACTION), ForeignKey(entity = EntitySnapshotEntity::class, parentColumns = ["entityType", "entityId"], childColumns = ["parentType", "parentId"], onDelete = ForeignKey.NO_ACTION)], indices = [Index(value = ["parentType", "parentId"])])
data class EntityParentEntity(val childType: GeographicEntityType, val childId: String, val parentType: GeographicEntityType, val parentId: String)

@Entity(tableName = "entity_notes", primaryKeys = ["entityType", "entityId"], indices = [Index("updatedAtEpochMs")]) data class EntityNoteEntity(val entityType: GeographicEntityType, val entityId: String, val note: String, val createdAtEpochMs: Long = System.currentTimeMillis(), val updatedAtEpochMs: Long = System.currentTimeMillis())
@Entity(tableName = "status_history", indices = [Index(value = ["entityType", "entityId"]), Index("kind")]) data class StatusHistoryEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val entityType: GeographicEntityType, val entityId: String, val kind: HistoryKind, val arrivalEpochMs: Long? = null, val departureEpochMs: Long? = null, val note: String? = null, val createdAtEpochMs: Long = System.currentTimeMillis(), val updatedAtEpochMs: Long = System.currentTimeMillis())
@Entity(tableName = "user_metadata") data class UserMetadataEntity(@PrimaryKey val key: String, val value: String)

@Entity(tableName = "trips") data class TripEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val description: String? = null, val createdAtEpochMs: Long = System.currentTimeMillis(), val updatedAtEpochMs: Long = System.currentTimeMillis())
@Entity(tableName = "stops", foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)], indices = [Index("tripId"), Index(value = ["tripId", "orderValue"], unique = true)]) data class StopEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val tripId: Long, val orderValue: Long, val displayName: String, val latitude: Double? = null, val longitude: Double? = null, val worldEntityType: String? = null, val worldEntityId: Long? = null, val category: String = "place", val notes: String? = null, val startDate: LocalDate? = null, val endDate: LocalDate? = null)
@Entity(tableName = "connections", foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE), ForeignKey(entity = StopEntity::class, parentColumns = ["id"], childColumns = ["fromStopId"], onDelete = ForeignKey.CASCADE), ForeignKey(entity = StopEntity::class, parentColumns = ["id"], childColumns = ["toStopId"], onDelete = ForeignKey.CASCADE)], indices = [Index("tripId"), Index("fromStopId"), Index("toStopId"), Index(value = ["tripId", "fromStopId", "toStopId"], unique = true)]) data class ConnectionEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val tripId: Long, val fromStopId: Long, val toStopId: Long, val transportType: TransportType = TransportType.OTHER, val description: String? = null, val notes: String? = null)
@Entity(tableName = "links", foreignKeys = [ForeignKey(entity = StopEntity::class, parentColumns = ["id"], childColumns = ["stopId"], onDelete = ForeignKey.CASCADE), ForeignKey(entity = ConnectionEntity::class, parentColumns = ["id"], childColumns = ["connectionId"], onDelete = ForeignKey.CASCADE)], indices = [Index("stopId"), Index("connectionId")]) data class LinkEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val stopId: Long? = null, val connectionId: Long? = null, val label: String? = null, val url: String)
@Entity(tableName = "visited_entities", indices = [Index(value = ["entityType", "entityId"], unique = true)]) data class VisitedEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val entityType: String, val entityId: Long, val firstVisitedDate: LocalDate? = null, val notes: String? = null, val createdAtEpochMs: Long = System.currentTimeMillis())

class UserDatabaseConverters { @TypeConverter fun statusToString(v: TravelStatus?) = v?.name; @TypeConverter fun statusFromString(v: String?) = v?.let(TravelStatus::valueOf); @TypeConverter fun typeToString(v: GeographicEntityType?) = v?.name; @TypeConverter fun typeFromString(v: String?) = v?.let(GeographicEntityType::valueOf); @TypeConverter fun historyToString(v: HistoryKind?) = v?.name; @TypeConverter fun historyFromString(v: String?) = v?.let(HistoryKind::valueOf); @TypeConverter fun transportToString(v: TransportType?) = v?.name; @TypeConverter fun transportFromString(v: String?) = v?.let(TransportType::valueOf); @TypeConverter fun dateToString(v: LocalDate?) = v?.toString(); @TypeConverter fun dateFromString(v: String?) = v?.let(LocalDate::parse) }
