package com.example.waypoint.core.database.world

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream

data class RuntimeFileInfo(val slot: RuntimeFileSlot, val path: String, val bytes: Long, val sha256: String?, val detail: String)
enum class CandidateSource { INSTALLED, PENDING, ABSENT, INVALID, COPY_IN_PROGRESS }
data class PendingCandidate(val slot: RuntimeFileSlot, val path: String, val bytes: Long, val sha256: String?, val source: CandidateSource, val detail: String)
data class MapDataSnapshot(val installationGeneration: Long = 0, val contentIdentity: String = "unknown", val installationDetail: String = "Not inspected", val files: List<RuntimeFileInfo> = emptyList(), val pending: Map<RuntimeFileSlot, PendingCandidate> = emptyMap(), val latestError: String? = null)
sealed interface WorldMapInstallationState {
    data object Checking : WorldMapInstallationState; data object Missing : WorldMapInstallationState
    data class Copying(val snapshot: MapDataSnapshot, val slot: RuntimeFileSlot) : WorldMapInstallationState
    data class Replacing(val snapshot: MapDataSnapshot) : WorldMapInstallationState
    data class Ready(val snapshot: MapDataSnapshot) : WorldMapInstallationState
    data class Invalid(val message: String, val snapshot: MapDataSnapshot = MapDataSnapshot()) : WorldMapInstallationState
}

/** Three-file transaction: candidates are immutable until all identities validate; manifest publishes last. */
class WorldMapInstallation(private val files: WorldDatabaseFileManager, private val prefs: android.content.SharedPreferences, private val databaseRepository: WorldDatabaseRepository) {
    private val _state = MutableStateFlow<WorldMapInstallationState>(WorldMapInstallationState.Checking)
    val state: StateFlow<WorldMapInstallationState> = _state
    private var mapActive = false
    private var mapDisposed: CompletableDeferred<Unit>? = null

    suspend fun inspect() = withContext(Dispatchers.IO) {
        val pending = pendingCandidates()
        val installed = if (files.hasPmtilesSet()) runCatching(::fastInstalledSnapshot).getOrElse { _state.value = WorldMapInstallationState.Invalid(it.message ?: "Installed map set is invalid.", MapDataSnapshot(pending=pending)); return@withContext } else null
        if (pending.isEmpty()) {
            _state.value = installed?.let(WorldMapInstallationState::Ready) ?: WorldMapInstallationState.Missing
            return@withContext
        }
        validateAndPublish(installed ?: MapDataSnapshot(pending=pending, latestError="Restored pending package candidates."), pending)
    }
    fun setMapActive(active: Boolean) { mapActive = active; if (!active) mapDisposed?.complete(Unit) }

