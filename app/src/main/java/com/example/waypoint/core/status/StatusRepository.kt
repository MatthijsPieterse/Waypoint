package com.example.waypoint.core.status

import androidx.room.withTransaction
import com.example.waypoint.core.database.user.EntityNoteEntity
import com.example.waypoint.core.database.user.EntityParentEntity
import com.example.waypoint.core.database.user.EntityReference
import com.example.waypoint.core.database.user.EntitySnapshotEntity
import com.example.waypoint.core.database.user.EntityStatusEntity
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.HistoryKind
import com.example.waypoint.core.database.user.StatusHistoryEntity
import com.example.waypoint.core.database.user.TravelStatus
import com.example.waypoint.core.database.user.UserDataDao
import com.example.waypoint.core.database.user.UserDatabase
import com.example.waypoint.core.database.world.SemanticEntityRepository
import com.example.waypoint.core.database.world.SemanticRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class StatusChangeResult(val status: EntityStatusEntity?, val explanation: String? = null)

/**
 * The sole writer for effective statuses.  All status, history, hierarchy, and rebuild writes are
 * serialized in this process and are additionally enclosed in a single Room transaction.
 */
class StatusRepository(private val database: UserDatabase, private val semantic: SemanticEntityRepository? = null) {
    private val writeMutex = Mutex()

    suspend fun setFallback(ref: SemanticRef, value: TravelStatus?): StatusChangeResult =
        setFallback(ref.asReference(), value)

    suspend fun setFallback(ref: EntityReference, value: TravelStatus?): StatusChangeResult = serialized {
        if (ref.type == GeographicEntityType.WORLD_REGION && value != null) {
            return@serialized StatusChangeResult(null, "World regions cannot receive an explicit status.")
        }
        database.withTransaction {
            cacheSemanticSnapshot(ref)
            val dao = database.userDataDao()
            val old = dao.status(ref.type, ref.stableId)
            val floor = historyFloor(dao.histories(ref.type, ref.stableId))
            StatusRules.cannotLowerMessage(value, floor)?.let { return@withTransaction StatusChangeResult(old, it) }
            val now = System.currentTimeMillis()
            reconcile(ref, (old ?: EntityStatusEntity(ref.type, ref.stableId, createdAtEpochMs = now)).copy(fallbackStatus = value), floor, childEffectiveStatuses(ref), now)
            recalculateUpward(ref)
            val result = dao.status(ref.type, ref.stableId)
            StatusChangeResult(result, explanation(result, ref))
        }
    }

    /** Caches a snapshot and, when supplied, its already-cached immediate parent relation. */
    suspend fun putSnapshot(snapshot: EntitySnapshotEntity, parent: EntityReference? = null) = serialized {
        database.withTransaction {
            val dao = database.userDataDao()
            dao.putSnapshot(snapshot)
            if (parent != null) {
                require(dao.snapshot(parent.type, parent.stableId) != null) { "Parent snapshot must be stored before its relation." }
                putParentChecked(EntityReference(snapshot.entityType, snapshot.entityId), parent)
            }
        }
    }

    suspend fun setParent(child: EntityReference, parent: EntityReference) = serialized {
        database.withTransaction { putParentChecked(child, parent) }
    }

    suspend fun clearParent(child: EntityReference) = serialized {
        database.withTransaction {
            val dao = database.userDataDao()
            val old = dao.parent(child.type, child.stableId)?.parentReference()
            dao.deleteParent(child.type, child.stableId)
            old?.let { recalculateUpward(it) }
        }
    }

    suspend fun createHistory(value: StatusHistoryEntity): Long = serialized {
        database.withTransaction {
            val id = database.userDataDao().addHistory(value)
            recalculateUpward(EntityReference(value.entityType, value.entityId))
            id
        }
    }

    suspend fun updateHistory(value: StatusHistoryEntity) = serialized {
        database.withTransaction {
            val dao = database.userDataDao()
            val previous = dao.history(value.id) ?: return@withTransaction
            dao.updateHistory(value.copy(createdAtEpochMs = previous.createdAtEpochMs, updatedAtEpochMs = System.currentTimeMillis()))
            recalculateUpward(EntityReference(previous.entityType, previous.entityId))
            if (previous.entityType != value.entityType || previous.entityId != value.entityId) recalculateUpward(EntityReference(value.entityType, value.entityId))
        }
    }

