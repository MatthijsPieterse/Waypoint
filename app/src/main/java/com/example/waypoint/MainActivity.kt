package com.example.waypoint

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.waypoint.core.database.world.MapDataSnapshot
import com.example.waypoint.core.database.world.PendingCandidate
import com.example.waypoint.core.database.world.RuntimeFileSlot
import com.example.waypoint.core.database.world.WorldDatabaseDiagnostics
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.database.world.WorldDatabaseStartup
import com.example.waypoint.core.database.world.WorldMapInstallation
import com.example.waypoint.core.database.world.WorldMapInstallationState
import com.example.waypoint.core.database.world.packageInstallError
import com.example.waypoint.feature.map.MapScreen
import com.example.waypoint.feature.map.MapViewModel
import com.example.waypoint.feature.marked.MarkedPlacesScreen
import com.example.waypoint.ui.theme.WaypointTheme
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { WaypointTheme { WaypointApp((application as WaypointApplication).container) } }
    }
}

private class StartupViewModel(val repository: WorldDatabaseRepository) : ViewModel() {
    val startup: StateFlow<WorldDatabaseStartup> = repository.startup
    init { viewModelScope.launch { runCatching { repository.initialize() }.onFailure(repository::reportFailure) } }
    fun import(uri: android.net.Uri, resolver: android.content.ContentResolver, size: Long?) = viewModelScope.launch { repository.import(uri, resolver, size) }
    fun selectMap(slot: RuntimeFileSlot, uri: android.net.Uri, resolver: android.content.ContentResolver, installation: WorldMapInstallation) = viewModelScope.launch { installation.select(slot, uri, resolver) }
    fun discard(slot: RuntimeFileSlot, installation: WorldMapInstallation) = viewModelScope.launch { installation.discard(slot) }
    fun discardAll(installation: WorldMapInstallation) = viewModelScope.launch { installation.discardAll() }
}

@Composable
private fun WaypointApp(container: AppContainer) {
    val startup: StartupViewModel = viewModel(factory = factory { StartupViewModel(container.worldRepository) })
    val status by startup.startup.collectAsStateWithLifecycle()
    val mapState by container.mapInstallation.state.collectAsStateWithLifecycle()
    val installProgress = mapState.installationProgress()
    val installCandidates = mapState.pendingCandidates()
    val context = androidx.compose.ui.platform.LocalContext.current
    // Make the atomic package installer available even when a legacy SQLite is rejected.
    androidx.compose.runtime.LaunchedEffect(Unit) { container.mapInstallation.inspect() }
    val selectedMapSlot = remember { mutableStateOf<RuntimeFileSlot?>(null) }
    val mapPicker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedMapSlot.value?.let { slot -> if (uri != null) startup.selectMap(slot, uri, context.contentResolver, container.mapInstallation) }
        selectedMapSlot.value = null
    }
    val choose: (RuntimeFileSlot) -> Unit = { slot -> selectedMapSlot.value = slot; mapPicker.launch(arrayOf("application/octet-stream", "application/json", "application/x-sqlite3", "*/*")) }
    when (val value = status) {
        WorldDatabaseStartup.DatabaseMissing, WorldDatabaseStartup.AwaitingSelection, WorldDatabaseStartup.ImportCancelled -> MapSetupScreen(null, choose, installProgress, installCandidates)
        WorldDatabaseStartup.PreparingImport -> StartupMessage("Preparing database import.")
        is WorldDatabaseStartup.Importing -> ImportProgress(value)
        WorldDatabaseStartup.Validating -> StartupMessage("Validating geographic data integrity.")
        is WorldDatabaseStartup.ImportFailed -> MapSetupScreen(value.packageInstallError(), choose, installProgress, installCandidates)
        is WorldDatabaseStartup.ExistingDatabaseInvalid -> MapSetupScreen(value.packageInstallError(), choose, installProgress, installCandidates)
        is WorldDatabaseStartup.BuildingSpatialIndex -> StartupMessage("Preparing offline map\n${value.progress.layer}: ${value.progress.processed} / ${value.progress.total} (${value.elapsedMs / 1000}s)")
        is WorldDatabaseStartup.SpatialIndexBuildFailed -> StartupMessage(value.message)
        is WorldDatabaseStartup.Ready -> when (val currentMapState = mapState) {
            is WorldMapInstallationState.Ready -> ReadyApp(container, value.diagnostics, currentMapState.snapshot, choose, { startup.discard(it, container.mapInstallation) }, { startup.discardAll(container.mapInstallation) })
            is WorldMapInstallationState.Copying -> ReadyApp(container, value.diagnostics, currentMapState.snapshot, {}, {}, {})
            is WorldMapInstallationState.Replacing -> StartupMessage("Safely disposing the active map before publishing replacement data.")
            WorldMapInstallationState.Checking -> StartupMessage("Checking installed offline map data.")
            WorldMapInstallationState.Missing -> MapSetupScreen(null, choose, installProgress, installCandidates)
            is WorldMapInstallationState.Invalid -> MapSetupScreen(currentMapState.message, choose, installProgress, installCandidates)
        }
    }
}

