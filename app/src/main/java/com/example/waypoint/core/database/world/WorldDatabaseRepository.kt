package com.example.waypoint.core.database.world

import android.content.ContentResolver
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

class WorldDatabaseRepository(
    private val source: WorldDatabaseSource,
    private val files: WorldDatabaseFileManager,
    private val validator: WorldDatabaseValidator,
    private val preferences: android.content.SharedPreferences,
) {
    private val _startup = MutableStateFlow<WorldDatabaseStartup>(WorldDatabaseStartup.DatabaseMissing)
    val startup: StateFlow<WorldDatabaseStartup> = _startup.asStateFlow()
    private var database: SQLiteDatabase? = null
    private var resolvedFile: java.io.File? = null
    private var identity: String? = null
    private var spatial: WorldMapSpatialIndex? = null

    suspend fun initialize(): WorldDatabaseDiagnostics? = withContext(Dispatchers.IO) {
        val file = runCatching { source.resolve() }.getOrNull() ?: run { _startup.value = WorldDatabaseStartup.DatabaseMissing; return@withContext null }
        if (file.length() != preferences.getLong("world_size", -1L)) { _startup.value = WorldDatabaseStartup.ExistingDatabaseInvalid("Installed database size changed. Replace it from the setup screen."); return@withContext null }
        _startup.value = WorldDatabaseStartup.Validating
        // Startup must validate the already-installed v4 semantic SQLite as v4 even when a
        // later manifest-detail check is unavailable.  This is intentionally read-only and
        // never promotes, replaces, or changes the installation generation.
        val format4 = file.name == "travel-world-mobile.sqlite" || runCatching { Regex("\\\"format_version\\\"\\s*:\\s*4").containsMatchIn(files.manifestFile.readText()) }.getOrDefault(false)
        // The generation's SQLite hash and full PRAGMA checks were completed during atomic map
        // publication. Cold start only needs a structural, read-only contract check; repeating
        // integrity_check + quick_check on every launch delays the offline map substantially.
        // A proposed replacement still runs the full validator in WorldMapSetValidator.
        runCatching { validator.validate(file, format4 = format4, fullIntegrity = false) }.fold(
            onSuccess = { ready(file, it).also { if (!files.hasPmtilesSet()) ensureSpatial(file) } },
            onFailure = { _startup.value = WorldDatabaseStartup.ExistingDatabaseInvalid(it.message ?: "Installed database is invalid."); null },
        )
    }
    fun beginSelection() { _startup.value = WorldDatabaseStartup.AwaitingSelection }
    fun selectionCancelled() { _startup.value = WorldDatabaseStartup.ImportCancelled }
    suspend fun import(uri: Uri, resolver: ContentResolver, totalBytes: Long?): WorldDatabaseDiagnostics? = withContext(Dispatchers.IO) {
        _startup.value = WorldDatabaseStartup.PreparingImport
        val destination = try { files.ensureDirectory(); files.databaseFile } catch (e: Exception) { _startup.value = WorldDatabaseStartup.ImportFailed(e.message ?: "Storage unavailable"); return@withContext null }
        val required = (totalBytes ?: 0L) + 64L * 1024 * 1024
        if (totalBytes != null && files.availableBytes() < required) { _startup.value = WorldDatabaseStartup.ImportFailed("Insufficient destination storage. Need ${required / 1024 / 1024} MiB free."); return@withContext null }
        files.removePartial()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            resolver.openInputStream(uri)?.use { input -> FileOutputStream(files.partialFile).use { output ->
                val buffer = ByteArray(1024 * 1024); var copied = 0L; var last = 0L
                while (true) { coroutineContext.ensureActive(); val n = input.read(buffer); if (n < 0) break; output.write(buffer,0,n); digest.update(buffer,0,n); copied += n
                    if (copied - last >= 8L * 1024 * 1024) { _startup.value = WorldDatabaseStartup.Importing(copied,totalBytes); last = copied }
                }; output.fd.sync(); _startup.value = WorldDatabaseStartup.Importing(copied,totalBytes)
            } } ?: throw WorldDatabaseException("The selected document could not be opened.")
            _startup.value = WorldDatabaseStartup.Validating
            val diagnostics = validator.validate(files.partialFile)
            if (destination.exists() && !destination.delete()) throw WorldDatabaseException("Could not replace the installed database.")
            if (!files.partialFile.renameTo(destination)) throw WorldDatabaseException("Could not finalize the imported database.")
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            preferences.edit().putLong("world_size", destination.length()).putString("world_sha256", hash).putString("world_version", diagnostics.databaseVersion).putString("world_pipeline", diagnostics.pipelineVersion).putLong("world_imported_at", System.currentTimeMillis()).apply()
            ready(destination, diagnostics.copy(sha256=hash, importedAtEpochMs=preferences.getLong("world_imported_at",0))).also { if (!files.hasPmtilesSet()) ensureSpatial(destination) }
        } catch (e: kotlinx.coroutines.CancellationException) { files.removePartial(); _startup.value = WorldDatabaseStartup.ImportCancelled; throw e
        } catch (e: Exception) { files.removePartial(); _startup.value = WorldDatabaseStartup.ImportFailed(e.message ?: "Import failed."); null }
    }
    private fun ready(file: java.io.File, diagnostics: WorldDatabaseDiagnostics): WorldDatabaseDiagnostics { database?.close(); database=SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY); resolvedFile=file; identity="${file.length()}:${diagnostics.databaseVersion}:${preferences.getString("world_sha256","")}"; val withStored=diagnostics.copy(sha256=preferences.getString("world_sha256",null),importedAtEpochMs=preferences.getLong("world_imported_at",0)); _startup.value=WorldDatabaseStartup.Ready(withStored); return withStored }
    private suspend fun ensureSpatial(file:java.io.File){ val index=WorldMapSpatialIndex(files.worldDirectory()); val key=identity?:return; if(index.isValid(key)){spatial=index;return}; val started=System.nanoTime(); runCatching{index.build(file,key){p->_startup.value=WorldDatabaseStartup.BuildingSpatialIndex(p,(System.nanoTime()-started)/1_000_000)}}.onSuccess{spatial=index; _startup.value=WorldDatabaseStartup.Ready(WorldDatabaseDiagnostics(preferences.getString("world_version",null),file.length(),emptyMap(),0,"imported"))}.onFailure{_startup.value=WorldDatabaseStartup.SpatialIndexBuildFailed(it.message?:"Map index build failed")}}
    fun databaseOrNull(): SQLiteDatabase? = database
    fun spatialIndexOrNull(): WorldMapSpatialIndex? = spatial
    /** Called by the map-set publisher before an installed SQLite file is moved. */
    fun closeForReplacement() { database?.close(); database = null; resolvedFile = null; spatial = null }
    fun reportFailure(error: Throwable) { _startup.value = WorldDatabaseStartup.ImportFailed(error.message ?: "Startup failed.") }
}
