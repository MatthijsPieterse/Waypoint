package com.example.waypoint.feature.map

/** Monotonic ownership token for transient map taps. Any other interaction invalidates old work. */
internal class MapInteractionGate {
    private var generation = 0L
    fun beginTap(): Long = ++generation
    fun supersede() { ++generation }
    fun isCurrent(token: Long): Boolean = token == generation
}