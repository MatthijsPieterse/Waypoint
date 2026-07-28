package com.example.waypoint.core.database.world

import android.content.Context
import java.io.File

interface WorldDatabaseSource { suspend fun resolve(): File }

class ImportedWorldDatabaseSource(private val fileManager: WorldDatabaseFileManager) : WorldDatabaseSource {
    override suspend fun resolve(): File = fileManager.databaseFile.takeIf { it.isFile }
        ?: throw WorldDatabaseException("No imported world database is installed.")
}

class WorldDatabaseFileManager(context: Context) {
    private val root = context.getExternalFilesDir(null)?.let { File(it, "world") }
    private val legacyDatabaseFile: File get() = requireRoot().let { File(it, "travel-world.sqlite") }
    private val legacyPmtilesFile: File get() = requireRoot().let { File(it, "travel-world-map.pmtiles") }
    val manifestFile: File get() = requireRoot().let { File(it, "travel-world-map.manifest.json") }
    /** Final runtime paths are always declared by the installed manifest; defaults keep v3 recoverable. */
    // The active v4 runtime filenames are stable.  Keeping this non-mutating fallback prevents
    // a transient manifest-detail parse failure from sending a completed v4 installation back
    // through the legacy SQLite path.
    val databaseFile: File get() = installedManifestOrNull()?.runtimeSqlite?.filename?.let { File(requireRoot(), it) }
        ?: File(requireRoot(), "travel-world-mobile.sqlite").takeIf { it.isFile } ?: legacyDatabaseFile
    val pmtilesFile: File get() = installedManifestOrNull()?.pmtiles?.filename?.let { File(requireRoot(), it) }
        ?: File(requireRoot(), "travel-world-map.pmtiles").takeIf { it.isFile } ?: legacyPmtilesFile
    val partialFile: File get() = requireRoot().let { File(it, "runtime-sqlite.part") }
    fun candidateFile(slot: RuntimeFileSlot): File = requireRoot().let { root ->
        File(root, when (slot) {
            RuntimeFileSlot.SQLITE -> "runtime-sqlite.candidate"
            RuntimeFileSlot.PMTILES -> "travel-world-map.pmtiles.candidate"
            RuntimeFileSlot.MANIFEST -> "travel-world-map.manifest.json.candidate"
        })
    }
    fun ensureDirectory(): File = requireRoot().also { if (!it.exists() && !it.mkdirs()) throw WorldDatabaseException("Could not create the app-specific world database directory.") }
    fun availableBytes(): Long = android.os.StatFs(requireRoot().path).availableBytes
    fun removePartial() { partialFile.delete() }
    fun worldDirectory(): File = ensureDirectory()
    /** MapLibre Native 13 reads this directly; this is intentionally not a HTTP URL. */
    fun pmtilesUrl(): String = "pmtiles://file://${pmtilesFile.absolutePath}"
    fun hasPmtilesSet(): Boolean = databaseFile.isFile && pmtilesFile.isFile && manifestFile.isFile
    fun finalFile(slot: RuntimeFileSlot, manifest: WorldMapManifest): File = requireRoot().let { root -> File(root, when (slot) {
        RuntimeFileSlot.SQLITE -> manifest.runtimeSqlite.filename
        RuntimeFileSlot.PMTILES -> manifest.pmtiles.filename
        RuntimeFileSlot.MANIFEST -> manifestFile.name
    }) }
    private fun installedManifestOrNull(): WorldMapManifest? = manifestFile.takeIf { it.isFile }?.let { runCatching { WorldMapManifest.parse(it.readText()) }.getOrNull() }
    private fun requireRoot(): File = root ?: throw WorldDatabaseException("App-specific external storage is unavailable or not mounted. Reconnect storage and retry.")
}

enum class RuntimeFileSlot(val logicalFilename: String) {
    SQLITE("runtime SQLite"),
    PMTILES("travel-world-map.pmtiles"),
    MANIFEST("travel-world-map.manifest.json"),
}
