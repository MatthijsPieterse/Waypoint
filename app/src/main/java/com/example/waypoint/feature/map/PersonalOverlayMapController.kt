package com.example.waypoint.feature.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.TravelStatus
import com.example.waypoint.core.database.world.SemanticRef
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconSize
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.visibility
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource

/** Stable source and layer identities shared by style creation and pin selection. */
internal object PersonalPinLayerContract {
    const val CLUSTER_SOURCE = "personal-settlements-source"
    const val RAW_SOURCE = "personal-settlements-raw-source"
    const val CLUSTER = "personal-settlement-clusters"
    const val CLUSTER_LABEL = "personal-settlement-cluster-count"
    const val CLUSTER_RADIUS_PX = 28
    // Cluster only within the small on-screen overlap radius while raw pins remain available.
    const val CLUSTER_MAX_ZOOM = 22
    fun pinLayerId(band: SettlementPinBand, raw: Boolean) = "personal-settlement-pin-${if (raw) "raw-" else ""}${band.key}"
    val clusteredPinLayers: List<String> = SettlementPinBand.values().map { pinLayerId(it, raw = false) }
    val rawPinLayers: List<String> = SettlementPinBand.values().map { pinLayerId(it, raw = true) }
    val allPinLayers: List<String> = rawPinLayers + clusteredPinLayers
}
/** Keeps every personal place represented while clusters explain local overlap. */
internal object PersonalPinRenderPolicy {
    fun showRawPins(pinsVisible: Boolean): Boolean = pinsVisible
    fun showClusters(pinsVisible: Boolean, clustering: Boolean): Boolean = pinsVisible && clustering
}
/** Runtime status sources: polygons stay below water; pins sit above neutral settlement dots. */
class PersonalOverlayMapController(private val onPinSelected: (SemanticRef) -> Unit) {
    private var style: Style? = null
    private var map: MapLibreMap? = null
    private var state = PersonalOverlayState()
    private var countries = ""
    private var admins = ""
    private var pins = ""
    private val pinImages = StatusVisuals.ordered.associateWith { pinBitmap(it.color) }

    fun attach(map: MapLibreMap, style: Style) {
        this.map = map
        this.style = style
        addSourcesAndLayers(style)
        countries = ""
        admins = ""
        pins = ""
        render(state, map.cameraPosition.zoom)
    }

    fun detach() { style = null; map = null }

    fun render(next: PersonalOverlayState, zoom: Double) {
        state = next
        val current = style ?: return
        update(current, COUNTRY_SOURCE, next.countries) { countries = it }
        update(current, ADMIN_SOURCE, next.adminRegions) { admins = it }
        if (pins != next.settlements) {
            current.getSourceAs<GeoJsonSource>(PersonalPinLayerContract.CLUSTER_SOURCE)?.setGeoJson(next.settlements)
            current.getSourceAs<GeoJsonSource>(PersonalPinLayerContract.RAW_SOURCE)?.setGeoJson(next.settlements)
            pins = next.settlements
        }
        val countriesVisible = OverlayZoomPolicy.visible(GeographicEntityType.COUNTRY, zoom, next.preferences)
        val adminsVisible = OverlayZoomPolicy.visible(GeographicEntityType.ADMIN_REGION, zoom, next.preferences)
        setVisible(current, COUNTRY_FILL, countriesVisible); setVisible(current, COUNTRY_LINE, countriesVisible)
        setVisible(current, ADMIN_FILL, adminsVisible); setVisible(current, ADMIN_LINE, adminsVisible)
        val pinsVisible = OverlayZoomPolicy.visible(GeographicEntityType.SETTLEMENT, zoom, next.preferences)
        val clustersVisible = PersonalPinRenderPolicy.showClusters(pinsVisible, next.preferences.clustering)
        setVisible(current, PersonalPinLayerContract.CLUSTER, clustersVisible)
        setVisible(current, PersonalPinLayerContract.CLUSTER_LABEL, clustersVisible)
        // Raw features are the complete marked-settlement set, so retain them at z3 even when
        // nearby points also produce a cluster.
        PersonalPinLayerContract.clusteredPinLayers.forEach { setVisible(current, it, false) }
        PersonalPinLayerContract.rawPinLayers.forEach { setVisible(current, it, PersonalPinRenderPolicy.showRawPins(pinsVisible)) }
    }

