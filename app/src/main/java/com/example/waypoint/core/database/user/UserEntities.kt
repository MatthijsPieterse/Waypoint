package com.example.waypoint.core.database.user

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import java.time.LocalDate

enum class TransportType { FLIGHT, TRAIN, BUS, CAR, MOTORCYCLE, BICYCLE, WALKING, FERRY, CRUISE, HITCHHIKING, OTHER }

@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "stops",
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("tripId"), Index(value = ["tripId", "orderValue"], unique = true)],
)
data class StopEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val orderValue: Long,
    val displayName: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val worldEntityType: String? = null,
    val worldEntityId: Long? = null,
    val category: String = "place",
    val notes: String? = null,
    val startDate: LocalDate? = null,
    val endDate: LocalDate? = null,
)

@Entity(
    tableName = "connections",
    foreignKeys = [
        ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = StopEntity::class, parentColumns = ["id"], childColumns = ["fromStopId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = StopEntity::class, parentColumns = ["id"], childColumns = ["toStopId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("tripId"), Index("fromStopId"), Index("toStopId"), Index(value = ["tripId", "fromStopId", "toStopId"], unique = true)],
)
data class ConnectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val fromStopId: Long,
    val toStopId: Long,
    val transportType: TransportType = TransportType.OTHER,
    val description: String? = null,
    val notes: String? = null,
)

@Entity(
    tableName = "links",
    foreignKeys = [
        ForeignKey(entity = StopEntity::class, parentColumns = ["id"], childColumns = ["stopId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ConnectionEntity::class, parentColumns = ["id"], childColumns = ["connectionId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("stopId"), Index("connectionId")],
)
data class LinkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val stopId: Long? = null,
    val connectionId: Long? = null,
    val label: String? = null,
    val url: String,
)

@Entity(tableName = "visited_entities", indices = [Index(value = ["entityType", "entityId"], unique = true)])
data class VisitedEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val entityType: String,
    val entityId: Long,
    val firstVisitedDate: LocalDate? = null,
    val notes: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

class UserDatabaseConverters {
    @TypeConverter fun transportToString(value: TransportType?): String? = value?.name
    @TypeConverter fun transportFromString(value: String?): TransportType? = value?.let(TransportType::valueOf)
    @TypeConverter fun dateToString(value: LocalDate?): String? = value?.toString()
    @TypeConverter fun dateFromString(value: String?): LocalDate? = value?.let(LocalDate::parse)
}
