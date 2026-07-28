package com.example.waypoint.core.geometry

data class GeographicBounds(val west: Double, val south: Double, val east: Double, val north: Double) {
    init { require(south <= north) }
    val crossesAntimeridian: Boolean get() = west > east
    fun expanded(marginFraction: Double): GeographicBounds {
        val lonSpan = if (crossesAntimeridian) 360 - west + east else east - west
        val latSpan = north - south
        fun longitude(value: Double) = ((value + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        return GeographicBounds(longitude(west - lonSpan * marginFraction), (south - latSpan * marginFraction).coerceAtLeast(-90.0), longitude(east + lonSpan * marginFraction), (north + latSpan * marginFraction).coerceAtMost(90.0))
    }
    fun longitudeClauses(): List<ClosedFloatingPointRange<Double>> = if (crossesAntimeridian) listOf(west..180.0, -180.0..east) else listOf(west..east)
}
