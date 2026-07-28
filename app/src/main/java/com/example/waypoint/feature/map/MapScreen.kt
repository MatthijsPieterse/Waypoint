package com.example.waypoint.feature.map

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.waypoint.BuildConfig
import com.example.waypoint.core.database.world.WorldDatabaseFileManager
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File

/** Static basemap is exclusively the manifest-resolved local PMTiles source. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun MapScreen(viewModel: MapViewModel, modifier: Modifier = Modifier, revision: String, onMapActive: (Boolean) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = remember(revision) { WorldDatabaseFileManager(context).pmtilesUrl() }
    var styleJson by remember(revision) { mutableStateOf<String?>(null) }
    var mapError by remember(revision) { mutableStateOf<String?>(null) }
    var debugMap by remember(revision) { mutableStateOf<MapLibreMap?>(null) }
    var debugMapView by remember(revision) { mutableStateOf<MapView?>(null) }
    LaunchedEffect(uri) { styleJson = PmtilesStyle.load(context, uri) }
    LaunchedEffect(Unit) { viewModel.loadInitial() }
    DisposableEffect(revision) { onMapActive(true); onDispose { onMapActive(false) } }
    val scaffold = rememberBottomSheetScaffoldState()
    BottomSheetScaffold(modifier = modifier.fillMaxSize(), scaffoldState = scaffold, sheetPeekHeight = 104.dp, sheetContent = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text("Local OpenMapTiles basemap · revision $revision", style = MaterialTheme.typography.titleSmall)
            Text("One local PMTiles source · z0–14 with normal overzooming · mature OSM Bright base", style = MaterialTheme.typography.labelSmall)
            Text("© OpenStreetMap contributors · © OpenMapTiles", style = MaterialTheme.typography.labelSmall)
            mapError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            val json = styleJson
            if (json == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                OfflineMapView(
                    styleJson = json,
                    revision = revision,
                    onError = { mapError = it },
                    onMapReady = { map, mapView -> debugMap = map; debugMapView = mapView },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Row(Modifier.align(Alignment.TopStart).padding(12.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .92f)).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = viewModel::reloadViewport, label = { Text("South America") })
                if (BuildConfig.DEBUG && debugMap != null && debugMapView != null) {
                    AssistChip(
                        onClick = {
                            MapDebugHarness.runAndWrite(
                                map = debugMap!!,
                                view = debugMapView!!,
                                camera = MapDebugHarness.CameraCase("bogota-z10", -74.08, 4.61, 10.0),
                                directory = File(context.getExternalFilesDir(null), "debug-traces"),
                            )
                        },
                        label = { Text("Trace Bogotá") },
                    )
                }
                Text("Offline", style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.CenterVertically))
            }
            state.selectedDescription?.let { d -> Column(Modifier.align(Alignment.BottomCenter).padding(12.dp).background(MaterialTheme.colorScheme.surface).padding(12.dp)) { Text(d); Button(onClick = viewModel::clearSelection, modifier = Modifier.align(Alignment.End)) { Text("Close") } } }
        }
    }
}

@Composable
private fun OfflineMapView(
    styleJson: String,
    revision: String,
    onError: (String) -> Unit,
    onMapReady: (MapLibreMap, MapView) -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val mapView = remember(revision) {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            onCreate(null)
            onStart()
            onResume()
        }
    }
    DisposableEffect(mapView) { onDispose { mapView.onPause(); mapView.onStop(); mapView.onDestroy() } }
    // Configure in the factory, rather than AndroidView's update lambda: recomposition must not
    // recreate the source or style.
    AndroidView(factory = {
        mapView.apply {
            getMapAsync { map ->
                configureOfflineMap(map, this, styleJson, onError)
                onMapReady(map, this)
            }
        }
    }, modifier = modifier)
}

private fun configureOfflineMap(map: MapLibreMap, view: MapView, styleJson: String, onError: (String) -> Unit) {
    map.setMinZoomPreference(0.0)
    map.setMaxZoomPreference(18.0)
    map.setCameraPosition(CameraPosition.Builder().target(LatLng(-20.0, -60.0)).zoom(2.25).build())
    if (BuildConfig.DEBUG) MapDebugHarness.attach(map, view)
    // The String overload is a style URL. Explicitly load the locally generated JSON document.
    map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
        if (style.getSource(PmtilesStyle.SOURCE) == null) onError("OpenMapTiles source was not created")
        if (BuildConfig.DEBUG) MapDebugHarness.recordStyleLoaded(style)
    }
}