    suspend fun select(slot: RuntimeFileSlot, uri: Uri, resolver: ContentResolver) = withContext(Dispatchers.IO) {
        val prior = currentSnapshot()
        val candidate = files.candidateFile(slot)
        _state.value = WorldMapInstallationState.Copying(prior.copy(latestError = "Preparing ${slot.logicalFilename}; validation will begin after the copy."), slot)
        val restoredPending = pendingCandidates()
        _state.value = WorldMapInstallationState.Copying(prior.copy(pending = restoredPending + (slot to PendingCandidate(slot,candidate.path,0,null,CandidateSource.COPY_IN_PROGRESS,"Preparing ${slot.logicalFilename}; verification begins immediately after the copy.")), latestError = "Preparing ${slot.logicalFilename}; validation will begin after the copy."), slot)
        try {
            candidate.delete()
            val advertised = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if(c.moveToFirst()&&!c.isNull(0)) c.getLong(0) else null }
            val reserve = (advertised ?: 0L) + 64L * 1024L * 1024L
            if (files.availableBytes() < reserve) throw WorldDatabaseException("Insufficient free storage for ${slot.logicalFilename}.")
            copyStreaming(uri,resolver,candidate,slot,advertised,prior)
            validateCandidate(slot,candidate)
            val sha = WorldMapSetValidator.sha256(candidate)
            val pending = pendingCandidates() + (slot to PendingCandidate(slot,candidate.path,candidate.length(),sha,CandidateSource.PENDING,"Validated candidate: ${candidate.length()} bytes"))
            persistPending(pending)
            validateAndPublish(prior, pending)
        } catch(e:Exception) { candidate.delete(); clearPersisted(slot); _state.value=WorldMapInstallationState.Ready(prior.copy(pending=pendingCandidates(),latestError=e.message ?: "Candidate import failed.")) }
    }
    private suspend fun copyStreaming(uri: Uri, resolver: ContentResolver, target: File, slot: RuntimeFileSlot, total: Long?, prior: MapDataSnapshot) {
        resolver.openInputStream(uri)?.use { input -> FileOutputStream(target).use { out ->
            val buffer=ByteArray(1024*1024); var copied=0L; var reported=0L
            while(true) { val n=input.read(buffer); if(n<0) break; out.write(buffer,0,n); copied += n.toLong()
                if(copied-reported >= 16L*1024L*1024L) { _state.value=WorldMapInstallationState.Copying(prior.copy(latestError="Copying ${slot.logicalFilename}: $copied/${total ?: -1L} bytes"),slot); reported=copied }
            }; out.fd.sync()
        } } ?: throw WorldDatabaseException("The selected document could not be opened.")
    }
    suspend fun discard(slot: RuntimeFileSlot) = withContext(Dispatchers.IO) { files.candidateFile(slot).delete(); clearPersisted(slot); _state.value=WorldMapInstallationState.Ready(currentSnapshot().copy(pending=pendingCandidates())) }
    suspend fun discardAll() = withContext(Dispatchers.IO) { RuntimeFileSlot.entries.forEach { files.candidateFile(it).delete(); clearPersisted(it) }; _state.value=WorldMapInstallationState.Ready(currentSnapshot().copy(pending=emptyMap())) }

    private suspend fun publish(proposed: ProposedSet, pending: Map<RuntimeFileSlot,PendingCandidate>, manifest: WorldMapManifest) {
        val before=currentSnapshot().copy(pending=pending); mapDisposed=CompletableDeferred(); _state.value=WorldMapInstallationState.Replacing(before); if(!mapActive) mapDisposed?.complete(Unit)
        try { withTimeout(8_000) { mapDisposed?.await() } } catch(_:TimeoutCancellationException) { _state.value=WorldMapInstallationState.Ready(before.copy(latestError="Map disposal was not confirmed; files were untouched.")); return }
        val backups=mutableListOf<Pair<File,File>>()
        try {
            databaseRepository.closeForReplacement()
            // PMTiles and SQLite are first; the switched manifest is the commit record and is always last.
            listOf(RuntimeFileSlot.PMTILES,RuntimeFileSlot.SQLITE,RuntimeFileSlot.MANIFEST).forEach { slot ->
                val source=proposed.forSlot(slot).file; val target=files.finalFile(slot,manifest); target.parentFile?.mkdirs(); val backup=File(target.parentFile,"${target.name}.rollback")
                backup.delete(); if(target.exists()) { if(!target.renameTo(backup)) throw WorldDatabaseException("Could not stage ${target.name}."); backups += target to backup }
                if(!source.renameTo(target)) throw WorldDatabaseException("Could not publish ${target.name}.")
            }
            val activeManifest=files.manifestFile
            val finalPm=File(activeManifest.parentFile,manifest.pmtiles.filename); val finalDb=File(activeManifest.parentFile,manifest.runtimeSqlite.filename)
            verifyPublishedSet(activeManifest, finalPm, finalDb, manifest)
            val content=manifest.pmtiles.sha256; val generation=nextGeneration()
            prefs.edit().putLong("world_size",finalDb.length()).putString("world_sha256",manifest.runtimeSqlite.sha256).putString("map_data_content_identity",content).putLong("map_data_generation",generation).apply()
            databaseRepository.initialize()
            backups.forEach { (_,backup) -> backup.delete() }; RuntimeFileSlot.entries.forEach { files.candidateFile(it).delete(); clearPersisted(it) }
            _state.value=WorldMapInstallationState.Ready(fastInstalledSnapshot()); Log.i("WorldMapInstall","publicationComplete=true generation=$generation source=${finalPm.path}")
        } catch(e:Exception) {
            // Restore each old artifact, and restore old manifest last so recovery never exposes a mixed active set.
            backups.filter { it.first.name != files.manifestFile.name }.forEach { (target,backup) -> target.delete(); backup.renameTo(target) }
            backups.filter { it.first.name == files.manifestFile.name }.forEach { (target,backup) -> target.delete(); backup.renameTo(target) }
            databaseRepository.initialize(); _state.value=WorldMapInstallationState.Ready(before.copy(latestError="Publication rolled back: ${e.message}"))
        } finally { mapDisposed=null }
    }
    private fun validateCandidate(slot:RuntimeFileSlot,file:File) { when(slot) {
        RuntimeFileSlot.PMTILES -> if(!file.inputStream().use { it.readHeader(8) }.contentEquals(byteArrayOf(0x50,0x4d,0x54,0x69,0x6c,0x65,0x73,0x03))) throw WorldDatabaseException("Selected file is not PMTiles v3.")
        RuntimeFileSlot.SQLITE -> if(file.length()<4096L || file.inputStream().use { String(it.readHeader(16)) } != "SQLite format 3\u0000") throw WorldDatabaseException("Selected file is not SQLite.")
        RuntimeFileSlot.MANIFEST -> WorldMapManifest.parse(file.readText())
    } }
    private suspend fun validateAndPublish(prior: MapDataSnapshot, pending: Map<RuntimeFileSlot, PendingCandidate>) {
        _state.value=WorldMapInstallationState.Copying(prior.copy(pending=pending,latestError="Verifying package checksums and semantic SQLite integrity. This can take several minutes for a large PMTiles archive."),RuntimeFileSlot.MANIFEST)
        val proposed = proposedSnapshot(pending); logProposedSet("validate",proposed,pending)
        val manifest = runCatching { WorldMapSetValidator.validate(proposed.manifest.file,proposed.pmtiles.file,proposed.sqlite.file) }.getOrElse { e ->
            _state.value=WorldMapInstallationState.Ready(prior.copy(pending=pending,latestError="Waiting for complete or matching set: ${e.message}. ${proposed.describe()}")); return
        }
        if (!canPromote(pending,manifest)) { _state.value=WorldMapInstallationState.Ready(prior.copy(pending=pending,latestError="Waiting for all PMTiles, mobile SQLite, and format-4 manifest candidates.")); return }
        publish(proposed,pending,manifest)
    }
    private fun verifyPublishedSet(manifestFile: File, pmtilesFile: File, sqliteFile: File, expected: WorldMapManifest) {
        val published=WorldMapManifest.parse(manifestFile.readText())
        if (published.pmtiles != expected.pmtiles || published.runtimeSqlite != expected.runtimeSqlite || pmtilesFile.name != expected.pmtiles.filename || sqliteFile.name != expected.runtimeSqlite.filename || pmtilesFile.length() != expected.pmtiles.bytes || sqliteFile.length() != expected.runtimeSqlite.bytes) throw WorldDatabaseException("Published map set does not match the verified candidate set.")
        if (!pmtilesFile.inputStream().use { it.readHeader(8) }.contentEquals(byteArrayOf(0x50,0x4d,0x54,0x69,0x6c,0x65,0x73,0x03))) throw WorldDatabaseException("Published map archive is not PMTiles v3.")
    }
    private fun canPromote(pending:Map<RuntimeFileSlot,PendingCandidate>, manifest:WorldMapManifest) = manifest !is WorldMapManifest.V4 || RuntimeFileSlot.entries.all { pending[it]?.source == CandidateSource.PENDING }
    private fun pendingCandidates():Map<RuntimeFileSlot,PendingCandidate> = RuntimeFileSlot.entries.mapNotNull { slot ->
        val f=files.candidateFile(slot); val remembered=prefs.getString("pending_${slot.name}_path",null); val bytes=prefs.getLong("pending_${slot.name}_bytes",-1L); val sha=prefs.getString("pending_${slot.name}_sha256",null)
        when { f.isFile && remembered == f.path && bytes == f.length() && !sha.isNullOrBlank() -> slot to PendingCandidate(slot,f.path,bytes,sha,CandidateSource.PENDING,"Restored staged candidate"); f.isFile -> slot to PendingCandidate(slot,f.path,f.length(),WorldMapSetValidator.sha256(f),CandidateSource.PENDING,"Restored validated candidate"); remembered != null -> slot to PendingCandidate(slot,remembered,0,null,CandidateSource.INVALID,"Stale candidate metadata"); else -> null }
    }.toMap()
    private fun currentSnapshot():MapDataSnapshot = when(val s=_state.value) { is WorldMapInstallationState.Ready->s.snapshot; is WorldMapInstallationState.Copying->s.snapshot; is WorldMapInstallationState.Replacing->s.snapshot; is WorldMapInstallationState.Invalid->s.snapshot; else->MapDataSnapshot() }
    private data class ProposedComponent(val slot:RuntimeFileSlot,val file:File,val source:CandidateSource)
    private data class ProposedSet(val sqlite:ProposedComponent,val pmtiles:ProposedComponent,val manifest:ProposedComponent) { fun forSlot(slot:RuntimeFileSlot)=when(slot){RuntimeFileSlot.SQLITE->sqlite;RuntimeFileSlot.PMTILES->pmtiles;RuntimeFileSlot.MANIFEST->manifest}; fun describe()="proposed=[PMTiles=${pmtiles.source}:${pmtiles.file.length()}, SQLite=${sqlite.source}:${sqlite.file.length()}, Manifest=${manifest.source}:${manifest.file.length()}]" }
    private fun proposedSnapshot(pending: Map<RuntimeFileSlot, PendingCandidate>): ProposedSet {
        val resolved = ProposedSetResolver.resolve(mapOf(RuntimeFileSlot.SQLITE to files.databaseFile, RuntimeFileSlot.PMTILES to files.pmtilesFile, RuntimeFileSlot.MANIFEST to files.manifestFile), pending)
        fun component(file: ProposedFile) = ProposedComponent(file.slot, file.file, file.source)
        return ProposedSet(component(resolved.sqlite), component(resolved.pmtiles), component(resolved.manifest))
    }
    private fun persistPending(pending:Map<RuntimeFileSlot,PendingCandidate>)=prefs.edit().also { e->pending.forEach{(s,c)->e.putString("pending_${s.name}_path",c.path).putLong("pending_${s.name}_bytes",c.bytes).putString("pending_${s.name}_sha256",c.sha256)} }.apply()
    private fun clearPersisted(slot:RuntimeFileSlot)=prefs.edit().remove("pending_${slot.name}_path").remove("pending_${slot.name}_bytes").remove("pending_${slot.name}_sha256").apply()
    private fun logProposedSet(phase:String,p:ProposedSet,pending:Map<RuntimeFileSlot,PendingCandidate>)=Log.i("WorldMapInstall","phase=$phase generation=${prefs.getLong("map_data_generation",0)} ${p.describe()} pending=${pending.keys}")
    private fun installedSnapshot():MapDataSnapshot { val m=WorldMapSetValidator.validate(files.manifestFile,files.pmtilesFile,files.databaseFile); val mapHash=WorldMapSetValidator.sha256(files.pmtilesFile); val generation=prefs.getLong("map_data_generation",0L).takeIf{it>0}?:1L.also{prefs.edit().putLong("map_data_generation",it).apply()}; return MapDataSnapshot(generation,mapHash,"Ready; format ${m.formatVersion} ${if(m is WorldMapManifest.V4) "OpenMapTiles (9 layers)" else "legacy"}",listOf(RuntimeFileInfo(RuntimeFileSlot.SQLITE,files.databaseFile.path,files.databaseFile.length(),WorldMapSetValidator.sha256(files.databaseFile),"Manifest runtime SQLite; integrity checked"),RuntimeFileInfo(RuntimeFileSlot.PMTILES,files.pmtilesFile.path,files.pmtilesFile.length(),mapHash,"PMTiles v3; z${m.minimumZoom}Ã¢â‚¬â€œ${m.maximumZoom}"),RuntimeFileInfo(RuntimeFileSlot.MANIFEST,files.manifestFile.path,files.manifestFile.length(),WorldMapSetValidator.sha256(files.manifestFile),"format ${m.formatVersion}; ${m.validationStatus}")),pendingCandidates()) }
    /**
     * The active generation passed the full three-artifact checksum transaction when it was
     * published. The SQLite repository also runs its integrity check at startup. Repeating a
     * 5 GiB PMTiles digest here makes every cold launch wait minutes, so this read-only check
     * verifies the manifest-declared names, sizes and PMTiles v3 magic and trusts the persisted
     * identity. Candidate publication still uses the full checksum validator.
     */
    private fun fastInstalledSnapshot(): MapDataSnapshot {
        val manifest = WorldMapManifest.parse(files.manifestFile.readText())
        if (files.pmtilesFile.name != manifest.pmtiles.filename || files.databaseFile.name != manifest.runtimeSqlite.filename) {
            throw WorldDatabaseException("Installed map artifact filename does not match the manifest.")
        }
        if (files.pmtilesFile.length() != manifest.pmtiles.bytes || files.databaseFile.length() != manifest.runtimeSqlite.bytes) {
            throw WorldDatabaseException("Installed map artifact size does not match the manifest.")
        }
        val magic = files.pmtilesFile.inputStream().use { it.readHeader(8) }
        if (!magic.contentEquals(byteArrayOf(0x50, 0x4d, 0x54, 0x69, 0x6c, 0x65, 0x73, 0x03))) {
            throw WorldDatabaseException("Installed map archive is not PMTiles v3.")
        }
        if (manifest is WorldMapManifest.V4 && (manifest.schemaName != "OpenMapTiles" || manifest.layers != WorldMapSetValidator.openMapTilesLayers)) {
            throw WorldDatabaseException("Installed format-4 OpenMapTiles layer contract is invalid.")
        }
        val generation = prefs.getLong("map_data_generation", 0L)
        val mapHash = prefs.getString("map_data_content_identity", null) ?: manifest.pmtiles.sha256
        val sqliteHash = prefs.getString("world_sha256", null) ?: manifest.runtimeSqlite.sha256
        return MapDataSnapshot(
            installationGeneration = generation,
            contentIdentity = mapHash,
            installationDetail = "Ready; format ${manifest.formatVersion} ${if (manifest is WorldMapManifest.V4) "OpenMapTiles (9 layers)" else "legacy"}",
            files = listOf(
                RuntimeFileInfo(RuntimeFileSlot.SQLITE, files.databaseFile.path, files.databaseFile.length(), sqliteHash, "Manifest runtime SQLite; integrity checked at startup"),
                RuntimeFileInfo(RuntimeFileSlot.PMTILES, files.pmtilesFile.path, files.pmtilesFile.length(), mapHash, "PMTiles v3; z${manifest.minimumZoom}Ã¢â‚¬â€œ${manifest.maximumZoom}; checksum verified at publish"),
                RuntimeFileInfo(RuntimeFileSlot.MANIFEST, files.manifestFile.path, files.manifestFile.length(), WorldMapSetValidator.sha256(files.manifestFile), "format ${manifest.formatVersion}; ${manifest.validationStatus}"),
            ),
            pending = pendingCandidates(),
        )
    }
    private fun nextGeneration()=prefs.getLong("map_data_generation",0L)+1L
}
