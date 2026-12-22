package com.streamify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.streamify.app.data.League
import com.streamify.app.data.sportsLeagueDisplayOrder
import com.streamify.app.data.displayName
import com.streamify.app.data.leaguePickerDraft
import com.streamify.app.data.effectiveLeagueSelection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeagueFilterDialog(selected: Set<League>, dismiss: () -> Unit, apply: (Set<League>) -> Unit) {
    var draft by remember(selected) { mutableStateOf(leaguePickerDraft(selected)) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Leagues", style = MaterialTheme.typography.titleLarge)
                Text("Choose one league, or show all leagues.", color = Muted)
                SecondaryButton(onClick = { draft = emptySet() }, modifier = Modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp)) { Text("Show all leagues") }
                sportsLeagueDisplayOrder.forEach { league ->
                    Surface(shape = RoundedCornerShape(12.dp), color = Panel) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).selectable(league in draft, role = Role.RadioButton, onClick = hapticClick { draft = setOf(league) }).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            LeagueLogo(league, Modifier.size(24.dp))
                            Text(league.displayName, Modifier.weight(1f))
                            RadioButton(selected = league in draft, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.onSurface))
                        }
                    }
                }
                SecondaryButton(onClick = { apply(effectiveLeagueSelection(draft)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp), shape = RoundedCornerShape(12.dp)) { Text("Apply leagues") }
            }
    }
}
