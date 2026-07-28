package com.example.waypoint.core.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.io.WKBWriter

class WkbGeometryDecoderTest {
    private val factory = GeometryFactory()
    private fun decode(geometry: org.locationtech.jts.geom.Geometry) = WkbGeometryDecoder.decode(WKBWriter().write(geometry)) as GeometryDecodeResult.Success

    @Test fun pointPreservesLongitudeFirst() {
        val result = decode(factory.createPoint(Coordinate(-77.03, -12.04))).geometry as GeoJsonGeometry.PointGeometry
        assertEquals(-77.03, result.coordinate.longitude, 0.0)
        assertEquals(-12.04, result.coordinate.latitude, 0.0)
    }
    @Test fun lineStringConverts() {
        val result = decode(factory.createLineString(arrayOf(Coordinate(-1.0, 2.0), Coordinate(3.0, 4.0)))).geometry as GeoJsonGeometry.LineStringGeometry
        assertEquals(2, result.coordinates.size)
    }
    @Test fun polygonPreservesInteriorRing() {
        val shell = factory.createLinearRing(arrayOf(Coordinate(0.0,0.0),Coordinate(4.0,0.0),Coordinate(4.0,4.0),Coordinate(0.0,4.0),Coordinate(0.0,0.0)))
        val hole = factory.createLinearRing(arrayOf(Coordinate(1.0,1.0),Coordinate(2.0,1.0),Coordinate(2.0,2.0),Coordinate(1.0,2.0),Coordinate(1.0,1.0)))
        val result = decode(factory.createPolygon(shell, arrayOf(hole))).geometry as GeoJsonGeometry.PolygonGeometry
        assertEquals(2, result.rings.size)
    }
    @Test fun multiPolygonConverts() {
        val p = factory.createPolygon(arrayOf(Coordinate(0.0,0.0),Coordinate(1.0,0.0),Coordinate(1.0,1.0),Coordinate(0.0,0.0)))
        val result = decode(factory.createMultiPolygon(arrayOf(p, p))).geometry as GeoJsonGeometry.MultiPolygonGeometry
        assertEquals(2, result.polygons.size)
    }
    @Test fun invalidWkbReturnsFailure() { assertTrue(WkbGeometryDecoder.decode(byteArrayOf(1, 2, 3)) is GeometryDecodeResult.Failure) }
}
