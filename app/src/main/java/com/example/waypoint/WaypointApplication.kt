package com.example.waypoint

import android.app.Application
import com.example.waypoint.core.database.user.UserDatabase
import com.example.waypoint.core.database.world.ImportedWorldDatabaseSource
import com.example.waypoint.core.database.world.WorldDatabaseFileManager
import com.example.waypoint.core.database.world.WorldDatabaseValidator
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.database.world.WorldMapInstallation

class WaypointApplication : Application() {
    val container by lazy {
        val files = WorldDatabaseFileManager(this)
        val repository = WorldDatabaseRepository(
            ImportedWorldDatabaseSource(files), files, WorldDatabaseValidator(), getSharedPreferences("world_database", MODE_PRIVATE)
        )
        AppContainer(
            worldRepository = repository,
            userDatabase = UserDatabase.create(this)
            , mapInstallation = WorldMapInstallation(files, getSharedPreferences("world_database", MODE_PRIVATE), repository)
        )
    }
}

class AppContainer(
    val worldRepository: WorldDatabaseRepository,
    val userDatabase: UserDatabase,
    val mapInstallation: WorldMapInstallation,
)
