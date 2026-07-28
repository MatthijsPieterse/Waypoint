package com.example.waypoint.feature.map

import android.graphics.RectF
import android.os.SystemClock
import com.example.waypoint.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File
import java.io.FileOutputStream

/** Debug-only deterministic rendered-feature probe. It is never called from release builds. */
object MapDebugHarness {
    data class CameraCase(val id: String, val longitude: Double, val latitude: Double, val zoom: Double)
    private val events = ArrayDeque<JSONObject>()
    private var styleGeneration = 0
    private var sourceGeneration = 0
    private var mapViewGeneration = 0

    fun attach(map: MapLibreMap, view: MapView) {
        if (!BuildConfig.DEBUG) return
        mapViewGeneration++
        view.addOnDidFailLoadingMapListener { error -> event("style_error", "error" to error) }
        view.addOnGlyphsErrorListener { stacks, _, _ -> event("glyph_error", "stacks" to stacks.joinToString()) }
        view.addOnSourceChangedListener { source -> sourceGeneration++; event("source_changed", "source" to source) }
        view.addOnTileActionListener { op, x, y, z, _, _, source -> event("tile", "operation" to op.name, "xyz" to "$z/$x/$y", "source" to source) }
    }

    fun recordStyleLoaded(style: Style) {
        if (!BuildConfig.DEBUG) return
        styleGeneration++
        event("style_loaded", "layers" to style.layers.size, "sources" to style.sources.size)
    }

    /** Moves to an exact camera, waits for idle plus [settleMs], then records full and point queries. */
    fun run(
        map: MapLibreMap,
        view: MapView,
        camera: CameraCase,
        styleLayerIds: Set<String>,
        settleMs: Long = 2_000L,
        outputDirectory: File? = null,
    ) {
        if (!BuildConfig.DEBUG) return
        val started = SystemClock.elapsedRealtime()
        val idle = object : MapLibreMap.OnCameraIdleListener {
            override fun onCameraIdle() {
                view.postDelayed({
                val width = view.width.toFloat(); val height = view.height.toFloat()
                val full = map.queryRenderedFeatures(RectF(0f, 0f, width, height), *styleLayerIds.toTypedArray())
                val center = map.queryRenderedFeatures(RectF(width / 2 - 10, height / 2 - 10, width / 2 + 10, height / 2 + 10), *styleLayerIds.toTypedArray())
                event(
                    "rendered_features",
                    "camera" to "${camera.longitude},${camera.latitude},${camera.zoom}",
                    "full_count" to full.size,
                    "center_count" to center.size,
                    "elapsed_ms" to (SystemClock.elapsedRealtime() - started),
                    "features" to summarize(full),
                    "center_features" to summarize(center),
                )
                map.removeOnCameraIdleListener(this)
                outputDirectory?.let { directory ->
                    map.snapshot { bitmap ->
                        if (bitmap != null) {
                            val screenshot = File(directory, "maplibre-render-${camera.id}.png")
                            directory.mkdirs()
                            FileOutputStream(screenshot).use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                            event("screenshot", "path" to screenshot.path, "camera" to camera.id)
                        } else {
                            event("screenshot_error", "camera" to camera.id, "error" to "MapLibre returned a null bitmap")
                        }
                        writeTrace(directory)
                    }
                }
                }, settleMs)
            }
        }
        map.addOnCameraIdleListener(idle)
        map.setCameraPosition(CameraPosition.Builder().target(LatLng(camera.latitude, camera.longitude)).zoom(camera.zoom).build())
    }

    /** Invoked only from the debug UI. Release builds have neither the control nor side effects. */
    fun runAndWrite(map: MapLibreMap, view: MapView, camera: CameraCase, directory: File) {
        if (!BuildConfig.DEBUG) return
        val layerIds = map.style?.layers?.map { it.id }?.toSet().orEmpty()
        if (layerIds.isEmpty()) {
            event("harness_error", "camera" to camera.id, "error" to "style has no layers")
            writeTrace(directory)
            return
        }
        event("harness_started", "camera" to camera.id, "queried_layers" to layerIds.sorted().joinToString(","))
        run(map, view, camera, layerIds, outputDirectory = directory)
    }

    fun writeTrace(directory: File): File? {
        if (!BuildConfig.DEBUG) return null
        directory.mkdirs()
        return File(directory, "maplibre-render-trace.json").also { out ->
            out.writeText(JSONArray(events.toList()).toString(2))
        }
    }

    private fun summarize(features: List<org.maplibre.geojson.Feature>) = JSONArray().apply {
        features.take(200).forEach { feature ->
            put(JSONObject().apply {
                put("id", feature.id())
                put("properties", feature.properties()?.toString())
                put("stable_summary", feature.properties()?.entrySet()?.sortedBy { it.key }?.joinToString("|") { "${it.key}=${it.value}" })
            })
        }
    }

    private fun event(type: String, vararg values: Pair<String, Any?>) {
        events.addLast(JSONObject().apply { put("type", type); put("style_generation", styleGeneration); put("source_generation", sourceGeneration); put("map_view_generation", mapViewGeneration); put("time_ms", SystemClock.elapsedRealtime()); values.forEach { (key, value) -> put(key, value) } })
        while (events.size > 2_000) events.removeFirst()
    }
}
