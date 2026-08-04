package com.example.waypoint.core.status

import com.example.waypoint.core.database.user.TravelStatus

/** Pure, deterministic status rules used by the transactional repository and its tests. */
object StatusRules {
    fun effective(
        fallback: TravelStatus?,
        historyFloor: TravelStatus?,
        childStatuses: Iterable<TravelStatus?>,
    ): TravelStatus? = TravelStatus.highest(listOf(fallback, historyFloor) + childStatuses)

    fun historyFloor(hasVisit: Boolean, hasResidence: Boolean): TravelStatus? = when {
        hasResidence -> TravelStatus.LIVED_IN
        hasVisit -> TravelStatus.VISITED
        else -> null
    }

    fun cannotLowerMessage(requested: TravelStatus?, floor: TravelStatus?): String? {
        if (floor == null || requested == null || requested.priority >= floor.priority) return null
        val history = if (floor == TravelStatus.LIVED_IN) "residence period" else "visit"
        return "This place cannot be changed to ${requested.label()} because it has a recorded $history. Remove that history first."
    }

    fun derivedExplanation(
        effective: TravelStatus?,
        fallback: TravelStatus?,
        historyFloor: TravelStatus?,
        requiringChildName: String?,
    ): String? = when {
        effective == null -> null
        historyFloor != null && effective.priority >= historyFloor.priority &&
            (fallback == null || historyFloor.priority > fallback.priority) ->
            "This place remains ${effective.label()} because it has recorded ${if (historyFloor == TravelStatus.LIVED_IN) "residence" else "visit"} history."
        fallback != null && effective.priority > fallback.priority && requiringChildName != null ->
            "This place remains ${effective.label()} because $requiringChildName is marked ${effective.label()}. Your ${fallback.label()} status is saved as its fallback."
        else -> null
    }

    private fun TravelStatus.label() = name.lowercase().replace('_', ' ')
}