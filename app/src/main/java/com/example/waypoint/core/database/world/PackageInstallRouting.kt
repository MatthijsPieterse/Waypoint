package com.example.waypoint.core.database.world

/** States that must use the atomic manifest, PMTiles, and SQLite installer. */
internal fun WorldDatabaseStartup.requiresAtomicPackageInstall(): Boolean = when (this) {
    WorldDatabaseStartup.DatabaseMissing,
    WorldDatabaseStartup.AwaitingSelection,
    WorldDatabaseStartup.ImportCancelled,
    is WorldDatabaseStartup.ImportFailed,
    is WorldDatabaseStartup.ExistingDatabaseInvalid -> true
    else -> false
}

internal fun WorldDatabaseStartup.packageInstallError(): String? = when (this) {
    is WorldDatabaseStartup.ImportFailed -> message
    is WorldDatabaseStartup.ExistingDatabaseInvalid -> message
    else -> null
}