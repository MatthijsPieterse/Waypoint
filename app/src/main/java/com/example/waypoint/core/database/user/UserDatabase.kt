package com.example.waypoint.core.database.user

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(
    entities = [TripEntity::class, StopEntity::class, ConnectionEntity::class, LinkEntity::class, VisitedEntity::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(UserDatabaseConverters::class)
abstract class UserDatabase : RoomDatabase() {
    abstract fun tripDao(): TripDao
    abstract fun visitedEntityDao(): VisitedEntityDao

    companion object {
        fun create(context: Context): UserDatabase = Room.databaseBuilder(
            context,
            UserDatabase::class.java,
            "waypoint-user.sqlite",
        ).fallbackToDestructiveMigrationOnDowngrade().build()
    }
}
