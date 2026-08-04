package com.example.waypoint.core.database.world

import com.example.waypoint.core.database.user.GeographicEntityType
import java.text.Normalizer
import kotlin.math.*

/** Final deterministic ordering for interactive semantic search: text, proximity, importance, identity. */
object SemanticSearchRanking {
    /** A camera snapshot taken at query dispatch time, never a startup or selected-place location. */
    data class Viewport(val south: Double, val west: Double, val north: Double, val east: Double) {
        fun contains(latitude: Double?, longitude: Double?): Boolean {
            if (latitude == null || longitude == null || latitude !in south..north) return false
            return if (west <= east) longitude in west..east else longitude >= west || longitude <= east
        }
    }
    data class Context(val latitude: Double?, val longitude: Double?, val viewport: Viewport? = null)
    enum class TextQuality { EXACT_LOCAL, EXACT_ENGLISH, EXACT_ACCENT, PREFIX, WHOLE_WORD, PARTIAL, NONE }
    fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace("\\p{Mn}".toRegex(), "").lowercase().trim().replace("\\s+".toRegex(), " ")
    fun quality(entity: SemanticEntity, query: String): TextQuality {
        val raw = query.trim().lowercase(); val q = normalize(query)
        val localRaw = entity.localName.trim().lowercase(); val englishRaw = entity.englishName?.trim()?.lowercase().orEmpty()
        val local = normalize(entity.localName); val english = normalize(entity.englishName.orEmpty())
        return when {
            localRaw == raw -> TextQuality.EXACT_LOCAL
            englishRaw.isNotBlank() && englishRaw == raw -> TextQuality.EXACT_ENGLISH
            local == q || english == q -> TextQuality.EXACT_ACCENT
            local.startsWith(q) || english.startsWith(q) -> TextQuality.PREFIX
            local.split(Regex("[^\\p{L}\\p{N}]+")).contains(q) || english.split(Regex("[^\\p{L}\\p{N}]+")).contains(q) -> TextQuality.WHOLE_WORD
            local.contains(q) || english.contains(q) -> TextQuality.PARTIAL
            else -> TextQuality.NONE
        }
    }
    fun comparator(query: String, latitude: Double?, longitude: Double?): Comparator<SemanticEntity> = comparator(query, Context(latitude, longitude))
    fun comparator(query: String, context: Context?): Comparator<SemanticEntity> = Comparator { a, b ->
        val qa = quality(a, query).ordinal.let { if (it <= TextQuality.EXACT_ACCENT.ordinal) 0 else it }; val qb = quality(b, query).ordinal.let { if (it <= TextQuality.EXACT_ACCENT.ordinal) 0 else it }
        if (qa != qb) return@Comparator qa.compareTo(qb)
        val inA = context?.viewport?.contains(a.latitude, a.longitude) == true
        val inB = context?.viewport?.contains(b.latitude, b.longitude) == true
        if (inA != inB) return@Comparator if (inA) -1 else 1
        val da = distance(context?.latitude, context?.longitude, a.latitude, a.longitude); val db = distance(context?.latitude, context?.longitude, b.latitude, b.longitude)
        if (da != db) return@Comparator da.compareTo(db)
        val ia = importance(a); val ib = importance(b)
        if (ia != ib) return@Comparator ib.compareTo(ia)
        val display = a.localName.compareTo(b.localName, ignoreCase = true)
        if (display != 0) display else {
            val type = a.type.name.compareTo(b.type.name); if (type != 0) type else a.id.compareTo(b.id)
        }
    }
    private fun importance(e: SemanticEntity): Long = e.importance + when (e.type) {
        GeographicEntityType.COUNTRY -> 3_000_000_000L
        GeographicEntityType.ADMIN_REGION -> 2_000_000_000L
        GeographicEntityType.SETTLEMENT -> 1_000_000_000L
        GeographicEntityType.WORLD_REGION -> 0L
    }
    private fun distance(a: Double?, b: Double?, c: Double?, d: Double?): Double {
        if (a == null || b == null || c == null || d == null) return Double.POSITIVE_INFINITY
        val x = Math.toRadians(c - a); val y = Math.toRadians(d - b); val h = sin(x / 2).pow(2) + cos(Math.toRadians(a)) * cos(Math.toRadians(c)) * sin(y / 2).pow(2)
        return 6_371_000.0 * 2.0 * asin(sqrt(h))
    }
}