package com.example.waypoint.feature.marked

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.waypoint.core.database.user.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable fun MarkedPlacesScreen(database: UserDatabase) {
    var query by rememberSaveable { mutableStateOf("") }
    var onlyNotes by rememberSaveable { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val records by produceState<List<Pair<EntityStatusEntity?, EntitySnapshotEntity>>>(initialValue=emptyList(), query, onlyNotes) {
        value=withContext(Dispatchers.IO) {
            val dao=database.userDataDao(); val notes=dao.notes().associateBy { it.entityType to it.entityId }
            dao.snapshots().mapNotNull { snapshot ->
                val status=dao.status(snapshot.entityType,snapshot.entityId)
                val hasNote=notes.containsKey(snapshot.entityType to snapshot.entityId)
                if ((status?.effectiveStatus!=null || hasNote) && (!onlyNotes || hasNote) && snapshot.localName.contains(query,true)) Pair(status,snapshot) else null
            }.sortedBy { it.second.localName }
        }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Marked places",style=MaterialTheme.typography.headlineSmall)
        OutlinedTextField(value=query,onValueChange={query=it.replace(Regex("[\\r\\n]+")," ")},singleLine=true,maxLines=1,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={focusManager.clearFocus()}),label={Text("Search saved places")},modifier=Modifier.fillMaxWidth().testTag("markedPlacesSearch"))
        FilterChip(selected=onlyNotes,onClick={onlyNotes=!onlyNotes},label={Text("Has note")})
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) { items(records.size) { i -> val (status,s)=records[i]; ListItem(headlineContent={Text(s.localName)},supportingContent={Text(listOfNotNull(status?.effectiveStatus?.name?.replace('_',' '),s.parentDisplayName,if(status?.availableInActivePackage==false) "Unavailable" else null).joinToString(" · "))}) } }
    }
}