    fun handleTap(point: PointF): Boolean {
        val map = map ?: return false
        val cluster = map.queryRenderedFeatures(point, PersonalPinLayerContract.CLUSTER).firstOrNull()
        if (cluster != null && state.preferences.clustering) {
            val source = style?.getSourceAs<GeoJsonSource>(PersonalPinLayerContract.CLUSTER_SOURCE) ?: return false
            map.animateCamera(CameraUpdateFactory.zoomTo(runCatching { source.getClusterExpansionZoom(cluster).toDouble() }.getOrElse { map.cameraPosition.zoom + 2 }))
            return true
        }
        val feature = PersonalPinLayerContract.allPinLayers.asSequence()
            .mapNotNull { layer -> map.queryRenderedFeatures(point, layer).firstOrNull() }
            .firstOrNull() ?: return false
        val type = runCatching { GeographicEntityType.valueOf(feature.getStringProperty("entity_type")) }.getOrNull() ?: return false
        val id = feature.getStringProperty("entity_id").takeIf { it.isNotBlank() } ?: return false
        onPinSelected(SemanticRef(type, id))
        return true
    }

    private fun update(style: Style, id: String, json: String, remember: (String) -> Unit) {
        val old = if (id == COUNTRY_SOURCE) countries else admins
        if (old == json) return
        style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(json)
        remember(json)
    }

    private fun setVisible(style: Style, id: String, visible: Boolean) {
        style.getLayer(id)?.setProperties(visibility(if (visible) Property.VISIBLE else Property.NONE))
    }

    private fun addSourcesAndLayers(style: Style) {
        if (style.getSource(COUNTRY_SOURCE) != null) return
        style.addSource(GeoJsonSource(COUNTRY_SOURCE, PersonalOverlayState.EMPTY_GEOJSON))
        style.addSource(GeoJsonSource(ADMIN_SOURCE, PersonalOverlayState.EMPTY_GEOJSON))
        style.addSource(GeoJsonSource(PersonalPinLayerContract.CLUSTER_SOURCE, PersonalOverlayState.EMPTY_GEOJSON, clusteredOptions()))
        style.addSource(GeoJsonSource(PersonalPinLayerContract.RAW_SOURCE, PersonalOverlayState.EMPTY_GEOJSON))
        pinImages.forEach { (visual, bitmap) -> style.addImage(PersonalPinStyle.imageId(visual.status), bitmap, false) }
        style.addLayerBelow(FillLayer(COUNTRY_FILL, COUNTRY_SOURCE).withProperties(fillColor(Expression.get("color")), fillOpacity(.22f)), WATER_INSERTION)
        style.addLayerBelow(LineLayer(COUNTRY_LINE, COUNTRY_SOURCE).withProperties(lineColor(Expression.get("color")), lineOpacity(.42f), lineWidth(1f)), WATER_INSERTION)
        style.addLayerBelow(FillLayer(ADMIN_FILL, ADMIN_SOURCE).withProperties(fillColor(Expression.get("color")), fillOpacity(.20f)), WATER_INSERTION)
        style.addLayerBelow(LineLayer(ADMIN_LINE, ADMIN_SOURCE).withProperties(lineColor(Expression.get("color")), lineOpacity(.42f), lineWidth(.9f)), WATER_INSERTION)
        style.addLayerAbove(CircleLayer(PersonalPinLayerContract.CLUSTER, PersonalPinLayerContract.CLUSTER_SOURCE).withFilter(clusterFilter()).withProperties(circleColor(clusterColor()), circleRadius(17f), circleStrokeColor("#FFFFFF"), circleStrokeWidth(2.5f)), PIN_INSERTION)
        style.addLayerAbove(SymbolLayer(PersonalPinLayerContract.CLUSTER_LABEL, PersonalPinLayerContract.CLUSTER_SOURCE).withFilter(clusterFilter()).withProperties(textField(Expression.get("point_count_abbreviated")), textSize(12f), textColor("#FFFFFF")), PIN_INSERTION)
        addPinBandLayers(style, PersonalPinLayerContract.CLUSTER_SOURCE, raw = false)
        addPinBandLayers(style, PersonalPinLayerContract.RAW_SOURCE, raw = true)
    }

