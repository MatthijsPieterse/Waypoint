package com.example.waypoint.core.database.world

import com.example.waypoint.core.database.user.GeographicEntityType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class SemanticEntity(
    val type: GeographicEntityType, val id: String, val localName: String, val englishName: String?,
    val parent: SemanticRef?, val hierarchy: String, val latitude: Double?, val longitude: Double?,
    val importance: Long = 0,
)
data class SemanticRef(val type: GeographicEntityType, val id: String)

/** Minimal read contract shared by production semantic lookup and the rendered-label resolver. */
interface SemanticEntityLookup {
    suspend fun find(type: GeographicEntityType, id: String): SemanticEntity?
    suspend fun search(query: String, centerLat: Double?, centerLon: Double?, limit: Int = 20): List<SemanticEntity>
}

/** Policy is intentionally explicit and testable: the only unindexed scan is a longer-query last resort. */
/** Optional acceleration only: the local normalized-name index remains the required path. */
object SemanticSearchFts {
    const val MAXIMUM_CANDIDATES = 120
    fun prefixMatchQuery(normalizedQuery: String): String? = normalizedQuery
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.isNotBlank() }
        .joinToString(" ") { "$it*" }
        .takeIf { it.isNotBlank() }
}
/** Read-only adapter over the imported semantic package. source_key is stable across package generations. */
class SemanticEntityRepository(
    private val world: WorldDatabaseRepository? = null,
    /** Kept injectable for a real-SQLite fixture; production supplies the installed package. */
    private val databaseProvider: () -> android.database.sqlite.SQLiteDatabase? = { world?.databaseOrNull() },
) : SemanticEntityLookup {
    override suspend fun find(type: GeographicEntityType, id: String): SemanticEntity? = withContext(Dispatchers.IO) {
        val db = databaseProvider() ?: return@withContext null
        val table = when(type) { GeographicEntityType.WORLD_REGION -> "world_region"; GeographicEntityType.COUNTRY -> "nation"; GeographicEntityType.ADMIN_REGION -> "admin_regions"; GeographicEntityType.SETTLEMENT -> "settlements" }
        val identity = if(type == GeographicEntityType.WORLD_REGION) "CAST(id AS TEXT)" else "source_key"
        db.rawQuery("SELECT * FROM $table WHERE $identity=?", arrayOf(id)).use { c -> if (!c.moveToFirst()) null else entityFrom(db, type, c) }
    }

    suspend fun search(query: String, context: SemanticSearchRanking.Context?, limit: Int = 20): List<SemanticEntity> =
        searchInternal(query, context, limit)

    override suspend fun search(query: String, centerLat: Double?, centerLon: Double?, limit: Int): List<SemanticEntity> =
        searchInternal(query, SemanticSearchRanking.Context(centerLat, centerLon), limit)

    private suspend fun searchInternal(query: String, context: SemanticSearchRanking.Context?, limit: Int): List<SemanticEntity> = withContext(Dispatchers.IO) {
        val db = databaseProvider() ?: return@withContext emptyList()
        val normalized = normalize(query)
        if (normalized.isBlank()) return@withContext emptyList()
        val candidateLimit = minOf(maxOf(limit * 3, 48), SemanticSearchFts.MAXIMUM_CANDIDATES)
        val localSql = """SELECT se.entity_type,se.entity_id,se.source_key,se.name,
            COALESCE(s.english_name,a.english_name,n.english_name),se.lat,se.lon,
            COALESCE(s.population,0), n.name, a.name, w.name
            FROM search_entities AS se INDEXED BY idx_search_entities_name
            LEFT JOIN settlements s ON se.entity_type='settlement' AND s.id=se.entity_id
            LEFT JOIN nation n ON n.id=se.nation_id LEFT JOIN admin_regions a ON a.id=se.admin_region_id LEFT JOIN world_region w ON w.id=se.world_region_id
            WHERE se.entity_type IN ('nation','admin_region','settlement')
              AND se.normalized_name >= ? AND se.normalized_name < ?
            LIMIT ?"""
        val rows = queryRows(db, localSql, arrayOf(normalized, prefixUpperBound(normalized), candidateLimit.toString()))
        val ftsRows = queryFtsRows(db, normalized, candidateLimit)
        if (ftsRows.isNotEmpty()) android.util.Log.i("SemanticSearch", "path=fts candidates=${ftsRows.size}")
        else android.util.Log.i("SemanticSearch", "path=normalized_name candidates=${rows.size}")
        rows += ftsRows
        rows.distinctBy { it.type to it.id }.sortedWith(SemanticSearchRanking.comparator(normalized, context)).take(limit)
    }

    /** FTS is optional because Android SQLite builds may omit FTS5. Its failure never disables local search. */
    private suspend fun queryFtsRows(db: android.database.sqlite.SQLiteDatabase, normalized: String, limit: Int): ArrayList<SemanticEntity> {
        val match = SemanticSearchFts.prefixMatchQuery(normalized) ?: return arrayListOf()
        val available = try {
            db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='search_entities_fts'", null).use { it.moveToFirst() }
        } catch (_: android.database.SQLException) {
            false
        }
        if (!available) return arrayListOf()
        val sql = """SELECT se.entity_type,se.entity_id,se.source_key,se.name,
            COALESCE(s.english_name,a.english_name,n.english_name),se.lat,se.lon,
            COALESCE(s.population,0), n.name, a.name, w.name
            FROM search_entities_fts
            JOIN search_entities se ON se.rowid=search_entities_fts.rowid
            LEFT JOIN settlements s ON se.entity_type='settlement' AND s.id=se.entity_id
            LEFT JOIN nation n ON n.id=se.nation_id LEFT JOIN admin_regions a ON a.id=se.admin_region_id LEFT JOIN world_region w ON w.id=se.world_region_id
            WHERE search_entities_fts MATCH ?
              AND se.entity_type IN ('nation','admin_region','settlement')
            LIMIT ?"""
        return try {
            queryRows(db, sql, arrayOf(match, limit.toString()))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: android.database.SQLException) {
            arrayListOf()
        }
    }
    private suspend fun queryRows(db: android.database.sqlite.SQLiteDatabase, sql: String, args: Array<String>): ArrayList<SemanticEntity> {
        val rows = ArrayList<SemanticEntity>()
        db.rawQuery(sql, args).use { c -> while (c.moveToNext()) {
            coroutineContext.ensureActive()
            val type = when(c.getString(0)) { "nation" -> GeographicEntityType.COUNTRY; "admin_region" -> GeographicEntityType.ADMIN_REGION; else -> GeographicEntityType.SETTLEMENT }
            val hierarchy = listOfNotNull(c.getStringOrNull(9), c.getStringOrNull(10), c.getStringOrNull(8)).distinct().joinToString(" / ")
            rows += SemanticEntity(type, c.getString(2), c.getString(3), c.getStringOrNull(4), null, hierarchy, c.getDoubleOrNull(5), c.getDoubleOrNull(6), c.getLong(7))
        }}
        return rows
    }

    private fun entityFrom(db: android.database.sqlite.SQLiteDatabase, type: GeographicEntityType, c: android.database.Cursor): SemanticEntity {
        fun id()=if(type==GeographicEntityType.WORLD_REGION)c.getLong(c.getColumnIndexOrThrow("id")).toString() else c.getString(c.getColumnIndexOrThrow("source_key"))
        val parent=when(type){ GeographicEntityType.WORLD_REGION->null; GeographicEntityType.COUNTRY->c.getLongOrNull("world_region_id")?.let{SemanticRef(GeographicEntityType.WORLD_REGION,it.toString())}; GeographicEntityType.ADMIN_REGION->c.getLongOrNull("nation_id")?.let { nationId -> db.rawQuery("SELECT source_key FROM nation WHERE id=?",arrayOf(nationId.toString())).use { x->if(x.moveToFirst()) SemanticRef(GeographicEntityType.COUNTRY,x.getString(0)) else null } }; GeographicEntityType.SETTLEMENT->c.getLongOrNull("admin_region_id")?.let { adminId -> db.rawQuery("SELECT source_key FROM admin_regions WHERE id=?",arrayOf(adminId.toString())).use{x->if(x.moveToFirst()) SemanticRef(GeographicEntityType.ADMIN_REGION,x.getString(0)) else null} } ?: c.getLongOrNull("nation_id")?.let{nationId->db.rawQuery("SELECT source_key FROM nation WHERE id=?",arrayOf(nationId.toString())).use{x->if(x.moveToFirst()) SemanticRef(GeographicEntityType.COUNTRY,x.getString(0)) else null}} }
        return SemanticEntity(type,id(),c.getString(c.getColumnIndexOrThrow("name")),c.getStringOrNull("english_name"),parent,"",c.getDoubleOrNull("lat"),c.getDoubleOrNull("lon"),c.getLongOrNull("population")?:0)
    }

    companion object {
        fun normalize(value:String)=SemanticSearchRanking.normalize(value)
        fun prefixUpperBound(normalized: String): String = normalized + "\uffff"
        fun likeLiteralPattern(normalized: String): String = normalized.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        fun likePrefixPattern(normalized: String): String = likeLiteralPattern(normalized) + "%"
    }
}
private fun android.database.Cursor.getStringOrNull(name:String)=getColumnIndex(name).takeIf{it>=0}?.let{if(isNull(it))null else getString(it)}
private fun android.database.Cursor.getStringOrNull(index:Int)=if(isNull(index)) null else getString(index)
private fun android.database.Cursor.getLongOrNull(name:String)=getColumnIndex(name).takeIf{it>=0}?.let{if(isNull(it))null else getLong(it)}
private fun android.database.Cursor.getDoubleOrNull(index:Int)=if(isNull(index))null else getDouble(index)
private fun android.database.Cursor.getDoubleOrNull(name:String)=getColumnIndex(name).takeIf{it>=0}?.let{if(isNull(it))null else getDouble(it)}