    suspend fun deleteHistory(id: Long) = serialized {
        database.withTransaction {
            val dao = database.userDataDao()
            val previous = dao.history(id) ?: return@withTransaction
            dao.deleteHistory(id)
            recalculateUpward(EntityReference(previous.entityType, previous.entityId))
        }
    }

    suspend fun saveNote(ref: SemanticRef, note: String?) = saveNote(ref.asReference(), note)
    suspend fun saveNote(ref: EntityReference, note: String?) = serialized {
        database.withTransaction {
            val dao = database.userDataDao()
            if (note.isNullOrBlank()) dao.deleteNote(ref.type, ref.stableId)
            else {
                val prior = dao.note(ref.type, ref.stableId)
                dao.putNote(EntityNoteEntity(ref.type, ref.stableId, note, prior?.createdAtEpochMs ?: System.currentTimeMillis()))
            }
        }
    }

    /** Read model used by the map action sheet; all persistence remains owned by Room. */
    suspend fun status(ref: SemanticRef): EntityStatusEntity? = withContext(Dispatchers.IO) {
        database.userDataDao().status(ref.type, ref.id)
    }

    suspend fun note(ref: SemanticRef): String? = withContext(Dispatchers.IO) {
        database.userDataDao().note(ref.type, ref.id)?.note
    }

    /** Store a compact copy when an entity is displayed, so a later package change cannot hide user data. */
    suspend fun cacheSnapshot(entity: com.example.waypoint.core.database.world.SemanticEntity) = serialized {
        database.withTransaction {
            database.userDataDao().putSnapshot(EntitySnapshotEntity(entity.type, entity.id, entity.localName, entity.englishName, entity.latitude, entity.longitude, entity.parent?.type, entity.parent?.id, entity.hierarchy, availableInActivePackage = true))
        }
    }

    suspend fun snapshot(ref: SemanticRef): EntitySnapshotEntity? = withContext(Dispatchers.IO) {
        database.userDataDao().snapshot(ref.type, ref.id)
    }
    /** Recomputes only from Room-owned snapshots, normalized edges, fallbacks, and history. */
    suspend fun rebuild() = serialized {
        database.withTransaction {
            val dao = database.userDataDao()
            val snapshots = dao.snapshots()
            val statuses = dao.statuses().associateBy { EntityReference(it.entityType, it.entityId) }
            val relations = dao.parents()
            val history = dao.allHistory().groupBy { EntityReference(it.entityType, it.entityId) }
            val all = linkedSetOf<EntityReference>().apply {
                snapshots.forEach { add(EntityReference(it.entityType, it.entityId)) }
                statuses.keys.forEach(::add)
                history.keys.forEach(::add)
                relations.forEach { add(it.childReference()); add(it.parentReference()) }
            }
            val children = relations.groupBy({ it.parentReference() }, { it.childReference() })
            val state = HashMap<EntityReference, Int>()
            suspend fun compute(ref: EntityReference): TravelStatus? {
                when (state[ref]) { 1 -> throw IllegalStateException("Cycle in cached entity hierarchy at $ref"); 2 -> return dao.status(ref.type, ref.stableId)?.effectiveStatus }
                state[ref] = 1
                val childStates = mutableListOf<TravelStatus?>(); for (child in children[ref].orEmpty()) childStates += compute(child)
                reconcile(ref, statuses[ref], historyFloor(history[ref].orEmpty()), childStates, System.currentTimeMillis())
                state[ref] = 2
                return dao.status(ref.type, ref.stableId)?.effectiveStatus
            }
            for (ref in all) compute(ref)
        }
    }

