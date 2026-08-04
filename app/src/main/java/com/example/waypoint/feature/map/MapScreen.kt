package com.example.waypoint.feature.map

import android.Manifest
import android.graphics.PointF
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.toColorInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.TravelStatus
import com.example.waypoint.core.database.world.SemanticSearchRanking
import com.example.waypoint.core.database.world.WorldDatabaseFileManager
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/** The only place search lives is this overlay at the top of the map. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun MapScreen(viewModel: MapViewModel, modifier: Modifier = Modifier, revision: String, onMapActive: (Boolean) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = remember(revision) { WorldDatabaseFileManager(context).pmtilesUrl() }
    val cameraTopPaddingPx = MapCameraViewport.topPaddingPx(LocalDensity.current.density)
    var styleJson by remember(revision) { mutableStateOf<String?>(null) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var coldStartMap by remember { mutableStateOf<MapLibreMap?>(null) }
    val applyForegroundLocation: (MapLibreMap) -> Unit = remember(context, cameraTopPaddingPx, viewModel) {
        { targetMap -> ForegroundLocation.once(context) { location ->
            if (location != null && viewModel.applyColdLocation(location.latitude, location.longitude, 8.0)) {
                targetMap.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                    .target(LatLng(location.latitude, location.longitude)).zoom(8.0)
                    .padding(0.0, cameraTopPaddingPx.toDouble(), 0.0, 0.0).build()))
            }
        } }
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        coldStartMap?.let { ready ->
            if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true || grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true) applyForegroundLocation(ready)
        }
    }
    val renderedLabels = remember { MapLibreRenderedLabelQuery { map } }
    val overlayController = remember { PersonalOverlayMapController(viewModel::selectOverlayPin) }
    LaunchedEffect(uri) { styleJson = PmtilesStyle.load(context, uri) }
    LaunchedEffect(Unit) { viewModel.loadInitial() }
    DisposableEffect(revision) { onMapActive(true); onDispose { onMapActive(false) } }
    LaunchedEffect(state.overlays, map) { map?.let { overlayController.render(state.overlays, it.cameraPosition.zoom) } }
    LaunchedEffect(map) {
        val ready = map ?: return@LaunchedEffect
        if (!viewModel.beginColdLocationRequest()) return@LaunchedEffect
        coldStartMap = ready
        if (ForegroundLocation.hasPermission(context)) applyForegroundLocation(ready)
        else locationPermissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }
    LaunchedEffect(state.cameraTarget, map) {
        val target = state.cameraTarget ?: return@LaunchedEffect
        map?.animateCamera(
            target.bounds?.takeUnless { it.crossesDateline }?.let { bounds ->
                CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().include(LatLng(bounds.south, bounds.west)).include(LatLng(bounds.north, bounds.east)).build(), 48)
            } ?: CameraUpdateFactory.newLatLngZoom(LatLng(target.latitude, target.longitude), target.zoom)
        )
        viewModel.consumeCameraTarget()
    }
    Box(modifier.fillMaxSize()) {
        styleJson?.let { OfflineMapView(it, revision, viewModel.lastCamera(), cameraTopPaddingPx, { ready, style -> map = ready; overlayController.attach(ready, style) }, { camera -> camera.target?.let { target -> viewModel.rememberCamera(target.latitude, target.longitude, camera.zoom, camera.bearing, camera.tilt); overlayController.render(state.overlays, camera.zoom) } }, viewModel::markUserCameraMoved, { point -> if (!overlayController.handleTap(point)) viewModel.onMapTap(renderedLabels, point) }, Modifier.fillMaxSize()) }
            ?: CircularProgressIndicator(Modifier.align(Alignment.Center))
        SearchOverlay(state, viewModel, { map?.searchContext() }, Modifier.align(Alignment.TopCenter).padding(12.dp).fillMaxWidth())
        PersonalOverlayPanel(state.overlays, viewModel, Modifier.align(Alignment.TopEnd).padding(top = 128.dp, end = 12.dp))
    }
    state.selected?.let { EntityActionSheet(it, state.noteDraft, viewModel) }
    if (state.ambiguity.isNotEmpty()) AmbiguityChooser(state.ambiguity, viewModel)
}

@Composable
private fun SearchOverlay(state: MapUiState, viewModel: MapViewModel, liveContext: () -> SemanticSearchRanking.Context?, modifier: Modifier) =
    Column(modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .97f), MaterialTheme.shapes.large).padding(8.dp)) {
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = { viewModel.search(it, liveContext()) },
            singleLine = true,
            maxLines = 1,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { viewModel.submitSearch() }),
            label = { Text("Search places") },
            modifier = Modifier.fillMaxWidth().testTag("mapSearch"),
        )
        if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.searchError?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
        if (state.suggestions.isNotEmpty()) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag("searchSuggestions")) {
                items(state.suggestions, key = { "${it.type}:${it.id}" }) { entity ->
                    SearchResultRow(entity, onClick = { viewModel.choose(entity) })
                    HorizontalDivider()
                }
            }
        }
    }

@Composable
private fun SearchResultRow(entity: com.example.waypoint.core.database.world.SemanticEntity, onClick: () -> Unit) {
    val detail = listOfNotNull(
        entity.englishName?.takeIf { !it.equals(entity.localName, ignoreCase = true) },
        entity.type.name.lowercase().replace('_', ' '),
        entity.hierarchy.takeIf { it.isNotBlank() },
    ).joinToString(" | ")
    ListItem(
        headlineContent = { Text(entity.localName, style = MaterialTheme.typography.titleMedium) },
        supportingContent = { Text(detail, style = MaterialTheme.typography.bodySmall) },
        modifier = Modifier.fillMaxWidth()
            .semantics { contentDescription = "${entity.localName}, $detail" }
            .clickable(onClick = onClick)
            .testTag("search-${entity.type}-${entity.id}"),
    )
}

@Composable
private fun AmbiguityChooser(candidates: List<com.example.waypoint.core.database.world.SemanticEntity>, viewModel: MapViewModel) = AlertDialog(
    onDismissRequest = viewModel::dismissAmbiguity,
    title = { Text("Choose place") },
    text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(candidates, key = { "${it.type}:${it.id}" }) { entity ->
                SearchResultRow(entity) { viewModel.chooseAmbiguity(entity) }
            }
        }
    },
    confirmButton = { TextButton(onClick = viewModel::dismissAmbiguity) { Text("Cancel") } },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EntityActionSheet(selected: SelectedEntity, draft: String, viewModel: MapViewModel) = ModalBottomSheet(onDismissRequest = viewModel::clearSelection) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(selected.entity.localName, style = MaterialTheme.typography.headlineSmall)
        selected.entity.englishName?.takeIf { !it.equals(selected.entity.localName, ignoreCase = true) }?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        Text(listOf(selected.entity.type.name.lowercase().replace('_', ' '), selected.entity.hierarchy).filter { it.isNotBlank() }.joinToString(" | "), style = MaterialTheme.typography.bodyMedium)
        Text("Current status: ${selected.effective?.displayName() ?: "Unmarked"}", style = MaterialTheme.typography.titleMedium)
        if (!selected.availableInActivePackage) Text("This place is not in the active offline package; saved details are shown.", style = MaterialTheme.typography.bodySmall)
        selected.explanation?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (selected.entity.type != GeographicEntityType.WORLD_REGION) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TravelStatus.entries.forEach { status ->
                FilterChip(selected = selected.fallback == status, onClick = { viewModel.setStatus(status) }, label = { Text(status.displayName()) })
            }
        }
        Text("Note", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = draft,
            onValueChange = viewModel::changeNote,
            label = { Text("Add a private note") },
            minLines = 3,
            maxLines = 7,
            modifier = Modifier.fillMaxWidth().heightIn(min = 112.dp, max = 220.dp).testTag("entityNote"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.align(Alignment.End)) {
            TextButton(onClick = viewModel::deleteNote, enabled = draft.isNotBlank() || selected.note != null) { Text("Clear") }
            TextButton(onClick = viewModel::saveNote) { Text("Save note") }
            TextButton(onClick = viewModel::clearSelection) { Text("Close") }
        }
    }
}

@Composable
private fun OfflineMapView(styleJson: String, revision: String, initialCamera: CameraTarget?, cameraTopPaddingPx: Int, onMapReady: (MapLibreMap, Style) -> Unit, onCameraChanged: (CameraPosition) -> Unit, onUserGesture: () -> Unit, onTap: (PointF) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val mapView = remember(revision) { MapLibre.getInstance(context.applicationContext); MapView(context).apply { layoutParams = ViewGroup.LayoutParams(-1, -1); onCreate(null); onStart(); onResume() } }
    DisposableEffect(mapView) { onDispose { mapView.onPause(); mapView.onStop(); mapView.onDestroy() } }
    AndroidView(factory = { mapView.apply { getMapAsync { map ->
        map.setMinZoomPreference(0.0); map.setMaxZoomPreference(18.0)
        map.setCameraPosition(CameraPosition.Builder().target(LatLng(initialCamera?.latitude ?: 0.0, initialCamera?.longitude ?: 0.0)).zoom(initialCamera?.zoom ?: 2.0).bearing(initialCamera?.bearing ?: 0.0).tilt(initialCamera?.tilt ?: 0.0).padding(0.0, cameraTopPaddingPx.toDouble(), 0.0, 0.0).build())
        map.setStyle(Style.Builder().fromJson(styleJson)) { style -> onMapReady(map, style) }
        map.addOnMapClickListener { point -> onTap(map.projection.toScreenLocation(point)); true }
        map.addOnCameraMoveStartedListener { reason -> if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) onUserGesture() }
        map.addOnCameraIdleListener { onCameraChanged(map.cameraPosition) }

    } } }, modifier = modifier)
}

private fun MapLibreMap.searchContext(): SemanticSearchRanking.Context {
    val camera = cameraPosition.target
    val bounds = projection.visibleRegion.latLngBounds
    return SemanticSearchRanking.Context(
        camera?.latitude,
        camera?.longitude,
        SemanticSearchRanking.Viewport(bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast),
    )
}
@Composable
private fun PersonalOverlayPanel(state: PersonalOverlayState, viewModel: MapViewModel, modifier: Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, horizontalAlignment = Alignment.End) {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = .94f), MaterialTheme.shapes.medium).semantics { contentDescription = "Personal map overlays" }) { Text("Overlays") }
        if (expanded) Column(Modifier.padding(top = 6.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .96f), MaterialTheme.shapes.medium).padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("Personal map", style = MaterialTheme.typography.titleSmall)
            OverlayToggle("World-region fills", state.preferences.worldRegions, enabled = false, detail = "Offline geometry unavailable") { }
            OverlayToggle("Country fills", state.preferences.countries) { value -> viewModel.updateOverlayPreferences { it.copy(countries = value) } }
            OverlayToggle("Administrative-region fills", state.preferences.adminRegions) { value -> viewModel.updateOverlayPreferences { it.copy(adminRegions = value) } }
            OverlayToggle("Settlement pins", state.preferences.settlementPins) { value -> viewModel.updateOverlayPreferences { it.copy(settlementPins = value) } }
            OverlayToggle("Pin clustering", state.preferences.clustering, enabled = state.preferences.settlementPins) { value -> viewModel.updateOverlayPreferences { it.copy(clustering = value) } }
            StatusLegend()
        }
    }
}

@Composable
private fun OverlayToggle(label: String, checked: Boolean, enabled: Boolean = true, detail: String? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().semantics { contentDescription = "$label, ${if (checked) "on" else "off"}${detail?.let { ", $it" }.orEmpty()}" },
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) { Text(label, style = MaterialTheme.typography.bodySmall); detail?.let { Text(it, style = MaterialTheme.typography.labelSmall) } }
    Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
}

@Composable
private fun StatusLegend() = Column(Modifier.padding(top = 8.dp, bottom = 2.dp).semantics { contentDescription = "Status legend: map pins for Lived in, Visited, Planned" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("Status legend", style = MaterialTheme.typography.labelLarge)
    StatusVisuals.ordered.forEach { visual ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            PinLegendSwatch(visual)
            Text(visual.label, color = androidx.compose.ui.graphics.Color(visual.color.toColorInt()), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun PinLegendSwatch(visual: StatusVisual) = Canvas(Modifier.size(width = 22.dp, height = 26.dp).semantics { contentDescription = "${visual.label} map pin" }) {
    val path = Path().apply {
        moveTo(size.width / 2f, 1f)
        cubicTo(size.width - 1f, 1f, size.width - 1f, size.height * .55f, size.width / 2f, size.height - 1f)
        cubicTo(1f, size.height * .55f, 1f, 1f, size.width / 2f, 1f)
        close()
    }
    drawPath(path, color = androidx.compose.ui.graphics.Color(visual.color.toColorInt()))
    drawPath(path, color = androidx.compose.ui.graphics.Color.White, style = Stroke(width = 1.6f))
    drawCircle(androidx.compose.ui.graphics.Color.White, radius = size.width * .16f, center = Offset(size.width / 2f, size.height * .32f))
}
