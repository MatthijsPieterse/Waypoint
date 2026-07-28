package com.example.waypoint.core.database.world

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

data class SpatialIndexProgress(val layer: String, val processed: Long, val total: Long)
data class SpatialCandidate(val id: Long, val importance: Double, val type: String? = null, val population: Long? = null)

/** Rebuildable app-owned index. It never writes to the imported world database. */
class WorldMapSpatialIndex(private val directory: File) {
    private val file = File(directory, "world-map-index.sqlite")
    private val part = File(directory, "world-map-index.sqlite.part")
    fun isValid(identity: String): Boolean = runCatching { SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db -> db.rawQuery("SELECT value FROM metadata WHERE key='source_identity'",null).use { it.moveToFirst() && it.getString(0)==identity } } }.getOrDefault(false)
    fun query(layer:String,bounds:com.example.waypoint.core.geometry.GeographicBounds,max:Int): List<SpatialCandidate> {
        val result=linkedMapOf<Long,SpatialCandidate>(); val epsilon=0.0001
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY).use { db -> bounds.longitudeClauses().forEach { lon ->
            val sql="SELECT r.id,m.importance,m.type,m.population FROM ${layer}_rtree r JOIN ${layer}_meta m ON m.id=r.id WHERE r.min_lon<=? AND r.max_lon>=? AND r.min_lat<=? AND r.max_lat>=? ORDER BY m.importance DESC,r.id LIMIT ?"
            db.rawQuery(sql,arrayOf((lon.endInclusive+epsilon).toString(),(lon.start-epsilon).toString(),(bounds.north+epsilon).toString(),(bounds.south-epsilon).toString(),max.toString())).use { c-> while(c.moveToNext()){val id=c.getLong(0);if(!result.containsKey(id))result[id]=SpatialCandidate(id,c.getDouble(1),if(c.isNull(2))null else c.getString(2),if(c.isNull(3))null else c.getLong(3))} }
        }}; return result.values.filter { candidate -> true }.take(max)
    }
    suspend fun build(source: File, identity: String, progress: (SpatialIndexProgress) -> Unit) = withContext(Dispatchers.IO) {
        part.delete(); val index = SQLiteDatabase.openOrCreateDatabase(part, null)
        try {
            // journal_mode returns a row on Android SQLite, so it must use rawQuery.
            index.rawQuery("PRAGMA journal_mode=OFF", null).use { }
            index.execSQL("PRAGMA synchronous=OFF")
            index.execSQL("CREATE TABLE metadata(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
            var indexType = "rtree"
            listOf("settlement" to "settlements", "water" to "water_features", "river" to "river_features", "landcover" to "landcover_features").forEach { (name, _) ->
                val created = runCatching { index.execSQL("CREATE VIRTUAL TABLE ${name}_rtree USING rtree(id,min_lon,max_lon,min_lat,max_lat)") }.isSuccess
                if (!created) {
                    indexType = "bbox-btree"
                    index.execSQL("CREATE TABLE ${name}_rtree(id INTEGER PRIMARY KEY,min_lon REAL NOT NULL,max_lon REAL NOT NULL,min_lat REAL NOT NULL,max_lat REAL NOT NULL)")
                    index.execSQL("CREATE INDEX ${name}_bbox_lookup ON ${name}_rtree(min_lon,max_lon,min_lat,max_lat)")
                }
                index.execSQL("CREATE TABLE ${name}_meta(id INTEGER PRIMARY KEY, importance REAL NOT NULL, type TEXT, population INTEGER)")
            }
            SQLiteDatabase.openDatabase(source.path, null, SQLiteDatabase.OPEN_READONLY).use { src ->
                populate(src,index,"settlement","SELECT id,lon,lon,lat,lat,settlement_type,population FROM settlements",progress)
                populate(src,index,"water","SELECT id,min_lon,max_lon,min_lat,max_lat,feature_type,NULL FROM water_features",progress)
                populate(src,index,"river","SELECT id,min_lon,max_lon,min_lat,max_lat,feature_type,NULL FROM river_features",progress)
                populate(src,index,"landcover","SELECT id,min_lon,max_lon,min_lat,max_lat,feature_type,NULL FROM landcover_features",progress)
            }
            index.execSQL("INSERT INTO metadata VALUES('schema_version','2')"); index.execSQL("INSERT INTO metadata VALUES('source_identity',?)", arrayOf(identity)); index.execSQL("INSERT INTO metadata VALUES('index_type',?)", arrayOf(indexType)); index.execSQL("INSERT INTO metadata VALUES('complete','true')")
        } finally { index.close() }
        if (file.exists()) file.delete(); if (!part.renameTo(file)) throw WorldDatabaseException("Could not finalize map spatial index.")
    }
    private suspend fun populate(src: SQLiteDatabase, index: SQLiteDatabase, name: String, sql: String, progress: (SpatialIndexProgress)->Unit) {
        val sourceTable = if(name=="settlement") "settlements" else name+"_features"
        val total = src.rawQuery("SELECT COUNT(*) FROM $sourceTable", null).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }
        val r=index.compileStatement("INSERT INTO ${name}_rtree VALUES(?,?,?,?,?)"); val m=index.compileStatement("INSERT INTO ${name}_meta VALUES(?,?,?,?)")
        var n=0L; index.beginTransaction(); try { src.rawQuery(sql,null).use { c -> while(c.moveToNext()){ coroutineContext.ensureActive(); val w=c.getDouble(1); val e=c.getDouble(2); val s=c.getDouble(3); val north=c.getDouble(4); val importance=if(name=="settlement") (c.getLongOrNull(6)?:0L).toDouble() else (e-w)*(north-s); bind(r,c.getLong(0),w,e,s,north); r.executeInsert(); m.clearBindings();m.bindLong(1,c.getLong(0));m.bindDouble(2,importance); if(c.isNull(5))m.bindNull(3) else m.bindString(3,c.getString(5)); if(c.isNull(6))m.bindNull(4) else m.bindLong(4,c.getLong(6));m.executeInsert(); n++; if(n%10_000==0L){progress(SpatialIndexProgress(name,n,total));index.setTransactionSuccessful();index.endTransaction();index.beginTransaction()} } };index.setTransactionSuccessful() } finally { index.endTransaction(); r.close();m.close() }
    }
    private fun bind(s:SQLiteStatement,id:Long,w:Double,e:Double,south:Double,north:Double){s.clearBindings();s.bindLong(1,id);s.bindDouble(2,w);s.bindDouble(3,e);s.bindDouble(4,south);s.bindDouble(5,north)}
}
private fun android.database.Cursor.getLongOrNull(i:Int):Long?=if(isNull(i))null else getLong(i)
