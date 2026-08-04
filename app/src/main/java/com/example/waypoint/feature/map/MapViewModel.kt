package com.example.waypoint.feature.map

import android.graphics.PointF
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.waypoint.core.database.user.GeographicEntityType
import com.example.waypoint.core.database.user.TravelStatus
import com.example.waypoint.core.database.world.SemanticEntity
import com.example.waypoint.core.database.world.SemanticEntityRepository
import com.example.waypoint.core.database.world.SemanticRef
import com.example.waypoint.core.database.world.SemanticSearchRanking
import com.example.waypoint.core.database.world.WorldDatabaseRepository
import com.example.waypoint.core.status.StatusRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A single selection is shared by search, rendered labels, and future entry points. */
data class SelectedEntity(
    val entity: SemanticEntity,
    val fallback: TravelStatus? = null,
    val effective: TravelStatus? = null,
    val explanation: String? = null,
    val note: String? = null,
    val availableInActivePackage: Boolean = true,
)
data class CameraTarget(val latitude: Double, val longitude: Double, val zoom: Double, val bounds: SemanticBounds? = null, val bearing: Double = 0.0, val tilt: Double = 0.0)

/** Activity-scoped camera memory: tab recreation cannot become a cold start. */
class MapSessionCamera {
    var current: CameraTarget? = null
    var userControlled = false
    var explicitCommandIssued = false
    var coldLocationRequested = false
    var coldLocationApplied = false
    fun update(value: CameraTarget) { current = value }
}

/** Pure priority contract: an explicit or retained camera always beats foreground location. */
object InitialCameraPriority {
    fun select(explicit: CameraTarget?, session: CameraTarget?, restored: CameraTarget?, foreground: CameraTarget?, fallback: CameraTarget): CameraTarget =
        explicit ?: session ?: restored ?: foreground ?: fallback
}

data class MapUiState(
    val searchQuery: String = "",
    val searching: Boolean = false,
    val suggestions: List<SemanticEntity> = emptyList(),
    val searchError: String? = null,
    val selected: SelectedEntity? = null,
    val cameraTarget: CameraTarget? = null,
    val noteDraft: String = "",
    val ambiguity: List<SemanticEntity> = emptyList(),
    val overlays: PersonalOverlayState = PersonalOverlayState(),
)

