package com.example.waypoint

import android.app.Application
import com.example.waypoint.core.database.user.UserDatabase
import com.example.waypoint.core.database.world.ImportedWorldDatabaseSource
import com.example.waypoint.core.database.world.SemanticEntityRepository
import com.example.waypoint.core.database.world.WorldDatabaseFileManager
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.database.world.WorldDatabaseValidator
import com.example.waypoint.core.database.world.WorldMapInstallation
import com.example.waypoint.core.status.StatusRepository
import com.example.waypoint.feature.map.PersonalOverlayPreferenceStore
import com.example.waypoint.feature.map.PersonalOverlayRepository
import com.example.waypoint.feature.map.MapSessionCamera

class WaypointApplication : Application() {
    val container by lazy {
        val files = WorldDatabaseFileManager(this)
        val repository = WorldDatabaseRepository(ImportedWorldDatabaseSource(files), files, WorldDatabaseValidator(), getSharedPreferences("world_database", MODE_PRIVATE))
        val user = UserDatabase.create(this)
        val semantic = SemanticEntityRepository(repository)
        AppContainer(repository, user, semantic, StatusRepository(user, semantic), PersonalOverlayRepository(user, repository, PersonalOverlayPreferenceStore(this)), MapSessionCamera(), WorldMapInstallation(files, getSharedPreferences("world_database", MODE_PRIVATE), repository))
    }
}

class AppContainer(
    val worldRepository: WorldDatabaseRepository,
    val userDatabase: UserDatabase,
    val semanticRepository: SemanticEntityRepository,
    val statusRepository: StatusRepository,
    val overlayRepository: PersonalOverlayRepository,
    val mapSessionCamera: MapSessionCamera,
    val mapInstallation: WorldMapInstallation,
)
