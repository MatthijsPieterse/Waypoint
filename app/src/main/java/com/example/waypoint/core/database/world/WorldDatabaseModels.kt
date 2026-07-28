package com.example.waypoint.core.database.world

import java.io.File

data class ResolvedWorldDatabase(
    val file: File,
    val sourceId: String,
    val expectedBytes: Long,
)

data class WorldDatabaseDiagnostics(
    val databaseVersion: String?,
    val fileBytes: Long,
    val tableCounts: Map<String, Long>,
    val validationDurationMs: Long,
    val sourceId: String,
    val pipelineVersion: String? = null,
    val sha256: String? = null,
    val importedAtEpochMs: Long? = null,
)

sealed interface WorldDatabaseStartup {
    data object DatabaseMissing : WorldDatabaseStartup
    data object AwaitingSelection : WorldDatabaseStartup
    data object PreparingImport : WorldDatabaseStartup
    data class Importing(val bytesCopied: Long, val totalBytes: Long?) : WorldDatabaseStartup
    data object Validating : WorldDatabaseStartup
    data class Ready(val diagnostics: WorldDatabaseDiagnostics) : WorldDatabaseStartup
    data object ImportCancelled : WorldDatabaseStartup
    data class ImportFailed(val message: String, val recoverable: Boolean = true) : WorldDatabaseStartup
    data class ExistingDatabaseInvalid(val message: String) : WorldDatabaseStartup
    data class BuildingSpatialIndex(val progress: SpatialIndexProgress, val elapsedMs: Long) : WorldDatabaseStartup
    data class SpatialIndexBuildFailed(val message: String) : WorldDatabaseStartup
}

class WorldDatabaseException(message: String, cause: Throwable? = null) : Exception(message, cause)
