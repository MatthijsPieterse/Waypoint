package com.example.waypoint.feature.map

import kotlin.math.roundToInt

/**
 * The map is visually obscured by the top search card (12dp outer padding plus a 72dp card).
 * Camera padding targets the centre of the remaining, usable map viewport.
 */
object MapCameraViewport {
    const val SEARCH_OCCLUSION_DP = 84f
    fun topPaddingPx(density: Float): Int = (SEARCH_OCCLUSION_DP * density).roundToInt()
}