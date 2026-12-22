package com.streamify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.streamify.app.StreamifyViewModel
import com.streamify.app.data.League
import com.streamify.app.data.sportsLeagueDisplayOrder
import com.streamify.app.data.displayName

@Composable
fun SportsSearchDialog(vm: StreamifyViewModel, dismiss: () -> Unit, chooseLeague: (League?) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf("Games") }
    var league by rememberSaveable { mutableStateOf<League?>(null) }
    val focus = remember { FocusRequester() }
    val scroll = rememberLazyListState()
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PageSearchField(query, { query = it }, "Teams, games or leagues", Modifier.weight(1f).focusRequester(focus))
                    TextButton(onClick = hapticClick(dismiss), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface), modifier = Modifier.semantics { contentDescription = "Close sports search" }) { Text("Cancel") }
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterPill("All leagues", league == null, { league = null }) }
                    sportsLeagueDisplayOrder.forEach { option -> item { FilterPill(option.displayName, league == option, { league = option }) } }
                }
                val allResults = if (query.isNotBlank()) rememberSportsSearch(vm, query) else null
                val results = allResults?.let { found -> if (league == null) found else found.copy(teams = found.teams.filter { it.league == league }, games = found.games.filter { it.league == league }) }
                LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (results == null) item { Column(Modifier.padding(horizontal = 20.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Find your next game", style = MaterialTheme.typography.headlineSmall)
                        Text("Search team names, abbreviations or leagues. Team profiles include results and rosters.", color = Muted)
                        Text("Game results are for ${vm.day}.", color = Muted, style = MaterialTheme.typography.bodySmall)
                    } }
                    else sportsSearchResults(results, query, tab, { tab = it }, vm, chooseLeague, dismiss)
                }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
        }
    }
}