class MapViewModel(
    private val worldDatabaseRepository: WorldDatabaseRepository,
    private val semantic: SemanticEntityRepository,
    private val statuses: StatusRepository,
    private val overlays: PersonalOverlayRepository,
    private val sessionCamera: MapSessionCamera,
    private val savedStateHandle: SavedStateHandle? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(MapUiState())
    val state: StateFlow<MapUiState> = _state.asStateFlow()
    private var searchJob: Job? = null
    private var labelJob: Job? = null
    private val labelResolver = RenderedLabelResolver(semantic)
    private val mapInteraction = MapInteractionGate()
    private var searchGeneration = 0L

    init {
        restoreSavedState()
        viewModelScope.launch { overlays.observe().collect { overlay -> _state.value = _state.value.copy(overlays = overlay) } }
    }

    private fun persistState() {
        val handle = savedStateHandle ?: return
        val current = _state.value
        handle[STATE_QUERY] = current.searchQuery
        handle[STATE_SELECTED] = current.selected?.entity?.let(::encode)
        handle[STATE_SHEET_OPEN] = current.selected != null
        // An ambiguity chooser represents a transient pointer interaction. It must never survive it.
        handle.remove<ArrayList<String>>(STATE_AMBIGUITY)
        handle.remove<Boolean>(STATE_CHOOSER_OPEN)
        handle[STATE_NOTE_DRAFT] = current.noteDraft
    }

    private fun restoreSavedState() {
        val handle = savedStateHandle ?: return
        _state.value = _state.value.copy(
            searchQuery = handle.get<String>(STATE_QUERY).orEmpty(),
            searching = false,
            searchError = null,
            noteDraft = handle.get<String>(STATE_NOTE_DRAFT).orEmpty(),
            ambiguity = emptyList(),
        )
        handle.remove<ArrayList<String>>(STATE_AMBIGUITY)
        handle.remove<Boolean>(STATE_CHOOSER_OPEN)
        val selected = handle.get<String>(STATE_SELECTED)?.let(::decode)
        viewModelScope.launch {
            if (handle.get<Boolean>(STATE_SHEET_OPEN) == true && selected != null) {
                entityFor(selected)?.let { (entity, available) -> showSelected(entity, available, navigate = false) }
            }
        }
    }

    private fun encode(entity: SemanticEntity) = "${entity.type.name}|${entity.id}"
    private fun decode(value: String): SemanticRef? {
        val divider = value.indexOf('|')
        if (divider <= 0 || divider == value.lastIndex) return null
        val type = runCatching { GeographicEntityType.valueOf(value.substring(0, divider)) }.getOrNull() ?: return null
        return runCatching { SemanticRef(type, value.substring(divider + 1)) }.getOrNull()
    }

    private suspend fun entityFor(ref: SemanticRef): Pair<SemanticEntity, Boolean>? {
        semantic.find(ref.type, ref.id)?.let { return it to true }
        val cached = statuses.snapshot(ref) ?: return null
        val parent = if (cached.parentEntityType != null && cached.parentEntityId != null) SemanticRef(cached.parentEntityType, cached.parentEntityId) else null
        return SemanticEntity(cached.entityType, cached.entityId, cached.localName, cached.englishName, parent, cached.parentDisplayName.orEmpty(), cached.latitude, cached.longitude) to cached.availableInActivePackage
    }

    private companion object {
        const val STATE_QUERY = "map.search.query"
        const val STATE_SELECTED = "map.selected.ref"
        const val STATE_SHEET_OPEN = "map.sheet.open"
        const val STATE_AMBIGUITY = "map.ambiguity.refs"
        const val STATE_CHOOSER_OPEN = "map.chooser.open"
        const val STATE_NOTE_DRAFT = "map.note.draft"
    }

    fun loadInitial() = Unit

    /** Captures the live camera snapshot supplied by MapScreen at this exact keystroke. */
    fun search(query: String, context: SemanticSearchRanking.Context?) {
        val safe = query.replace(Regex("[\\r\\n]+"), " ")
        val generation = ++searchGeneration
        supersedeMapTap()
        _state.value = _state.value.copy(searchQuery = safe, searchError = null, ambiguity = emptyList())
        persistState()
        searchJob?.cancel()
        if (safe.isBlank()) {
            _state.value = _state.value.copy(suggestions = emptyList(), searching = false)
            persistState()
            return
        }
        searchJob = viewModelScope.launch {
            delay(180)
            if (generation != searchGeneration) return@launch
            _state.value = _state.value.copy(searching = true)
            try {
                val results = semantic.search(safe, context)
                ensureActive()
                if (generation == searchGeneration && _state.value.searchQuery == safe) {
                    _state.value = _state.value.copy(suggestions = results, searching = false)
                    persistState()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == searchGeneration) {
                    _state.value = _state.value.copy(suggestions = emptyList(), searching = false, searchError = "Search is temporarily unavailable.")
                    persistState()
                }
            }
        }
    }

    private suspend fun geometryBounds(entity: SemanticEntity): SemanticBounds? = withContext(Dispatchers.IO) {
        if (entity.type !in setOf(GeographicEntityType.COUNTRY, GeographicEntityType.ADMIN_REGION)) return@withContext null
        val db = worldDatabaseRepository.databaseOrNull() ?: return@withContext null
        val table = if (entity.type == GeographicEntityType.COUNTRY) "nation" else "admin_regions"
        db.rawQuery("SELECT geometry_wkb FROM $table WHERE source_key=?", arrayOf(entity.id)).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) null else SemanticBounds.fromWkb(cursor.getBlob(0))
        }
    }

    /** Only an explicit MapLibre click calls this. Each new interaction owns a fresh token. */
    fun onMapTap(query: RenderedLabelQuery, screen: PointF) {
        val generation = mapInteraction.beginTap()
        labelJob?.cancel()
        _state.value = _state.value.copy(ambiguity = emptyList())
        labelJob = viewModelScope.launch {
            val queryResult = query.query(screen)
            if (!mapInteraction.isCurrent(generation)) return@launch
            when (queryResult) {
                RenderedLabelQueryResult.NotReady -> Unit
                is RenderedLabelQueryResult.Ready -> when (val result = labelResolver.resolve(queryResult.candidates)) {
                    is RenderedLabelResolution.Unique -> if (mapInteraction.isCurrent(generation)) select(result.entity)
                    is RenderedLabelResolution.Ambiguous -> if (mapInteraction.isCurrent(generation)) {
                        _state.value = _state.value.copy(ambiguity = result.candidates)
                        persistState()
                    }
                    RenderedLabelResolution.NoMatch, RenderedLabelResolution.Unsupported -> Unit
                }
            }
        }
    }

    private fun supersedeMapTap() {
        mapInteraction.supersede()
        labelJob?.cancel()
        if (_state.value.ambiguity.isNotEmpty()) _state.value = _state.value.copy(ambiguity = emptyList())
    }

    fun chooseAmbiguity(entity: SemanticEntity) {
        supersedeMapTap()
        choose(entity)
    }
    fun dismissAmbiguity() { supersedeMapTap(); persistState() }
    fun submitSearch() { _state.value.suggestions.firstOrNull()?.let(::choose) }
    fun choose(entity: SemanticEntity) {
        searchJob?.cancel()
        supersedeMapTap()
        viewModelScope.launch { select(entity) }
    }
    private suspend fun select(entity: SemanticEntity) = showSelected(entity, available = true, navigate = true)

    private suspend fun showSelected(entity: SemanticEntity, available: Boolean, navigate: Boolean) {
        val ref = SemanticRef(entity.type, entity.id)
        if (available) statuses.cacheSnapshot(entity)
        val navigation = if (navigate) SemanticNavigation.target(entity, geometryBounds(entity)) else null
        val status = statuses.status(ref)
        val note = statuses.note(ref)
        _state.value = _state.value.copy(
            searchQuery = if (navigate) "" else _state.value.searchQuery,
            suggestions = emptyList(), searching = false, searchError = null, ambiguity = emptyList(),
            selected = SelectedEntity(entity, status?.fallbackStatus, status?.effectiveStatus, visibleExplanation(status), note, available),
            cameraTarget = navigation?.let { CameraTarget(it.latitude, it.longitude, it.zoom, it.bounds) },
            noteDraft = if (navigate) note.orEmpty() else _state.value.noteDraft.ifBlank { note.orEmpty() },
        )
        persistState()
    }

    private fun visibleExplanation(status: com.example.waypoint.core.database.user.EntityStatusEntity?): String? {
        val current = status?.effectiveStatus ?: return null
        return when {
            status.historyMinimumStatus != null && current.priority >= status.historyMinimumStatus.priority ->
                "This place remains ${current.displayName()} because it contains recorded ${if (status.historyMinimumStatus == TravelStatus.LIVED_IN) "residence" else "visit"} history."
            status.fallbackStatus != null && current.priority > status.fallbackStatus.priority ->
                "Your ${status.fallbackStatus.displayName()} choice has been saved, but this place remains ${current.displayName()} because a contained place has that status."
            else -> null
        }
    }

    fun clearSelection() { supersedeMapTap(); _state.value = _state.value.copy(selected = null, noteDraft = ""); persistState() }
    fun consumeCameraTarget() { sessionCamera.explicitCommandIssued = true; _state.value = _state.value.copy(cameraTarget = null) }
    fun rememberCamera(latitude: Double, longitude: Double, zoom: Double, bearing: Double, tilt: Double) {
        sessionCamera.update(CameraTarget(latitude, longitude, zoom, bearing = bearing, tilt = tilt))
    }
    fun markUserCameraMoved() { sessionCamera.userControlled = true }
    fun beginColdLocationRequest(): Boolean {
        if (sessionCamera.userControlled || sessionCamera.explicitCommandIssued || sessionCamera.coldLocationRequested || sessionCamera.coldLocationApplied) return false
        sessionCamera.coldLocationRequested = true
        return true
    }
    fun applyColdLocation(latitude: Double, longitude: Double, zoom: Double): Boolean {
        if (sessionCamera.userControlled || sessionCamera.explicitCommandIssued || sessionCamera.coldLocationApplied) return false
        sessionCamera.coldLocationApplied = true
        sessionCamera.update(CameraTarget(latitude, longitude, zoom))
        return true
    }
    fun lastCamera(): CameraTarget? = sessionCamera.current

    fun setStatus(value: TravelStatus) {
        val selected = _state.value.selected ?: return
        if (selected.entity.type == GeographicEntityType.WORLD_REGION) return
        viewModelScope.launch {
            val requested = if (selected.fallback == value) null else value
            val result = statuses.setFallback(SemanticRef(selected.entity.type, selected.entity.id), requested)
            val current = statuses.status(SemanticRef(selected.entity.type, selected.entity.id))
            _state.value = _state.value.copy(selected = selected.copy(fallback = current?.fallbackStatus, effective = current?.effectiveStatus, explanation = result.explanation?.replace("status is saved as its fallback", "choice has been saved")))
            persistState()
        }
    }

    fun updateOverlayPreferences(transform: (PersonalOverlayPreferences) -> PersonalOverlayPreferences) {
        overlays.updatePreferences(transform)
    }

    fun selectOverlayPin(ref: SemanticRef) {
        viewModelScope.launch { entityFor(ref)?.let { (entity, available) -> showSelected(entity, available, navigate = false) } }
    }

    fun changeNote(text: String) { _state.value = _state.value.copy(noteDraft = text); persistState() }
    fun saveNote() {
        val selected = _state.value.selected ?: return
        viewModelScope.launch {
            val note = _state.value.noteDraft.trim().ifBlank { null }
            statuses.saveNote(SemanticRef(selected.entity.type, selected.entity.id), note)
            _state.value = _state.value.copy(selected = selected.copy(note = note), noteDraft = note.orEmpty())
            persistState()
        }
    }
    fun deleteNote() { _state.value = _state.value.copy(noteDraft = ""); saveNote() }
}

fun TravelStatus.displayName(): String = when (this) {
    TravelStatus.PLANNED -> "Planned"
    TravelStatus.VISITED -> "Visited"
    TravelStatus.LIVED_IN -> "Lived in"
}