    private fun clusteredOptions() = GeoJsonOptions().withCluster(true).withClusterRadius(PersonalPinLayerContract.CLUSTER_RADIUS_PX).withClusterMaxZoom(PersonalPinLayerContract.CLUSTER_MAX_ZOOM).withClusterMinPoints(2)
        .withClusterProperty("dominant_priority", Expression.max(Expression.accumulated(), Expression.get("status_priority")), Expression.toNumber(Expression.get("status_priority")))

    private fun addPinBandLayers(style: Style, source: String, raw: Boolean) {
        SettlementPinBand.values().forEach { band ->
            val layer = SymbolLayer(PersonalPinLayerContract.pinLayerId(band, raw), source)
                .withFilter(Expression.all(
                    unclusteredFilter(),
                    Expression.eq(Expression.get(SettlementPinVisibility.BAND_PROPERTY), band.key),
                ))
                .withProperties(*pinLayout())
            layer.setMinZoom(band.firstVisibleZoom.toFloat())
            style.addLayerAbove(layer, PIN_INSERTION)
        }
    }
    private fun pinLayout() = arrayOf(
        iconImage(pinImage()),
        iconAnchor(Property.ICON_ANCHOR_BOTTOM),
        iconSize(Expression.interpolate(
            Expression.linear(),
            Expression.zoom(),
            Expression.stop(0, PersonalPinStyle.sizeAtZoom(0.0)),
            Expression.stop(3, PersonalPinStyle.sizeAtZoom(3.0)),
            Expression.stop(6, PersonalPinStyle.sizeAtZoom(6.0)),
            Expression.stop(9, PersonalPinStyle.sizeAtZoom(9.0)),
            Expression.stop(13, PersonalPinStyle.sizeAtZoom(13.0)),
        )),
        iconAllowOverlap(true),
        iconIgnorePlacement(true),
    )
    private fun clusterFilter() = Expression.eq(Expression.get("cluster"), true)
    private fun unclusteredFilter() = Expression.not(Expression.has("point_count"))
    private fun pinImage(): Expression = Expression.match(
        Expression.get("status"), Expression.literal(PersonalPinStyle.imageId(TravelStatus.PLANNED)),
        Expression.stop("PLANNED", PersonalPinStyle.imageId(TravelStatus.PLANNED)),
        Expression.stop("VISITED", PersonalPinStyle.imageId(TravelStatus.VISITED)),
        Expression.stop("LIVED_IN", PersonalPinStyle.imageId(TravelStatus.LIVED_IN)),
    )
    private fun clusterColor(): Expression = Expression.match(
        Expression.get("dominant_priority"), Expression.literal(StatusVisuals.planned.color),
        Expression.stop(1, StatusVisuals.planned.color),
        Expression.stop(2, StatusVisuals.visited.color),
        Expression.stop(3, StatusVisuals.livedIn.color),
    )

    private fun pinBitmap(color: String): Bitmap {
        val bitmap = createBitmap(48, 60, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val pin = Path().apply {
            moveTo(24f, 58f); cubicTo(8f, 40f, 5f, 31f, 5f, 21f)
            arcTo(RectF(5f, 2f, 43f, 40f), 180f, 180f, false)
            cubicTo(43f, 31f, 40f, 40f, 24f, 58f); close()
        }
        paint.style = Paint.Style.FILL; paint.color = android.graphics.Color.WHITE; canvas.drawPath(pin, paint)
        paint.color = color.toColorInt(); canvas.drawPath(pin, paint)
        paint.color = android.graphics.Color.WHITE; canvas.drawCircle(24f, 21f, 7f, paint)
        return bitmap
    }

    private companion object {
        const val COUNTRY_SOURCE = "personal-countries-source"
        const val ADMIN_SOURCE = "personal-admins-source"
        const val COUNTRY_FILL = "personal-countries-fill"
        const val COUNTRY_LINE = "personal-countries-line"
        const val ADMIN_FILL = "personal-admins-fill"
        const val ADMIN_LINE = "personal-admins-line"
        const val WATER_INSERTION = "waterway_tunnel"
        const val PIN_INSERTION = "place-settlement-dot"
    }
}