@Composable private fun MapSetupScreen(error: String?, select: (RuntimeFileSlot) -> Unit, progress: String? = null, candidates: Map<RuntimeFileSlot, PendingCandidate> = emptyMap()) = Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text("Install offline map", style = MaterialTheme.typography.headlineSmall)
    Text("Choose PMTiles, mobile SQLite, and manifest in any order. They remain pending until the complete identity-linked set validates.")
    ImportStatusCard(progress, candidates)
    Button(onClick = { select(RuntimeFileSlot.SQLITE) }) { Text("Choose database file") }
    if (error != null && progress == null) Text(error, color = MaterialTheme.colorScheme.error)
    Button(onClick = { select(RuntimeFileSlot.PMTILES) }) { Text("Choose PMTiles file") }
    Button(onClick = { select(RuntimeFileSlot.MANIFEST) }) { Text("Choose manifest file") }
}
@Composable private fun ImportStatusCard(progress: String?, candidates: Map<RuntimeFileSlot, PendingCandidate>) {
    if (progress == null && candidates.isEmpty()) return
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Package import", style = MaterialTheme.typography.titleMedium)
        progress?.let { Text(it); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (candidates.isEmpty()) {
            Text("Restoring selected filesÃ¢â‚¬Â¦", style = MaterialTheme.typography.bodySmall)
        } else RuntimeFileSlot.entries.forEach { slot ->
            val candidate = candidates[slot]
            Text("${slot.logicalFilename}: ${if (candidate == null) "Not selected" else "Selected (${candidate.bytes} bytes)"}", style = MaterialTheme.typography.bodySmall)
        }
    } }
}@Composable private fun DatabaseSetupScreen(state: WorldDatabaseStartup, select: () -> Unit) = Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text("Install world database", style = MaterialTheme.typography.headlineSmall); Text("Download travel-world.sqlite to your device, then select it.")
    if (state is WorldDatabaseStartup.ImportFailed) Text(state.message, color = MaterialTheme.colorScheme.error)
    if (state is WorldDatabaseStartup.ExistingDatabaseInvalid) Text(state.message, color = MaterialTheme.colorScheme.error)
    Button(onClick = select) { Text("Select database file") }
}
@Composable private fun ImportProgress(state: WorldDatabaseStartup.Importing) = Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center) { Text("Importing database"); state.totalBytes?.let { total -> LinearProgressIndicator(progress = { state.bytesCopied.toFloat() / total }, modifier = Modifier.fillMaxWidth()); Text("${state.bytesCopied / 1024 / 1024} MiB of ${total / 1024 / 1024} MiB") } ?: Text("${state.bytesCopied / 1024 / 1024} MiB copied") }

@Composable
private fun ReadyApp(container: AppContainer, diagnostics: WorldDatabaseDiagnostics, map: MapDataSnapshot, choose: (RuntimeFileSlot) -> Unit, discard: (RuntimeFileSlot) -> Unit, discardAll: () -> Unit) {
    val nav = rememberNavController()
    val items = listOf("map" to "Map", "marked" to "Marked places", "about" to "About")
    Scaffold(bottomBar = { val current by nav.currentBackStackEntryAsState(); NavigationBar { items.forEach { (route, label) -> NavigationBarItem(selected = current?.destination?.route == route, onClick = { nav.navigate(route) { launchSingleTop = true } }, icon = {}, label = { Text(label) }) } } }) { padding ->
        NavHost(navController = nav, startDestination = "map", modifier = Modifier.padding(padding)) {
            composable("map") { val viewModel: MapViewModel = viewModel(factory = mapViewModelFactory(container)); MapScreen(viewModel, revision = "${map.installationGeneration}:${map.contentIdentity.take(12)}", onMapActive = container.mapInstallation::setMapActive) }
            composable("marked") { MarkedPlacesScreen(container.userDatabase) }
            composable("about") { DiagnosticsScreen(diagnostics, map, choose, discard, discardAll) }
        }
    }
}
private fun WorldMapInstallationState.pendingCandidates(): Map<RuntimeFileSlot, PendingCandidate> = when (this) {
    is WorldMapInstallationState.Copying -> snapshot.pending
    is WorldMapInstallationState.Ready -> snapshot.pending
    is WorldMapInstallationState.Replacing -> snapshot.pending
    is WorldMapInstallationState.Invalid -> snapshot.pending
    else -> emptyMap()
}

