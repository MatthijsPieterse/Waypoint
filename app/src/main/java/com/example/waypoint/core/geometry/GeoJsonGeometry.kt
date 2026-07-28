package com.example.waypoint.core.geometry

import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryCollection
import org.locationtech.jts.geom.LineString
import org.locationtech.jts.geom.MultiLineString
import org.locationtech.jts.geom.MultiPoint
import org.locationtech.jts.geom.MultiPolygon
import org.locationtech.jts.geom.Point
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.io.ParseException
import org.locationtech.jts.io.WKBReader

sealed interface GeoJsonGeometry {
    data class PointGeometry(val coordinate: GeoCoordinate) : GeoJsonGeometry
    data class MultiPointGeometry(val coordinates: List<GeoCoordinate>) : GeoJsonGeometry
    data class LineStringGeometry(val coordinates: List<GeoCoordinate>) : GeoJsonGeometry
    data class MultiLineStringGeometry(val lines: List<List<GeoCoordinate>>) : GeoJsonGeometry
    data class PolygonGeometry(val rings: List<List<GeoCoordinate>>) : GeoJsonGeometry
    data class MultiPolygonGeometry(val polygons: List<List<List<GeoCoordinate>>>) : GeoJsonGeometry
    data class CollectionGeometry(val geometries: List<GeoJsonGeometry>) : GeoJsonGeometry
}

data class GeoCoordinate(val longitude: Double, val latitude: Double) {
    init {
        require(longitude in -180.0..180.0 && latitude in -90.0..90.0) { "Invalid WGS84 coordinate: $longitude, $latitude" }
    }
}

sealed interface GeometryDecodeResult {
    data class Success(val geometry: GeoJsonGeometry) : GeometryDecodeResult
    data class Failure(val reason: String) : GeometryDecodeResult
}

object WkbGeometryDecoder {
    fun decode(wkb: ByteArray?): GeometryDecodeResult {
        if (wkb == null || wkb.isEmpty()) return GeometryDecodeResult.Failure("Geometry is null or empty")
        return try {
            GeometryDecodeResult.Success(convert(WKBReader().read(wkb)))
        } catch (error: ParseException) {
            GeometryDecodeResult.Failure("Invalid WKB: ${error.message}")
        } catch (error: IllegalArgumentException) {
            GeometryDecodeResult.Failure("Invalid coordinate: ${error.message}")
        }
    }

    private fun convert(geometry: Geometry): GeoJsonGeometry = when (geometry) {
        is Point -> GeoJsonGeometry.PointGeometry(geometry.coordinate.toGeoCoordinate())
        is MultiPoint -> GeoJsonGeometry.MultiPointGeometry((0 until geometry.numGeometries).map { (geometry.getGeometryN(it) as Point).coordinate.toGeoCoordinate() })
        is LineString -> GeoJsonGeometry.LineStringGeometry(geometry.coordinates.map { it.toGeoCoordinate() })
        is MultiLineString -> GeoJsonGeometry.MultiLineStringGeometry((0 until geometry.numGeometries).map { (geometry.getGeometryN(it) as LineString).coordinates.map { coordinate -> coordinate.toGeoCoordinate() } })
        is Polygon -> GeoJsonGeometry.PolygonGeometry(geometry.toRings())
        is MultiPolygon -> GeoJsonGeometry.MultiPolygonGeometry((0 until geometry.numGeometries).map { (geometry.getGeometryN(it) as Polygon).toRings() })
        is GeometryCollection -> GeoJsonGeometry.CollectionGeometry((0 until geometry.numGeometries).map { convert(geometry.getGeometryN(it)) })
        else -> throw IllegalArgumentException("Unsupported geometry type: ${geometry.geometryType}")
    }

    private fun Polygon.toRings(): List<List<GeoCoordinate>> = buildList {
        add(exteriorRing.coordinates.map { it.toGeoCoordinate() })
        repeat(numInteriorRing) { add(getInteriorRingN(it).coordinates.map { coordinate -> coordinate.toGeoCoordinate() }) }
    }

    private fun Coordinate.toGeoCoordinate() = GeoCoordinate(x, y)
}

/** Bounded, streamed-style GeoJSON serialization for the currently rendered feature batch. */
object GeoJsonWriter {
    fun geometry(geometry: GeoJsonGeometry): String = buildString { appendGeometry(geometry) }

    private fun StringBuilder.appendGeometry(geometry: GeoJsonGeometry) {
        when (geometry) {
            is GeoJsonGeometry.PointGeometry -> { append("{\"type\":\"Point\",\"coordinates\":"); appendCoordinate(geometry.coordinate); append('}') }
            is GeoJsonGeometry.MultiPointGeometry -> { append("{\"type\":\"MultiPoint\",\"coordinates\":"); appendCoordinateList(geometry.coordinates); append('}') }
            is GeoJsonGeometry.LineStringGeometry -> { append("{\"type\":\"LineString\",\"coordinates\":"); appendCoordinateList(geometry.coordinates); append('}') }
            is GeoJsonGeometry.MultiLineStringGeometry -> { append("{\"type\":\"MultiLineString\",\"coordinates\":"); appendNestedCoordinates(geometry.lines); append('}') }
            is GeoJsonGeometry.PolygonGeometry -> { append("{\"type\":\"Polygon\",\"coordinates\":"); appendNestedCoordinates(geometry.rings); append('}') }
            is GeoJsonGeometry.MultiPolygonGeometry -> {
                append("{\"type\":\"MultiPolygon\",\"coordinates\":[")
                geometry.polygons.forEachIndexed { index, polygon -> if (index > 0) append(','); appendNestedCoordinates(polygon) }
                append("]}")
            }
            is GeoJsonGeometry.CollectionGeometry -> {
                append("{\"type\":\"GeometryCollection\",\"geometries\":[")
                geometry.geometries.forEachIndexed { index, child -> if (index > 0) append(','); appendGeometry(child) }
                append("]}")
            }
        }
    }

    private fun StringBuilder.appendNestedCoordinates(value: List<List<GeoCoordinate>>) {
        append('['); value.forEachIndexed { index, coordinates -> if (index > 0) append(','); appendCoordinateList(coordinates) }; append(']')
    }
    private fun StringBuilder.appendCoordinateList(value: List<GeoCoordinate>) {
        append('['); value.forEachIndexed { index, coordinate -> if (index > 0) append(','); appendCoordinate(coordinate) }; append(']')
    }
    private fun StringBuilder.appendCoordinate(value: GeoCoordinate) = append('[').append(value.longitude).append(',').append(value.latitude).append(']')
}
