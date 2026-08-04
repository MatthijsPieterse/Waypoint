package com.example.waypoint.feature.map

import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.world.SemanticEntity
import org.locationtech.jts.io.WKBReader

/** A testable camera instruction. Bounds win for country/admin navigation; coordinates are the deterministic fallback. */
data class SemanticBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    val crossesDateline get() = west > east
    companion object {
        fun fromWkb(wkb: ByteArray?): SemanticBounds? = try {
            val coordinates = wkb?.let { WKBReader().read(it).coordinates }?.filter { it.x in -180.0..180.0 && it.y in -90.0..90.0 }.orEmpty()
            if (coordinates.isEmpty()) null else fromCoordinates(coordinates.map { it.x to it.y })
        } catch (_: Exception) { null }
        fun fromCoordinates(points: List<Pair<Double, Double>>): SemanticBounds? {
            if (points.isEmpty()) return null
            val south = points.minOf { it.second }; val north = points.maxOf { it.second }
            val directWest = points.minOf { it.first }; val directEast = points.maxOf { it.first }
            val shifted = points.map { if (it.first < 0) it.first + 360 else it.first }
            val shiftedWest = shifted.minOrNull()!!; val shiftedEast = shifted.maxOrNull()!!
            return if (shiftedEast - shiftedWest < directEast - directWest) SemanticBounds(toLongitude(shiftedWest), south, toLongitude(shiftedEast), north) else SemanticBounds(directWest, south, directEast, north)
        }
        private fun toLongitude(value: Double) = ((value + 180) % 360 + 360) % 360 - 180
    }
}
data class SemanticCameraTarget(val latitude: Double, val longitude: Double, val zoom: Double, val bounds: SemanticBounds? = null)
object SemanticNavigation {
    fun target(entity: SemanticEntity, bounds: SemanticBounds?): SemanticCameraTarget? {
        if (entity.type in setOf(GeographicEntityType.COUNTRY, GeographicEntityType.ADMIN_REGION) && bounds != null) {
            val longitude = if (bounds.crossesDateline) normalize(bounds.west + ((360 - bounds.west + bounds.east) / 2)) else (bounds.west + bounds.east) / 2
            return SemanticCameraTarget((bounds.south + bounds.north) / 2, longitude, if (entity.type == GeographicEntityType.COUNTRY) 4.5 else 6.5, bounds)
        }
        val lat = entity.latitude ?: return null; val lon = entity.longitude ?: return null
        return SemanticCameraTarget(lat, lon, when (entity.type) { GeographicEntityType.SETTLEMENT -> 11.5; GeographicEntityType.ADMIN_REGION -> 6.5; GeographicEntityType.COUNTRY -> 4.5; GeographicEntityType.WORLD_REGION -> 2.5 })
    }
    private fun normalize(value: Double) = ((value + 180) % 360 + 360) % 360 - 180
}