private fun WorldMapInstallationState.installationProgress(): String? = when (this) {
    is WorldMapInstallationState.Copying -> snapshot.latestError
    is WorldMapInstallationState.Replacing -> "Publishing validated package atomically."
    else -> null
}
@Composable private fun StartupMessage(message: String) = Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { Text(message, style = MaterialTheme.typography.bodyLarge) }
@Composable private fun FoundationScreen(title: String, body: String) = Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(title, style = MaterialTheme.typography.headlineSmall); Text(body) }
@Composable private fun DiagnosticsScreen(diagnostics: WorldDatabaseDiagnostics, map: MapDataSnapshot, choose: (RuntimeFileSlot) -> Unit, discard: (RuntimeFileSlot) -> Unit, discardAll: () -> Unit) = LazyColumn(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    item { Text("Data files and diagnostics", style = MaterialTheme.typography.headlineSmall); Text("Installation: ${map.installationDetail}"); Text("Installation generation: ${map.installationGeneration}"); Text("Content identity: ${map.contentIdentity.take(12)}"); Text("Active source: waypoint-openmaptiles-source (local PMTiles, z0ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Å“14, overzoom enabled)", style = MaterialTheme.typography.labelSmall); Text("Static WKB, static GeoJSON, remote tiles, glyphs, sprites, and network basemap dependencies: inactive", style = MaterialTheme.typography.labelSmall) }
    map.files.forEach { file -> item { Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { Text(if (file.slot == RuntimeFileSlot.SQLITE) "Database" else if (file.slot == RuntimeFileSlot.PMTILES) "Map archive" else "Manifest", style = MaterialTheme.typography.titleMedium); Text(file.slot.logicalFilename); Text(file.path, style = MaterialTheme.typography.labelSmall); Text(if (file.slot == RuntimeFileSlot.MANIFEST) file.detail else "${file.bytes} bytes Ãƒâ€šÃ‚Â· ${file.sha256?.take(12)} Ãƒâ€šÃ‚Â· ${file.detail}", style = MaterialTheme.typography.labelSmall); Button(onClick = { choose(file.slot) }) { Text(if (file.slot == RuntimeFileSlot.SQLITE) "Choose database file" else if (file.slot == RuntimeFileSlot.PMTILES) "Choose PMTiles file" else "Choose manifest file") } } } }
    if (map.pending.isNotEmpty()) { item { Text("Pending candidates", style = MaterialTheme.typography.titleMedium) }; map.pending.values.forEach { candidate -> item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text("${candidate.slot.logicalFilename}: ${candidate.source} Ãƒâ€šÃ‚Â· ${candidate.bytes} bytes Ãƒâ€šÃ‚Â· ${candidate.sha256?.take(12) ?: "unhashed"}\n${candidate.path}\n${candidate.detail}"); Button(onClick = { discard(candidate.slot) }) { Text("Discard") } } } }; item { Button(onClick = discardAll) { Text("Discard all pending candidates") } } }
    map.latestError?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
    item { Text("Database diagnostics", style = MaterialTheme.typography.titleMedium); Text("Version: ${diagnostics.databaseVersion ?: "unknown"}"); Text("Installed size: ${diagnostics.fileBytes / (1024 * 1024)} MiB"); Text("Validation: ${diagnostics.validationDurationMs} ms"); diagnostics.tableCounts.forEach { (table, count) -> Text("$table: $count") }; Text("Source: ${diagnostics.sourceId}", style = MaterialTheme.typography.labelSmall) }
}
private fun <T : ViewModel> factory(create: () -> T): ViewModelProvider.Factory = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T }

private fun mapViewModelFactory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
        MapViewModel(container.worldRepository, container.semanticRepository, container.statusRepository, container.overlayRepository, container.mapSessionCamera, extras.createSavedStateHandle()) as T
}