    private suspend fun putParentChecked(child: EntityReference, parent: EntityReference) {
        require(child != parent) { "An entity cannot be its own parent." }
        val dao = database.userDataDao()
        require(dao.snapshot(child.type, child.stableId) != null) { "Child snapshot must be stored before its relation." }
        require(dao.snapshot(parent.type, parent.stableId) != null) { "Parent snapshot must be stored before its relation." }
        var current: EntityReference? = parent
        val seen = mutableSetOf<EntityReference>()
        while (current != null) {
            require(seen.add(current)) { "Cycle in cached entity hierarchy at $current" }
            require(current != child) { "Parent relation would create a cycle." }
            current = dao.parent(current.type, current.stableId)?.parentReference()
        }
        val oldParent = dao.parent(child.type, child.stableId)?.parentReference()
        dao.putParent(EntityParentEntity(child.type, child.stableId, parent.type, parent.stableId))
        oldParent?.takeIf { it != parent }?.let { recalculateUpward(it) }
        recalculateUpward(parent)
    }

    private suspend fun recalculateUpward(start: EntityReference) {
        var current: EntityReference? = start
        val seen = mutableSetOf<EntityReference>()
        while (current != null) {
            check(seen.add(current)) { "Cycle in cached entity hierarchy at $current" }
            val dao = database.userDataDao()
            val old = dao.status(current.type, current.stableId)
            reconcile(current, old, historyFloor(dao.histories(current.type, current.stableId)), childEffectiveStatuses(current), System.currentTimeMillis())
            current = dao.parent(current.type, current.stableId)?.parentReference()
        }
    }

    private suspend fun childEffectiveStatuses(ref: EntityReference): List<TravelStatus?> =
        database.userDataDao().children(ref.type, ref.stableId).map { child -> database.userDataDao().status(child.childType, child.childId)?.effectiveStatus }

    private suspend fun reconcile(ref: EntityReference, old: EntityStatusEntity?, floor: TravelStatus?, children: Iterable<TravelStatus?>, now: Long) {
        val dao = database.userDataDao()
        val fallback = old?.fallbackStatus
        val effective = StatusRules.effective(fallback, floor, children)
        if (old == null && effective == null && floor == null) return
        if (old != null && fallback == null && effective == null && floor == null) {
            dao.deleteStatus(ref.type, ref.stableId)
            return
        }
        val available = dao.snapshot(ref.type, ref.stableId)?.availableInActivePackage ?: old?.availableInActivePackage ?: true
        val next = EntityStatusEntity(ref.type, ref.stableId, fallback, effective, floor, available, old?.createdAtEpochMs ?: now, now)
        if (old == null || old.fallbackStatus != next.fallbackStatus || old.effectiveStatus != next.effectiveStatus || old.historyMinimumStatus != next.historyMinimumStatus || old.availableInActivePackage != next.availableInActivePackage) dao.putStatus(next)
    }

    private fun historyFloor(history: List<StatusHistoryEntity>) = StatusRules.historyFloor(history.any { it.kind == HistoryKind.VISIT }, history.any { it.kind == HistoryKind.RESIDENCE })

    private suspend fun cacheSemanticSnapshot(ref: EntityReference) {
        val entity = semantic?.find(ref.type, ref.stableId) ?: return
        val parent = entity.parent?.let { EntityReference(it.type, it.id) }
        if (parent != null) cacheSemanticSnapshot(parent)
        val dao = database.userDataDao()
        dao.putSnapshot(EntitySnapshotEntity(entity.type, entity.id, entity.localName, entity.englishName, entity.latitude, entity.longitude, entity.parent?.type, entity.parent?.id, entity.hierarchy, availableInActivePackage = true))
        parent?.takeIf { dao.snapshot(it.type, it.stableId) != null }?.let { putParentChecked(ref, it) }
    }
    private suspend fun explanation(status: EntityStatusEntity?, ref: EntityReference): String? {
        val value = status ?: return null
        val requiringChild = database.userDataDao().children(ref.type, ref.stableId).firstOrNull { database.userDataDao().status(it.childType, it.childId)?.effectiveStatus == value.effectiveStatus }?.let { database.userDataDao().snapshot(it.childType, it.childId)?.localName }
        return StatusRules.derivedExplanation(value.effectiveStatus, value.fallbackStatus, value.historyMinimumStatus, requiringChild)
    }

    private suspend fun <T> serialized(block: suspend () -> T): T = writeMutex.withLock { withContext(Dispatchers.IO) { block() } }
    private fun SemanticRef.asReference() = EntityReference(type, id)
    private fun EntityParentEntity.childReference() = EntityReference(childType, childId)
    private fun EntityParentEntity.parentReference() = EntityReference(parentType, parentId)
}
